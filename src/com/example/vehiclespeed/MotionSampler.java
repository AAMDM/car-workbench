package com.example.vehiclespeed;

import android.content.Context;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * P7a.5：运动检测采样器（GL 旁路共享件，QuadRecorder 生产接线用）。
 *
 * GL 线程只调三个方法：initGL()（FBO 就绪）/ tick(drawer)（每帧）/ releaseGL()；
 * 检测计算收敛在内部独立低优线程（GL 只出帧，检测线程只碰 byte[]）。
 * 采样：四路重画到 128×96 FBO → readPixels 48KB → 每 ~15 帧（约 2fps）一次。
 * 灵敏度读 SentryPrefs.motionSens。
 */
public final class MotionSampler {

    /** GL 线程回调：把四路画进当前 framebuffer（调用方复用自己的 drawLane） */
    public interface LaneDrawer {
        void draw(int w, int h);
    }

    private final int lanes;
    private final MotionDetector detector;
    private final java.util.function.Consumer<String> detectCb;
    private HandlerThread detThread;
    private Handler detHandler;
    private final int[] fb = new int[1];
    private final int[] fbTex = new int[1];
    private ByteBuffer readBuf;
    private final byte[] copy = new byte[MotionDetector.W * MotionDetector.H * 4];
    private int tick;
    private boolean ready;

    public MotionSampler(Context ctx, int lanes,
                         MotionDetector.Listener motionCb,
                         java.util.function.Consumer<String> detectCb) {
        this.lanes = lanes;
        detThread = new HandlerThread("motion-det");
        detThread.start();
        detHandler = new Handler(detThread.getLooper());
        detector = new MotionDetector(lanes, motionCb, SentryPrefs.motionSens(ctx));
        this.detectCb = detectCb;
    }

    /** GL 线程调用（需 current context）。失败返回 false（检测禁用，录制不受影响） */
    public boolean initGL() {
        try {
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
            int st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                return false;
            }
            readBuf = ByteBuffer.allocateDirect(MotionDetector.W * MotionDetector.H * 4)
                    .order(ByteOrder.nativeOrder());
            ready = true;
            return true;
        } catch (Throwable t) {
            ready = false;
            return false;
        }
    }

    /** GL 线程每帧调用：到点渲染 FBO + 读回 + 投递检测线程（约 2fps） */
    public void tick(LaneDrawer drawer) {
        tick++;
        if (!ready || tick % 15 != 0) {
            return;
        }
        try {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]);
            GLES20.glViewport(0, 0, MotionDetector.W, MotionDetector.H);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            drawer.draw(MotionDetector.W, MotionDetector.H);
            readBuf.rewind();
            GLES20.glReadPixels(0, 0, MotionDetector.W, MotionDetector.H,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readBuf);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            readBuf.get(copy);
            readBuf.rewind();
            final byte[] frame = copy.clone(); // 检测线程持独立副本
            Handler dh = detHandler;
            if (dh != null) {
                dh.post(() -> {
                    try {
                        detector.feed(frame, SystemClock.uptimeMillis());
                        if (detectCb != null) {
                            detectCb.accept(detector.snapshot());
                        }
                    } catch (Throwable ignore) {
                    }
                });
            }
        } catch (Throwable ignore) {
        }
    }

    /** GL 线程调用：删 FBO + 退出检测线程 */
    public void releaseGL() {
        ready = false;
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
        HandlerThread t = detThread;
        if (t != null) {
            t.quitSafely();
        }
        detThread = null;
        detHandler = null;
    }
}
