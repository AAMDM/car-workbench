package com.example.vehiclespeed;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaRecorder;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;

import java.io.File;
import java.nio.ByteOrder;

/**
 * P9a-2：四向 录制引擎——GL 单线程合成四路 → 单 MediaRecorder(SURFACE) 落盘 quad.mp4。
 *
 * 与 P9a-1 demo 的区别：输出 EGL surface 从 TextureView 换成 recorder.getSurface()
 * （同为 zero-copy，编码器直接吃 GL 画完的帧），每路流升到 1280×960（录制画质）。
 *
 * 分段轮换（架构红利）：相机 session（四路 → SurfaceTexture）与编码输出彻底解耦，
 * 切段 = 纯 GL 线程上的「换靶」——预建新 recorder(新文件) → 新 EGL 窗口 surface →
 * makeCurrent → 新 recorder.start() → 旧段 stop 落盘 → 旧 surface 销毁。
 * 相机零重开、无需双 session 预建、无回落风险（P6.6 的复杂度只属于单路引擎）。
 *
 * 线程模型：全部 GL + 相机回调 + recorder 操作收敛在单 GL HandlerThread（四禁令）。
 */
public final class QuadRecorder {

    private static final int DEF_W = 1920;      // 默认合成输出（2×2 等比 4:3）
    private static final int DEF_H = 1440;
    private static final int LANE_MAX_W = 1280; // 每路录制档（与单路录制同规格）
    private static final int LANE_MAX_H = 960;
    private static final int REC_FPS = 30;
    private static final long FRAME_MS = 33;    // ~30fps 渲染循环

    private static final String VERT =
            "attribute vec2 aPos;\n"
            + "uniform mat4 uSTMat;\n"
            // v3.26：16:9 裁切窗（x0,y0,x1,y1，源图归一化坐标）——盲区同款几何。
            // 4:3 = (0,0,1,1) 全幅；16:9 = 垂直中心 74% 带 + 水平 99%（zoom 1.35 等效）
            + "uniform vec4 uCrop;\n"
            + "varying vec2 vUV;\n"
            + "void main() {\n"
            + "  gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "  vec2 c = vec2(mix(uCrop.x, uCrop.z, aPos.x * 0.5 + 0.5),"
            + " mix(uCrop.y, uCrop.w, aPos.y * 0.5 + 0.5));\n"
            + "  vec4 uv = uSTMat * vec4(c, 0.0, 1.0);\n"
            + "  vUV = uv.xy;\n"
            + "}\n";

    private static final String FRAG =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float;\n"
            + "uniform samplerExternalOES uTex;\n"
            + "varying vec2 vUV;\n"
            + "void main() {\n"
            + "  gl_FragColor = texture2D(uTex, vUV);\n"
            + "}\n";

    private final CameraManager cm;
    private final String[] camIds;
    private final SentryCamListener listener;
    private final java.util.function.Consumer<String> logFn;
    private final Handler main = new Handler(Looper.getMainLooper());

    private HandlerThread glThread;
    private Handler gl;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLConfig eglConfig;
    private EGLSurface outSurface = EGL14.EGL_NO_SURFACE; // 当前 recorder 的输入 surface
    private int program;
    private int aPosLoc, uStMatLoc, uTexLoc, uCropLoc;
    /** v3.26：裁切窗（源图归一化 x0,y0,x1,y1）。默认全幅；16:9 时开录前设置 */
    private final float[] uCropVal = {0f, 0f, 1f, 1f};
    private java.nio.FloatBuffer quad;

    private volatile boolean running;
    private volatile boolean recording;
    private volatile boolean eglReady;
    private boolean stopRequested; // 初始化完成前下的停止单

    private MediaRecorder recorder;
    private File recordFile;

    private File segDir;          // 当前段目录（startRecording/rotateSegment 注入）
    private String segTag = "quad";  // v3.27：可变（哨兵="quad" / 行车记录仪="dc"）
    private int recBitRate = 16_000_000; // 4×4Mbps：四格合一张图，码率按 4 倍起步
    // P9a-3：输出分辨率可设置；prepare 失败自动回落默认档
    private int outW = DEF_W;
    private int outH = DEF_H;

    private Runnable pendingVerify; // 切段/起录后 2s 首帧确认
    private final MotionDetector.Listener motionCb; // P7a.5：运动事件回调（检测线程）

    private static final class Lane {
        CameraDevice camera;
        CameraCaptureSession session;
        SurfaceTexture st;
        Surface surface;
        int oesTex = -1;
        Size size;
        boolean streaming;
        final float[] mat = new float[16]; // P7a.5：纹理变换矩阵缓存（采样器复用）
    }

    private final Lane[] lanes = new Lane[4];

    // ---- P7a.5：运动检测旁路（GL FBO 采样 + 独立检测线程） ----
    private MotionSampler motionSampler;
    private final Context ctx;

    // ---- v3.27：盲区借帧输出（行车记录仪占用相机时，盲区悬浮窗画面由本引擎旁路） ----
    private EGLSurface auxEgl = EGL14.EGL_NO_SURFACE;
    private Surface auxSf;
    private int auxLane = -1;
    private int auxW, auxH;

    /** 注册/注销 借帧输出 surface（lane<0 注销；任意线程可调，内部切 GL 线程） */
    public void setAuxSurface(Surface s, int lane, int w, int h) {
        Handler g = gl;
        if (g == null) {
            return; // 引擎未运行
        }
        g.post(() -> {
            // 先注销旧的
            if (auxEgl != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, auxEgl);
                auxEgl = EGL14.EGL_NO_SURFACE;
            }
            if (auxSf != null) {
                auxSf.release();
                auxSf = null;
            }
            auxLane = -1;
            if (s == null || lane < 0 || lane > 3) {
                return;
            }
            int[] attrs = {EGL14.EGL_NONE};
            EGLSurface es = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, s, attrs, 0);
            if (es == EGL14.EGL_NO_SURFACE) {
                if (logFn != null) {
                    logFn.accept("盲区借帧：EGL 窗口创建失败");
                }
                return;
            }
            auxEgl = es;
            auxSf = s;
            auxLane = lane;
            auxW = w;
            auxH = h;
            if (logFn != null) {
                logFn.accept("盲区借帧：已接管 " + POS[lane] + " 路输出");
            }
        });
    }

    public QuadRecorder(Context ctx, String[] camIds, SentryCamListener listener,
                        java.util.function.Consumer<String> logFn,
                        MotionDetector.Listener motionCb) {
        this.cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        this.ctx = ctx;
        this.camIds = camIds;
        this.listener = listener;
        this.logFn = logFn;
        this.motionCb = motionCb;
    }

    public boolean isRecording() {
        return recording;
    }

    /** P7a 心跳用：当前正在写的段文件 */
    public File currentFile() {
        return recordFile;
    }

    /** 开始录制（异步）：GL 线程起管线 → 四路开相机 → recorder 起录 */
    public void startRecording(File dir, String tag, int bitMbps, int[] outSize) {
        if (running) {
            reportRecError(new File(dir, tag), "引擎已运行");
            return;
        }
        segDir = dir;
        if (tag != null && !tag.isEmpty()) {
            segTag = tag; // v3.27：段文件名跟随调用方（quad.mp4 / dc.mp4）
        }
        recBitRate = bitMbps > 0 ? bitMbps * 1_000_000 : 16_000_000;
        if (outSize != null && outSize.length >= 2) {
            outW = outSize[0];
            outH = outSize[1];
        }
        // v3.33：设置值即实际输出码率（去掉 v3.26 的像素量缩放——用户设 8M
        // 就要 8M 输出，不应随档位/比例被折算或钳到 4M 下限）
        if (logFn != null) {
            logFn.accept("四向 输出 " + outW + "×" + outH + " · 码率 "
                    + (recBitRate / 1_000_000) + " Mbps");
        }
        // v3.26：16:9 比例 → 盲区同款裁切窗；v3.35：等效放大提到 1.45（用户实测观感）。
        // 垂直可见 1/1.45 ≈ 68.97%，水平可见 (16/9)÷(1.45×4/3) ≈ 91.95%
        // （裁切区纵横比 0.9195×1280 / 0.6897×960 = 16:9 ✓），上下鱼眼黑弧裁得更干净
        if (outW * 9 == outH * 16) { // 16:9 判定（1440p: 1920*9 vs 1440*16 → false）
            uCropVal[0] = 0.0402f;
            uCropVal[1] = 0.1552f;
            uCropVal[2] = 0.9598f;
            uCropVal[3] = 0.8448f;
        } else {
            uCropVal[0] = 0;
            uCropVal[1] = 0;
            uCropVal[2] = 1;
            uCropVal[3] = 1;
        }
        running = true;
        stopRequested = false;
        glThread = new HandlerThread("quad-rec-gl");
        glThread.start();
        gl = new Handler(glThread.getLooper());
        gl.post(this::initPipeline);
    }

    /** P6 分段切片：相机零重开——GL 线程上直接换输出靶（新 recorder + 新 EGL surface） */
    public void rotateSegment(File newDir) {
        if (gl == null) {
            segDir = newDir;
            return;
        }
        gl.post(() -> doRotate(newDir));
    }

    private void doRotate(File newDir) {
        if (!running) {
            segDir = newDir;
            return;
        }
        if (!recording || recorder == null) {
            segDir = newDir; // 未起录（初始化窗口期）：只更新目录
            return;
        }
        try {
            File nf = new File(newDir, segTag + ".mp4");
            MediaRecorder nmr = buildRecorder(nf, outW, outH);
            int[] attrs = {EGL14.EGL_NONE};
            EGLSurface ns = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig,
                    nmr.getSurface(), attrs, 0);
            if (ns == EGL14.EGL_NO_SURFACE) {
                releaseOneRecorder(nmr);
                reportRecError(recordFile, "切片失败: 新输出 surface 创建失败");
                return;
            }
            // 换靶：新 surface 接帧 → 新段起录 → 旧段落盘 → 旧 surface 销毁
            EGL14.eglMakeCurrent(eglDisplay, ns, ns, eglContext);
            nmr.start();
            File of = recordFile;
            boolean ok = true;
            try {
                recorder.stop();
            } catch (Exception e) {
                ok = false; // 旧段无有效帧
            }
            releaseRecorder();
            EGL14.eglDestroySurface(eglDisplay, outSurface);
            recorder = nmr;
            recordFile = nf;
            outSurface = ns;
            scheduleFirstFrameCheck();
            final boolean fok = ok;
            final File ffo = of;
            main.post(() -> {
                if (listener != null) {
                    listener.onRecordStopped("quad", ffo, fok);
                }
            });
            notifyStarted();
            if (logFn != null) {
                logFn.accept("四向 切片：输出靶切换成功（相机零重开）");
            }
        } catch (Exception e) {
            reportRecError(recordFile, "切片失败: " + e.getMessage());
        }
    }

    /** 停止录制（同步语义：收文件 + 释放全部资源 + 退出 GL 线程） */
    public void stopRecording() {
        if (gl == null) {
            return;
        }
        gl.post(this::stopInternal);
    }

    private void stopInternal() {
        stopRequested = true;
        cancelFirstFrameCheck();
        recording = false;
        File f = recordFile;
        boolean ok = false;
        try {
            if (recorder != null) {
                recorder.stop();
                ok = true;
            }
        } catch (Exception e) {
            ok = false;
        }
        releaseRecorder();
        if (auxEgl != EGL14.EGL_NO_SURFACE) { // v3.27：借帧 surface 随引擎释放
            EGL14.eglDestroySurface(eglDisplay, auxEgl);
            auxEgl = EGL14.EGL_NO_SURFACE;
        }
        if (auxSf != null) {
            auxSf.release();
            auxSf = null;
        }
        auxLane = -1;
        if (outSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, outSurface);
            outSurface = EGL14.EGL_NO_SURFACE;
        }
        for (Lane l : lanes) {
            releaseLane(l);
        }
        releaseEgl();
        final boolean fok = ok;
        final File ff = f;
        main.post(() -> {
            if (listener != null && ff != null) {
                listener.onRecordStopped("quad", ff, fok);
            }
        });
        HandlerThread t = glThread;
        if (t != null) {
            t.quitSafely();
        }
        glThread = null;
        gl = null;
        if (logFn != null) {
            logFn.accept("四向 引擎已释放（四路相机关闭）");
        }
    }

    // ---------------- GL 管线 ----------------

    private void initPipeline() {
        try {
            if (stopRequested) {
                return;
            }
            if (!initEgl()) {
                fail("EGL 初始化失败");
                return;
            }
            // pbuffer 基座：所有 GL 初始化（shader/纹理）必须有 current context
            int[] pbAttrs = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            EGLSurface pb = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbAttrs, 0);
            if (pb == EGL14.EGL_NO_SURFACE
                    || !EGL14.eglMakeCurrent(eglDisplay, pb, pb, eglContext)) {
                fail("pbuffer 基座 makeCurrent 失败");
                return;
            }
            initShader();
            for (int i = 0; i < 4; i++) {
                openLane(i);
            }
            // P7a.5：检测采样器（失败仅禁用检测，录制不受影响）
            if (motionCb != null) {
                // P7b-2：灵敏度=关闭（档位 3）→ 不建采样器（零开销，心跳照常）
                if (SentryPrefs.motionSens(ctx) == 3) {
                    motionSampler = null;
                    if (logFn != null) {
                        logFn.accept("运动检测已关闭（灵敏度=关闭，改后下次开录制生效）");
                    }
                } else {
                    motionSampler = new MotionSampler(ctx, 4, motionCb,
                            snap -> { /* snapshot 暂不外发，事件经 motionCb */ });
                    if (!motionSampler.initGL()) {
                        motionSampler = null;
                        if (logFn != null) {
                            logFn.accept("四向 检测 FBO 创建失败（检测禁用）");
                        }
                    }
                }
            }
            if (stopRequested) {
                return;
            }
            prepareRecorder();
            eglReady = true;
            gl.postDelayed(renderTick, FRAME_MS);
        } catch (Throwable t) {
            fail("GL 管线初始化失败: " + t.getMessage());
        }
    }

    /** v3.26：同比例下一档（高→标→省；已是最小档返回 null 抛原异常） */
    private static int[] fallbackSize(int w, int h) {
        if (w >= 2560) {
            return (w * 9 == h * 16) ? new int[]{1920, 1080} : new int[]{1920, 1440};
        }
        if (w > 1280) {
            return new int[]{1280, (w * 9 == h * 16) ? 720 : 960};
        }
        return null;
    }

    /** 备好 recorder + 绑其输入 surface 为 GL 输出 + 起录（P9a-2 核心） */
    private void prepareRecorder() throws Exception {
        recordFile = new File(segDir, segTag + ".mp4");
        try {
            recorder = buildRecorder(recordFile, outW, outH);
        } catch (Exception e) {
            // v3.26：同比例逐级回落（高→标→省），不再跨比例回落 4:3
            int[] fb = fallbackSize(outW, outH);
            if (fb != null) {
                if (logFn != null) {
                    logFn.accept("四向 分辨率 " + outW + "×" + outH
                            + " prepare 失败，回落 " + fb[0] + "×" + fb[1]);
                }
                outW = fb[0];
                outH = fb[1];
                recorder = buildRecorder(recordFile, outW, outH);
            } else {
                throw e;
            }
        }
        int[] attrs = {EGL14.EGL_NONE};
        outSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig,
                recorder.getSurface(), attrs, 0);
        if (outSurface == EGL14.EGL_NO_SURFACE) {
            throw new IllegalStateException("输出 EGL surface 创建失败");
        }
        EGL14.eglMakeCurrent(eglDisplay, outSurface, outSurface, eglContext);
        recorder.start();
        recording = true;
        scheduleFirstFrameCheck();
        notifyStarted();
    }

    private MediaRecorder buildRecorder(File out, int w, int h) throws Exception {
        MediaRecorder mr = new MediaRecorder();
        mr.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        mr.setOutputFile(out.getAbsolutePath());
        mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        mr.setVideoSize(w, h);
        mr.setVideoEncodingBitRate(recBitRate);
        mr.setVideoFrameRate(REC_FPS);
        mr.prepare();
        return mr;
    }

    /** 切段/起录后 2s 首帧确认：文件无数据 = 编码器没出帧 */
    private void scheduleFirstFrameCheck() {
        cancelFirstFrameCheck();
        pendingVerify = () -> {
            pendingVerify = null;
            if (!running || !recording || recordFile == null) {
                return;
            }
            if (recordFile.length() == 0) {
                reportRecError(recordFile, "起录后 2s 无数据（首帧确认失败）");
            }
        };
        main.postDelayed(pendingVerify, 2000);
    }

    private void cancelFirstFrameCheck() {
        if (pendingVerify != null) {
            main.removeCallbacks(pendingVerify);
            pendingVerify = null;
        }
    }

    private final Runnable renderTick = new Runnable() {
        @Override
        public void run() {
            renderLoop();
        }
    };

    private void renderLoop() {
        Handler gh = gl; // v1.96 修复：stop() 会在主线程置 null gl，本帧必须用本地引用
        if (!running || gh == null) {
            return;
        }
        try {
            if (eglReady && recording && outSurface != EGL14.EGL_NO_SURFACE
                    && EGL14.eglMakeCurrent(eglDisplay, outSurface, outSurface, eglContext)) {
                GLES20.glViewport(0, 0, outW, outH);
                GLES20.glClearColor(0.05f, 0.05f, 0.05f, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glUseProgram(program);
                quad.position(0);
                GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, quad);
                GLES20.glEnableVertexAttribArray(aPosLoc);
                float[] stMat = new float[16];
                for (int i = 0; i < 4; i++) {
                    Lane l = lanes[i];
                    if (l == null || !l.streaming || l.st == null) {
                        continue;
                    }
                    try {
                        l.st.updateTexImage();
                        l.st.getTransformMatrix(l.mat); // P7a.5：缓存矩阵供采样器复用
                    } catch (Throwable t) {
                        continue;
                    }
                    drawLane(i, outW, outH);
                }
                GLES20.glFinish();
                EGL14.eglSwapBuffers(eglDisplay, outSurface);
                // v3.27：盲区借帧——主渲染后把借给盲区悬浮窗的那一路补画一份（全幅）
                if (auxEgl != EGL14.EGL_NO_SURFACE && auxLane >= 0
                        && lanes[auxLane] != null && lanes[auxLane].streaming
                        && lanes[auxLane].st != null
                        && EGL14.eglMakeCurrent(eglDisplay, auxEgl, auxEgl, eglContext)) {
                    GLES20.glViewport(0, 0, auxW, auxH);
                    GLES20.glClearColor(0.05f, 0.05f, 0.05f, 1f);
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                    float[] saved = uCropVal.clone();
                    uCropVal[0] = 0; // 借帧输出全幅（盲区窗自己的 zoom 机制负责裁切观感）
                    uCropVal[1] = 0;
                    uCropVal[2] = 1;
                    uCropVal[3] = 1;
                    // v3.34：借帧专用全幅直画——旧实现误调 drawLane()，其内部象限
                    // glViewport(col*w/2, row*h/2, w/2, h/2) 覆盖了上面的全幅视口，
                    // 且 GL y 轴朝上：左路(lane=2)落在左下角、右路(lane=3)落在右下角，
                    // 即用户看到的「悬浮窗下方 1/4 画面」
                    drawLaneFull(auxLane, auxW, auxH);
                    System.arraycopy(saved, 0, uCropVal, 0, 4);
                    GLES20.glFinish();
                    EGL14.eglSwapBuffers(eglDisplay, auxEgl);
                    EGL14.eglMakeCurrent(eglDisplay, outSurface, outSurface, eglContext);
                }
                // P7a.5：检测旁路采样（约 2fps，渲染循环内插 ~2ms）
                if (motionSampler != null) {
                    motionSampler.tick((w, h) -> {
                        // v3.26：运动检测采全幅（裁切只影响成片，不缩检测视野）
                        float[] saved = uCropVal.clone();
                        uCropVal[0] = 0;
                        uCropVal[1] = 0;
                        uCropVal[2] = 1;
                        uCropVal[3] = 1;
                        for (int i = 0; i < 4; i++) {
                            Lane l = lanes[i];
                            if (l != null && l.streaming) {
                                drawLane(i, w, h);
                            }
                        }
                        System.arraycopy(saved, 0, uCropVal, 0, 4);
                    });
                }
            }
        } catch (Throwable t) {
            if (logFn != null) {
                logFn.accept("✗ 四向 渲染异常: " + t.getMessage());
            }
        }
        gh.postDelayed(renderTick, FRAME_MS); // v1.96：用本地引用（原 gl 字段竞态 NPE 崩溃点）
    }

    /** P7a.5：画单路象限（主渲染与采样器共用；纹理已 updateTexImage） */
    private void drawLane(int i, int w, int h) {
        Lane l = lanes[i];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, l.oesTex);
        GLES20.glUniformMatrix4fv(uStMatLoc, 1, false, l.mat, 0);
        GLES20.glUniform4fv(uCropLoc, 1, uCropVal, 0); // v3.26：裁切窗随路设置
        int col = i % 2;
        int row = 1 - (i / 2);
        GLES20.glViewport(col * w / 2, row * h / 2, w / 2, h / 2);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /** v3.34：单路全幅直画（盲区借帧专用）——绑纹理设矩阵后保持调用方已设的
     *  全幅视口，不再走 drawLane 的象限视口；调用前需自行 glViewport+glClear */
    private void drawLaneFull(int i, int w, int h) {
        Lane l = lanes[i];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, l.oesTex);
        GLES20.glUniformMatrix4fv(uStMatLoc, 1, false, l.mat, 0);
        GLES20.glUniform4fv(uCropLoc, 1, uCropVal, 0);
        GLES20.glViewport(0, 0, w, h); // 全幅，覆盖借帧分支的视口（保险起见重设一次）
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    // ---------------- 相机路 ----------------

    private void openLane(int i) {
        Lane l = lanes[i] = new Lane();
        String id = camIds[i];
        try {
            if (id == null || id.isEmpty() || !hasCamera(id)) {
                if (logFn != null) {
                    logFn.accept(POS[i] + " 四向：ID 未配置/无此相机，该格留黑");
                }
                return;
            }
            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            l.oesTex = tex[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, l.oesTex);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            l.size = pickSize(id);
            if (l.size == null) {
                if (logFn != null) {
                    logFn.accept(POS[i] + " 四向：无可用档位");
                }
                return;
            }
            l.st = new SurfaceTexture(l.oesTex);
            l.st.setDefaultBufferSize(l.size.getWidth(), l.size.getHeight());
            l.surface = new Surface(l.st);
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    l.camera = d;
                    try {
                        d.createCaptureSession(java.util.Collections.singletonList(l.surface),
                                new CameraCaptureSession.StateCallback() {
                                    @Override
                                    public void onConfigured(CameraCaptureSession s) {
                                        l.session = s;
                                        try {
                                            CaptureRequest.Builder rb = d.createCaptureRequest(
                                                    CameraDevice.TEMPLATE_PREVIEW);
                                            rb.addTarget(l.surface);
                                            s.setRepeatingRequest(rb.build(), null, gl);
                                            l.streaming = true;
                                        } catch (Exception e) {
                                            if (logFn != null) {
                                                logFn.accept(POS[i] + " 四向：起流失败 "
                                                        + e.getMessage());
                                            }
                                        }
                                    }

                                    @Override
                                    public void onConfigureFailed(CameraCaptureSession s) {
                                        if (logFn != null) {
                                            logFn.accept(POS[i] + " 四向：session 配置失败");
                                        }
                                    }
                                }, gl);
                    } catch (Exception e) {
                        if (logFn != null) {
                            logFn.accept(POS[i] + " 四向：建 session 失败 " + e.getMessage());
                        }
                    }
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    l.streaming = false;
                    if (logFn != null) {
                        logFn.accept(POS[i] + " 四向：相机断开（该格留黑）");
                    }
                }

                @Override
                public void onError(CameraDevice d, int error) {
                    l.streaming = false;
                    if (logFn != null) {
                        logFn.accept(POS[i] + " 四向：相机打开失败 err=" + error);
                    }
                }
            }, gl);
        } catch (Exception e) {
            if (logFn != null) {
                logFn.accept(POS[i] + " 四向：开相机失败 " + e.getMessage());
            }
        }
    }

    // ---------------- EGL / shader ----------------

    private boolean initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            return false;
        }
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) {
            return false;
        }
        int[] cfgAttrs = {
                EGL14.EGL_SURFACE_TYPE,
                EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE};
        int[] num = new int[1];
        EGLConfig[] cfgs = new EGLConfig[1];
        if (!EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, cfgs, 0, 1, num, 0) || num[0] < 1) {
            return false;
        }
        eglConfig = cfgs[0];
        int[] ctxAttrs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig,
                EGL14.EGL_NO_CONTEXT, ctxAttrs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            return false;
        }
        quad = java.nio.ByteBuffer.allocateDirect(8 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});
        quad.position(0);
        return true;
    }

    private void initShader() {
        int vs = compile(GLES20.GL_VERTEX_SHADER, VERT, "顶点");
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAG, "片元");
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            throw new IllegalStateException("shader link 失败: "
                    + GLES20.glGetProgramInfoLog(program));
        }
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
        uStMatLoc = GLES20.glGetUniformLocation(program, "uSTMat");
        uTexLoc = GLES20.glGetUniformLocation(program, "uTex");
        uCropLoc = GLES20.glGetUniformLocation(program, "uCrop");
        GLES20.glUseProgram(program);
        GLES20.glUniform1i(uTexLoc, 0);
    }

    private int compile(int type, String src, String label) {
        int sh = GLES20.glCreateShader(type);
        if (sh == 0) {
            throw new IllegalStateException(label + "shader 创建失败（无 current context?）");
        }
        GLES20.glShaderSource(sh, src);
        GLES20.glCompileShader(sh);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            throw new IllegalStateException(label + "shader 编译失败: "
                    + GLES20.glGetShaderInfoLog(sh));
        }
        return sh;
    }

    // ---------------- 释放 ----------------

    private void releaseRecorder() {
        try {
            if (recorder != null) {
                recorder.stop();
            }
        } catch (Throwable ignore) {
        }
        try {
            if (recorder != null) {
                recorder.release();
            }
        } catch (Throwable ignore) {
        }
        recorder = null;
    }

    private void releaseOneRecorder(MediaRecorder mr) {
        try {
            mr.stop();
        } catch (Throwable ignore) {
        }
        try {
            mr.release();
        } catch (Throwable ignore) {
        }
    }

    private void releaseLane(Lane l) {
        if (l == null) {
            return;
        }
        try {
            if (l.session != null) {
                l.session.close();
            }
        } catch (Exception ignore) {
        }
        try {
            if (l.camera != null) {
                l.camera.close();
            }
        } catch (Exception ignore) {
        }
        try {
            if (l.surface != null) {
                l.surface.release();
            }
        } catch (Exception ignore) {
        }
        try {
            if (l.st != null) {
                l.st.release();
            }
        } catch (Exception ignore) {
        }
        l.session = null;
        l.camera = null;
        l.surface = null;
        l.st = null;
        l.streaming = false;
    }

    private void releaseEgl() {
        if (outSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, outSurface);
            outSurface = EGL14.EGL_NO_SURFACE;
        }
        if (eglContext != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglDestroyContext(eglDisplay, eglContext);
            eglContext = EGL14.EGL_NO_CONTEXT;
        }
        // v1.95：绝不 eglTerminate 共享的 default display——它同时是系统 UI
        // 渲染线程（HWUI）的 display，terminate 会拆掉整个进程的 EGL 资源，
        // UI 一重绘就 native crash（停止录制偶现闪退的根因）
        if (motionSampler != null) { // P7a.5：释放检测旁路
            motionSampler.releaseGL();
            motionSampler = null;
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        eglReady = false;
    }

    // ---------------- 工具 ----------------

    private static final String[] POS = {"前", "后", "左", "右"};

    private boolean hasCamera(String id) {
        try {
            for (String s : cm.getCameraIdList()) {
                if (s.equals(id)) {
                    return true;
                }
            }
        } catch (Exception ignore) {
        }
        return false;
    }

    /** ≤1280×960 面积最大档；无小档回落 sizes[0]（本机 HAL 只有 1280×960） */
    private Size pickSize(String camId) throws Exception {
        CameraCharacteristics ch = cm.getCameraCharacteristics(camId);
        StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(SurfaceTexture.class);
        Size best = null;
        long bestA = -1;
        if (sizes != null) {
            for (Size s : sizes) {
                if (s.getWidth() <= LANE_MAX_W && s.getHeight() <= LANE_MAX_H) {
                    long a = (long) s.getWidth() * s.getHeight();
                    if (a > bestA) {
                        bestA = a;
                        best = s;
                    }
                }
            }
            if (best == null && sizes.length > 0) {
                best = sizes[0];
            }
        }
        return best != null ? best : new Size(1280, 960);
    }

    private void notifyStarted() {
        final File f = recordFile;
        main.post(() -> {
            if (!running || listener == null) {
                return;
            }
            listener.onRecordStarted("quad", f, new Size(outW, outH));
        });
    }

    private void reportRecError(File partial, String msg) {
        final File f = partial;
        main.post(() -> {
            if (listener != null) {
                listener.onRecordError("quad", msg, f);
            }
        });
    }

    private void fail(String msg) {
        running = false;
        HandlerThread t = glThread;
        if (t != null) {
            t.quitSafely();
        }
        glThread = null;
        gl = null;
        main.post(() -> {
            if (listener != null) {
                listener.onError("quad", msg);
            }
        });
    }
}
