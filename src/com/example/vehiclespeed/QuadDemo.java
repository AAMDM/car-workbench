package com.example.vehiclespeed;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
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
import android.view.TextureView;

import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * P9a-1：四向 GL 合成显示 demo（不含录制，与现有引擎零耦合）。
 *
 * 架构（遵守四条禁令）：
 *  - 单 GL 线程：EGL 初始化、4 路 SurfaceTexture 创建/updateTexImage、绘制、
 *    swap 全部收敛在同一个 HandlerThread（相机回调也挂在它上面）——无跨线程 GL
 *  - 单 EGL context：四路 OES 纹理同 context 创建，无共享问题
 *  - latest-frame 语义：SurfaceTexture 天然只保最新帧，不引入帧队列
 *  - 渲染循环 ~30fps 持续消费（updateTexImage），防止堵相机 pipeline
 *
 * 数据流：4×camera → 4×SurfaceTexture(OES 纹理) → 单 GL 线程 updateTexImage →
 *         2×2 glViewport 绘制 → EGL window surface(TextureView) 显示
 */
public final class QuadDemo {

    public interface Callback {
        /** 状态行（已切主线程） */
        void onStatus(String msg);

        /** P7a：检测数据快照（已切主线程，~2fps） */
        void onDetect(String msg);
    }

    private static final int OUT_W = 1920; // 合成输出（2×2 等比 4:3，每格 960×720）
    private static final int OUT_H = 1440;
    private static final int LANE_MAX_W = 640;   // 每路预览流上限（省内存，与 P1 同档）
    private static final int LANE_MAX_H = 480;
    private static final long FRAME_MS = 33;     // ~30fps 渲染循环

    private static final String VERT =
            "attribute vec2 aPos;\n"
            + "uniform mat4 uSTMat;\n"
            + "varying vec2 vUV;\n"
            + "void main() {\n"
            + "  gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "  vec4 uv = uSTMat * vec4(aPos.x * 0.5 + 0.5, aPos.y * 0.5 + 0.5, 0.0, 1.0);\n"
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
    private final Context ctx; // P7b：读灵敏度设置
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());

    private HandlerThread glThread;
    private Handler gl;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLConfig eglConfig;
    private EGLSurface outSurface = EGL14.EGL_NO_SURFACE;
    private int program;
    private int aPosLoc, uStMatLoc, uTexLoc;
    private FloatBuffer quad;

    private TextureView tvOut;          // 显示端
    private volatile boolean outReady;  // TextureView SurfaceTexture 已接管
    private volatile boolean running;
    private volatile boolean eglReady;  // EGL display/context/config 已初始化
    private volatile SurfaceTexture pendingOut; // EGL 就绪前到达的输出面（v1.92 竞态修复）

    private static final class Lane {
        String camId;
        CameraDevice camera;
        CameraCaptureSession session;
        SurfaceTexture st;
        Surface surface;
        int oesTex = -1;
        Size size;
        boolean streaming;
        final float[] mat = new float[16]; // P7a：最近帧纹理变换矩阵（FBO 采样复用）
    }

    private final Lane[] lanes = new Lane[4];

    // ---- P7a：运动检测旁路 ----
    private MotionDetector motion;                          // 算法（检测线程调用）
    private HandlerThread motionThread;                     // 独立低优检测线程
    private Handler motionHandler;
    private final int[] fb = new int[1];                    // 128×96 离屏 FBO
    private final int[] fbTex = new int[1];
    private java.nio.ByteBuffer readBuf;                    // readPixels 直读缓冲
    private final byte[] sampleCopy = new byte[MotionDetector.W * MotionDetector.H * 4];
    private int sampleTick;

    public QuadDemo(Context ctx, Callback cb) {
        this.cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        this.ctx = ctx;
        this.cb = cb;
    }

    /** 开启：glThread 启动 → EGL + shader → 四路开相机；输出面由 TextureView 回调接入 */
    public void start(TextureView tv, String[] camIds) {
        if (running) {
            return;
        }
        running = true;
        tvOut = tv;
        glThread = new HandlerThread("quad-gl");
        glThread.start();
        gl = new Handler(glThread.getLooper());
        for (int i = 0; i < 4; i++) {
            Lane l = new Lane();
            l.camId = camIds[i];
            lanes[i] = l;
        }
        // TextureView 已就绪（页面刚可见）→ 挂起待接管；否则挂监听等 available。
        // 注意：attachOutput 内部会等 EGL 就绪（v1.92 修复：与 initPipeline 的竞态）
        if (tvOut.isAvailable()) {
            pendingOut = tvOut.getSurfaceTexture();
        } else {
            tvOut.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    pendingOut = st;
                    attachOutput();
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    onOutputDestroyed();
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                }
            });
        }
        gl.post(this::initPipeline);
        status("四向 demo：GL 线程启动，开四路相机…");
    }

    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        final HandlerThread t = glThread;
        if (gl != null) {
            gl.post(() -> {
                releasePipeline();
                if (t != null) {
                    t.quitSafely();
                }
            });
        }
        glThread = null;
        gl = null;
        status("四向 demo 已关闭");
    }

    public boolean isRunning() {
        return running;
    }

    // ---------------- GL 线程 ----------------

    private void initPipeline() {
        try {
            if (!initEgl()) {
                status("✗ EGL 初始化失败");
                return;
            }
            // 关键修复：所有 GL 调用（shader/纹理）都必须有 current context——
            // 输出面未必就绪，先绑 1×1 pbuffer 作为初始化基座
            int[] pbAttrs = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            EGLSurface pb = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbAttrs, 0);
            if (pb == EGL14.EGL_NO_SURFACE
                    || !EGL14.eglMakeCurrent(eglDisplay, pb, pb, eglContext)) {
                status("✗ pbuffer 基座 makeCurrent 失败");
                return;
            }
            initShader();
            // P7b-2：灵敏度=关闭（档位 3）→ 不建检测旁路（FBO/检测线程都不建，零开销）
            boolean detOff = SentryPrefs.motionSens(ctx) == 3;
            // P7a：检测线程 + 128×96 FBO（pbuffer context 下创建，供渲染循环旁路采样）
            if (detOff) {
                status("运动检测已关闭（灵敏度=关闭，改后下次开启生效）");
            } else {
                motionThread = new HandlerThread("quad-motion");
                motionThread.start();
                motionHandler = new Handler(motionThread.getLooper());
                motion = new MotionDetector(4, (lane, ts, score) -> {
                    Handler mh = motionHandler;
                    if (mh != null) {
                        mh.post(() -> {
                            if (cb != null) {
                                cb.onStatus("⚠ 检测到运动 [" + (lane < 2 ? (lane == 0 ? "前" : "后")
                                        : (lane == 2 ? "左" : "右")) + "] 强度:" + score);
                            }
                        });
                    }
                }, SentryPrefs.motionSens(ctx));
                GLES20.glGenFramebuffers(1, fb, 0);
                GLES20.glGenTextures(1, fbTex, 0);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fbTex[0]);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                        MotionDetector.W, MotionDetector.H, 0, GLES20.GL_RGBA,
                        GLES20.GL_UNSIGNED_BYTE, null);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                        GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                        GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
                        GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fbTex[0], 0);
                int fboStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                if (fboStatus != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    status("✗ 检测 FBO 创建失败 status=" + fboStatus);
                    motion = null;
                } else {
                    readBuf = java.nio.ByteBuffer.allocateDirect(
                            MotionDetector.W * MotionDetector.H * 4)
                            .order(java.nio.ByteOrder.nativeOrder());
                    status("检测管线就绪 128×96");
                }
            }
            for (int i = 0; i < 4; i++) {
                openLane(i);
            }
            eglReady = true;
            attachOutput(); // v1.92：EGL 就绪后接管挂起中的输出面（竞态修复）
            gl.postDelayed(renderTick, FRAME_MS);
        } catch (Throwable t) {
            status("✗ GL 管线初始化失败: " + t.getMessage());
        }
    }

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
                EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT, // pbuffer：初始化期 makeCurrent 基座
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
        // GLES 要求 direct + nativeOrder buffer（堆 Buffer 会抛 must use a native order direct buffer）
        quad = java.nio.ByteBuffer.allocateDirect(8 * 4)
                .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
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

    private void openLane(int i) {
        Lane l = lanes[i];
        try {
            if (l.camId == null || l.camId.isEmpty()) {
                status(POS[i] + "：ID 未配置，跳过");
                return;
            }
            if (!hasCamera(l.camId)) {
                status(POS[i] + "：无此摄像头 " + l.camId);
                return;
            }
            // OES 纹理 + SurfaceTexture 必须在 GL 线程（context current）创建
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
            l.size = pickSize(l.camId);
            if (l.size == null) {
                status(POS[i] + "：无可用预览档位");
                return;
            }
            l.st = new SurfaceTexture(l.oesTex);
            l.st.setDefaultBufferSize(l.size.getWidth(), l.size.getHeight());
            l.surface = new Surface(l.st);
            cm.openCamera(l.camId, new CameraDevice.StateCallback() {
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
                                            CaptureRequest.Builder rb =
                                                    d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                            rb.addTarget(l.surface);
                                            s.setRepeatingRequest(rb.build(), null, gl);
                                            l.streaming = true;
                                            status(POS[idxOf(l)] + "：出流 ✓ "
                                                    + l.size.getWidth() + "×" + l.size.getHeight());
                                        } catch (Exception e) {
                                            status(POS[idxOf(l)] + "：起流失败 " + e.getMessage());
                                        }
                                    }

                                    @Override
                                    public void onConfigureFailed(CameraCaptureSession s) {
                                        status(POS[idxOf(l)] + "：session 配置失败");
                                    }
                                }, gl);
                    } catch (Exception e) {
                        status(POS[idxOf(l)] + "：建 session 失败 " + e.getMessage());
                    }
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    status(POS[idxOf(l)] + "：相机断开");
                    l.streaming = false;
                }

                @Override
                public void onError(CameraDevice d, int error) {
                    status(POS[idxOf(l)] + "：相机打开失败 err=" + error);
                    l.streaming = false;
                }
            }, gl);
        } catch (Exception e) {
            status(POS[i] + "：开相机失败 " + e.getMessage());
        }
    }

    private int idxOf(Lane l) {
        for (int i = 0; i < 4; i++) {
            if (lanes[i] == l) {
                return i;
            }
        }
        return 0;
    }

    /** 渲染循环：单线程持续消费四路最新帧并合成（SurfaceTexture latest-frame 语义） */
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
            if (outReady && EGL14.eglMakeCurrent(eglDisplay, outSurface, outSurface, eglContext)) {
                GLES20.glViewport(0, 0, OUT_W, OUT_H);
                GLES20.glClearColor(0.05f, 0.05f, 0.05f, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glUseProgram(program);
                quad.position(0);
                GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, quad);
                GLES20.glEnableVertexAttribArray(aPosLoc);
                for (int i = 0; i < 4; i++) {
                    Lane l = lanes[i];
                    if (l == null || !l.streaming || l.st == null) {
                        continue;
                    }
                    try {
                        l.st.updateTexImage(); // 只取最新帧（无队列）
                        l.st.getTransformMatrix(l.mat); // P7a：缓存变换矩阵供 FBO 采样复用
                    } catch (Throwable t) {
                        continue; // 花屏/断流兜底：该格本帧跳过
                    }
                    drawLane(i, OUT_W, OUT_H);
                }
                GLES20.glFinish();
                EGL14.eglSwapBuffers(eglDisplay, outSurface);
                // ---- P7a：检测采样（每 ~15 帧一次 → 约 2fps），画小 FBO + 读回 ----
                sampleTick++;
                if (motion != null && fb != null && sampleTick % 15 == 0) {
                    sampleForMotion();
                }
            }
        } catch (Throwable t) {
            status("✗ 渲染异常: " + t.getMessage());
        }
        gh.postDelayed(renderTick, FRAME_MS); // v1.96：用本地引用（原 gl 字段竞态 NPE 崩溃点）
    }

    /** P7a：画单路象限（主渲染与 FBO 采样共用；纹理已 updateTexImage） */
    private void drawLane(int i, int w, int h) {
        Lane l = lanes[i];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, l.oesTex);
        GLES20.glUniformMatrix4fv(uStMatLoc, 1, false, l.mat, 0);
        // 2×2 象限：GL 原点在左下 → 前(0)左上、后(1)右上、左(2)左下、右(3)右下
        int col = i % 2;
        int row = 1 - (i / 2);
        GLES20.glViewport(col * w / 2, row * h / 2, w / 2, h / 2);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /** P7a：渲染四路到 128×96 FBO 并读回（GL 线程内，读回交检测线程计算） */
    private void sampleForMotion() {
        try {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]);
            GLES20.glViewport(0, 0, MotionDetector.W, MotionDetector.H);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUseProgram(program);
            quad.position(0);
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glEnableVertexAttribArray(aPosLoc);
            for (int i = 0; i < 4; i++) {
                Lane l = lanes[i];
                if (l != null && l.streaming) {
                    drawLane(i, MotionDetector.W, MotionDetector.H);
                }
            }
            readBuf.rewind();
            GLES20.glReadPixels(0, 0, MotionDetector.W, MotionDetector.H,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readBuf);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            readBuf.get(sampleCopy);
            readBuf.rewind();
            final byte[] frame = sampleCopy.clone(); // 检测线程持有独立副本
            motionHandler.post(() -> {
                try {
                    motion.feed(frame, android.os.SystemClock.uptimeMillis());
                    if (cb != null) {
                        cb.onDetect(motion.snapshot());
                    }
                } catch (Throwable ignore) {
                }
            });
        } catch (Throwable t) {
            status("✗ 检测采样异常: " + t.getMessage());
        }
    }

    // ---------------- 输出面（TextureView） ----------------

    /** 接管输出面：EGL 未就绪时挂起（pendingOut），initPipeline 完成后自动重试 */
    private void attachOutput() {
        Handler h = gl; // v1.96：stop 后到达的回调不得引用已置 null 的 gl
        if (h == null) {
            return;
        }
        h.post(() -> {
            if (!running) {
                return;
            }
            SurfaceTexture st = pendingOut;
            if (st == null) {
                return;
            }
            if (!eglReady) {
                return; // initPipeline 完成时会再调 attachOutput
            }
            try {
                st.setDefaultBufferSize(OUT_W, OUT_H);
                int[] attrs = {EGL14.EGL_NONE};
                outSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, st, attrs, 0);
                if (outSurface == EGL14.EGL_NO_SURFACE) {
                    status("✗ 输出 EGL surface 创建失败");
                    return;
                }
                outReady = true;
                status("输出面就绪 " + OUT_W + "×" + OUT_H);
            } catch (Throwable t) {
                status("✗ 输出面接管失败: " + t.getMessage());
            }
        });
    }

    private void onOutputDestroyed() {
        Handler h = gl; // v1.96：stop 后 gl 已置 null，TextureView 销毁回调再触发会 NPE
        if (h == null) {
            return;
        }
        h.post(() -> {
            outReady = false;
            pendingOut = null;
            if (outSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, outSurface);
                outSurface = EGL14.EGL_NO_SURFACE;
            }
        });
    }

    // ---------------- 释放 ----------------

    private void releasePipeline() {
        running = false;
        for (Lane l : lanes) {
            if (l == null) {
                continue;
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
        cancelRenderLoop();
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
        // UI 一重绘就 native crash（关闭合成/停止录制偶现闪退的根因）
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        outReady = false;
        eglReady = false;
        pendingOut = null;
        // P7a：释放检测旁路
        motion = null;
        sampleTick = 0;
        HandlerThread mt = motionThread;
        if (mt != null) {
            mt.quitSafely();
        }
        motionThread = null;
        motionHandler = null;
        try {
            if (fb[0] != 0) {
                GLES20.glDeleteFramebuffers(1, fb, 0);
                fb[0] = 0;
            }
            if (fbTex[0] != 0) {
                GLES20.glDeleteTextures(1, fbTex, 0);
                fbTex[0] = 0;
            }
        } catch (Throwable ignore) {
        }
    }

    private void cancelRenderLoop() {
        if (gl != null) {
            gl.removeCallbacks(renderTick);
        }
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

    /** 每路选档：≤640×480 面积最大；无小档回落 sizes[0]（本机 HAL 只有 1280×960 大档） */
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
        return best != null ? best : new Size(640, 480);
    }

    private void status(String msg) {
        main.post(() -> {
            if (cb != null) {
                cb.onStatus(msg);
            }
        });
    }
}
