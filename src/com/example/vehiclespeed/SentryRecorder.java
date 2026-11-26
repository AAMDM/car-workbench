package com.example.vehiclespeed;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;

import java.io.File;

/**
 * 哨兵单路纯录制引擎（P6.5 解耦 + P6.6 在线切换）。
 * 与预览零关联：不挂 TextureView、不建预览流，session 只含录制 surface，
 * 息屏/后台/无界面均可录。四路 = 4 实例并发。
 *
 * 分段轮换（P6.6，双通道）：
 *   A. 在线切换（优先）：切段时旧 session/旧 recorder 全程存活——预建新
 *      recorder（新文件）+ 新 session → onConfigured → 新 session 出帧 →
 *      旧段 recorder.stop() 落盘 → 旧 session.close() → 新段 start。
 *      切换间隙理论接近 0，且相机不重开（少一次 HAL open/close 折腾）。
 *   B. 相机重启式（回落，v1.87 已验证）：收段 → 关相机 → 重开 → 起新段。
 *      触发条件：预建/配置/起录失败，或切换后 2s 首帧确认无数据写入。
 *
 * 首帧确认：切换后 2s 检查新文件长度，为 0 = 编码器没出数据 → 回落。
 * 每路经 logFn 上报「在线切换成功 / 回落重启」，实测决定 A 通道去留。
 */
public final class SentryRecorder {

    /** P4a/P5 录制参数：1280×960 上限 / 码率经 startRecording 注入 / 帧率 30 */
    private static final int REC_MAX_W = 1280;
    private static final int REC_MAX_H = 960;
    private static final int REC_FPS = 30;

    private final CameraManager cm;
    private final String camId;
    private final SentryCamListener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.function.Consumer<String> logFn;

    private CameraDevice camera;
    private CameraCaptureSession session;
    private MediaRecorder recorder;
    private File recordFile;
    private Size recordSize;

    // ---- P6.6 在线切换预建态（切换窗口期与正式态并存，全部只碰主线程） ----
    private MediaRecorder nextRecorder;
    private CameraCaptureSession nextSession;
    private File nextFile;
    private Size nextSize;
    private boolean switching;
    private Runnable pendingVerify; // 首帧确认任务（切换完成/中止时撤销）

    private File segDir;       // 当前段所在会话目录（startRecording/rotateSegment 注入）
    private String segTag;     // 文件名标签（front/rear/left/right）
    private int recBitRate = 4_000_000;

    private volatile boolean closed;
    private volatile boolean opened;
    private volatile boolean recording;
    private boolean opening;    // openCamera 已发出未回调（防双重 open）
    private boolean pendingRec; // 起录时相机未开：挂起请求，onOpened 后自动起第一段
    private boolean wantRec;    // 已下录制单（failSafe 自动重试的条件）
    private int retryOpen;      // 起录窗口被系统断连的自动重试计数（≤2）

    public SentryRecorder(Context ctx, String camId, SentryCamListener listener,
                          java.util.function.Consumer<String> logFn) {
        this.cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        this.camId = camId;
        this.listener = listener;
        this.logFn = logFn;
    }

    public String getCamId() {
        return camId;
    }

    public boolean isOpened() {
        return opened;
    }

    public boolean isRecording() {
        return recording;
    }

    /** P6 开始/继续录制（异步）。目录与文件名由外层注入，本类不自设定时器 */
    public void startRecording(File dir, String tag, int bitMbps) {
        if (closed) {
            reportRecError(new File(dir, tag), "实例已关闭");
            return;
        }
        if (recording) {
            reportRecError(new File(dir, tag), "已在录制中");
            return;
        }
        segDir = dir;
        segTag = tag;
        recBitRate = bitMbps > 0 ? bitMbps * 1_000_000 : 4_000_000;
        wantRec = true;
        if (camera == null) {
            pendingRec = true;
            open();
            return;
        }
        openSegment();
    }

    /** P6 分段切片：外层统一时钟到点调用 */
    public void rotateSegment(File newDir) {
        if (closed || newDir == null) {
            return;
        }
        segDir = newDir;
        if (!recording) {
            // v1.88：未在录（相机重启窗口期）——只更新目标目录，
            // 相机开好后 openSegment 自然录进新目录，避免录回旧目录
            return;
        }
        if (switching) {
            return; // 上一刀还在切（正常间隔 ≥1 分钟，不应发生）
        }
        wantRec = true;
        onlineSwitch();
    }

    /** P6.6 A 通道：在线切换（旧 session/旧 recorder 全程存活） */
    private void onlineSwitch() {
        try {
            nextFile = new File(segDir, segTag + ".mp4");
            nextSize = pickRecordSize();
            MediaRecorder mr = new MediaRecorder();
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setOutputFile(nextFile.getAbsolutePath());
            mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            mr.setVideoSize(nextSize.getWidth(), nextSize.getHeight());
            mr.setVideoEncodingBitRate(recBitRate);
            mr.setVideoFrameRate(REC_FPS);
            mr.prepare();
            nextRecorder = mr;
            switching = true;
            camera.createCaptureSession(
                    java.util.Collections.singletonList(mr.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            if (closed) {
                                s.close();
                                return;
                            }
                            if (!recording || recorder == null) {
                                // 切换窗口期用户已停止：撤预建，走正常收段
                                cleanupNext();
                                switching = false;
                                return;
                            }
                            nextSession = s;
                            try {
                                CaptureRequest.Builder rb = camera.createCaptureRequest(
                                        CameraDevice.TEMPLATE_RECORD);
                                rb.addTarget(nextRecorder.getSurface());
                                rb.set(CaptureRequest.CONTROL_AF_MODE,
                                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                nextSession.setRepeatingRequest(rb.build(), null, main);
                                // 新 session 已接管出帧 → 旧段落盘 → 交接 → 新段起录
                                File oldFile = recordFile;
                                boolean oldOk = true;
                                try {
                                    recorder.stop();
                                } catch (Exception e) {
                                    oldOk = false; // 旧段无有效帧
                                }
                                releaseRecorder(); // 置 recording=false，随即恢复
                                recorder = nextRecorder;
                                session = nextSession;
                                recordFile = nextFile;
                                recordSize = nextSize;
                                nextRecorder = null;
                                nextSession = null;
                                recording = true;
                                recorder.start();
                                scheduleFirstFrameCheck();
                                switching = false;
                                final boolean fok = oldOk;
                                final File ff = oldFile;
                                main.post(() -> {
                                    if (listener != null) {
                                        listener.onRecordStopped(camId, ff, fok);
                                    }
                                });
                                notifyStarted();
                                if (logFn != null) {
                                    logFn.accept(camId + " 切片：在线切换成功");
                                }
                            } catch (Exception e) {
                                fallbackRestart("在线切换起录失败(" + e.getMessage() + ")");
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            fallbackRestart("在线切换 session 配置失败");
                        }
                    }, main);
        } catch (Exception e) {
            fallbackRestart("在线切换预建失败(" + e.getMessage() + ")");
        }
    }

    /** 切换后 2s 首帧确认：文件无数据 = 编码器没出帧 → 回落相机重启 */
    private void scheduleFirstFrameCheck() {
        cancelFirstFrameCheck();
        pendingVerify = () -> {
            pendingVerify = null;
            if (!closed && recording && recordFile != null
                    && recordFile.length() == 0) {
                fallbackRestart("在线切换后 2s 无数据（首帧确认失败）");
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

    /** P6.6 B 通道回落：清预建 → 收旧段 → 相机重启式起新段（v1.87 已验证路径） */
    private void fallbackRestart(String why) {
        cleanupNext();
        switching = false;
        if (logFn != null) {
            logFn.accept(camId + " 切片回落相机重启: " + why);
        }
        cancelFirstFrameCheck();
        wantRec = true;
        stopSegment();   // 收旧段（ok 可能 false）+ 释放 recorder/session/相机
        pendingRec = true;
        open();          // 重开相机 → onOpened → openSegment 起新段（segDir 已是新目录）
    }

    /** 撤销预建资源（幂等） */
    private void cleanupNext() {
        try {
            if (nextSession != null) {
                nextSession.close();
            }
        } catch (Exception ignore) {
        }
        nextSession = null;
        try {
            if (nextRecorder != null) {
                nextRecorder.stop();
            }
        } catch (Throwable ignore) {
        }
        try {
            if (nextRecorder != null) {
                nextRecorder.release();
            }
        } catch (Throwable ignore) {
        }
        nextRecorder = null;
        nextFile = null;
        nextSize = null;
    }

    /** 停止录制（同步收文件 + 关相机）。stop 失败（无有效帧）置 ok=false */
    public void stopRecording() {
        wantRec = false;
        if (pendingRec) {
            // 起录窗口期（相机未开、recorder 未备）撤单：相机随后开成也不起录
            pendingRec = false;
            return;
        }
        if (switching) {
            // 切换窗口期停止：撤预建，走正常收段
            cleanupNext();
            switching = false;
        }
        cancelFirstFrameCheck();
        stopSegment();
    }

    /** 收当前段并释放全部相机资源（用户停止与回落重启共用） */
    private void stopSegment() {
        if (recorder == null && !recording) {
            return;
        }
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
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception ignore) {
        }
        session = null;
        try {
            if (camera != null) {
                camera.close();
            }
        } catch (Exception ignore) {
        }
        camera = null;
        opened = false;
        final boolean fok = ok;
        final File ff = f;
        main.post(() -> {
            if (listener != null && ff != null) {
                listener.onRecordStopped(camId, ff, fok);
            }
        });
    }

    /** 起一段：<segDir>/<segTag>.mp4 → prepare → record-only session → start */
    private void openSegment() {
        try {
            File out = new File(segDir, segTag + ".mp4");
            recordFile = out;
            recordSize = pickRecordSize();
            MediaRecorder mr = new MediaRecorder();
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setOutputFile(out.getAbsolutePath());
            mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            mr.setVideoSize(recordSize.getWidth(), recordSize.getHeight());
            mr.setVideoEncodingBitRate(recBitRate);
            mr.setVideoFrameRate(REC_FPS);
            mr.prepare();
            recorder = mr;
            rebuildForRecord();
        } catch (Exception e) {
            releaseRecorder(); // prepare/重建失败：清干净 recorder
            reportRecError(recordFile, "启动失败: " + e.getMessage());
        }
    }

    /** record-only session（单录制 surface，TEMPLATE_RECORD），onConfigured 后 start */
    private void rebuildForRecord() {
        try {
            camera.createCaptureSession(
                    java.util.Collections.singletonList(recorder.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            if (closed || camera == null || recorder == null) {
                                s.close();
                                return;
                            }
                            session = s;
                            try {
                                CaptureRequest.Builder rb = camera.createCaptureRequest(
                                        CameraDevice.TEMPLATE_RECORD);
                                rb.addTarget(recorder.getSurface());
                                rb.set(CaptureRequest.CONTROL_AF_MODE,
                                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                session.setRepeatingRequest(rb.build(), null, main);
                                recorder.start();
                                recording = true;
                                retryOpen = 0; // 起录成功，重置断连重试计数
                                final File f = recordFile;
                                final Size sz = recordSize;
                                main.post(() -> {
                                    if (!closed && listener != null) {
                                        listener.onRecordStarted(camId, f, sz);
                                    }
                                });
                            } catch (Exception e) {
                                releaseRecorder();
                                reportRecError(recordFile, "起录失败: " + e.getMessage());
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            releaseRecorder();
                            reportRecError(recordFile, "录制 session 配置失败");
                        }
                    }, main);
        } catch (Exception e) {
            releaseRecorder();
            reportRecError(recordFile, "录制重建失败: " + e.getMessage());
        }
    }

    private void notifyStarted() {
        final File f = recordFile;
        final Size sz = recordSize;
        main.post(() -> {
            if (!closed && listener != null) {
                listener.onRecordStarted(camId, f, sz);
            }
        });
    }

    /** 录制分辨率：MediaRecorder 支持档里选 ≤1280×960 面积最大档；空表回落 720p */
    private Size pickRecordSize() throws Exception {
        CameraCharacteristics ch = cm.getCameraCharacteristics(camId);
        StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(MediaRecorder.class);
        Size best = null;
        long bestA = -1;
        if (sizes != null) {
            for (Size s : sizes) {
                if (s.getWidth() <= REC_MAX_W && s.getHeight() <= REC_MAX_H) {
                    long a = (long) s.getWidth() * s.getHeight();
                    if (a > bestA) {
                        bestA = a;
                        best = s;
                    }
                }
            }
        }
        return best != null ? best : new Size(1280, 720);
    }

    /** 释放 recorder（幂等）；录制 Surface 随 recorder 释放 */
    private void releaseRecorder() {
        try {
            if (recorder != null) {
                recorder.stop();
            }
        } catch (Throwable ignore) {
            // 未 start 过的 recorder stop 必抛，忽略
        }
        try {
            if (recorder != null) {
                recorder.release();
            }
        } catch (Throwable ignore) {
        }
        recorder = null;
        recording = false;
    }

    private void reportRecError(File partial, String msg) {
        wantRec = false; // 起录失败，不再自动重试（等下次手动/切段触发）
        final File f = partial;
        main.post(() -> {
            if (listener != null) {
                listener.onRecordError(camId, msg, f);
            }
        });
    }

    /** 打开相机（幂等，含防重入） */
    private void open() {
        if (closed || camera != null || opened || opening) {
            return;
        }
        try {
            if (!hasCamera(camId)) {
                fail("无此摄像头 ID（枚举列表里没有 " + camId + "）");
                return;
            }
            opening = true;
            cm.openCamera(camId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    if (closed) {
                        d.close();
                        return;
                    }
                    opening = false;
                    camera = d;
                    opened = true;
                    main.post(() -> {
                        if (!closed && listener != null) {
                            listener.onOpened(camId, null); // 后台无预览流，size=null
                        }
                    });
                    if (pendingRec) {
                        pendingRec = false;
                        openSegment();
                    }
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    d.close();
                    failSafe("相机连接断开");
                }

                @Override
                public void onError(CameraDevice d, int error) {
                    d.close();
                    failSafe("相机打开失败 err=" + error);
                }
            }, main);
        } catch (SecurityException se) {
            opening = false;
            fail("缺少 CAMERA 权限");
        } catch (Exception e) {
            opening = false;
            fail("openCamera: " + e.getMessage());
        }
    }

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

    /** 关闭并释放（幂等，可重复调用） */
    public void close() {
        closed = true;
        opened = false;
        opening = false;
        wantRec = false;
        cancelFirstFrameCheck();
        cleanupNext();
        switching = false;
        releaseRecorder();
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception ignore) {
        }
        try {
            if (camera != null) {
                camera.close();
            }
        } catch (Exception ignore) {
        }
        session = null;
        camera = null;
    }

    private void fail(String msg) {
        closed = true;
        main.post(() -> {
            if (listener != null) {
                listener.onError(camId, msg);
            }
        });
    }

    /** 相机回调线程里的失败路径：释放资源；起录窗口被断连时自动重试（≤2 次） */
    private void failSafe(String msg) {
        opening = false;
        cancelFirstFrameCheck();
        cleanupNext();
        switching = false;
        releaseRecorder();
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception ignore) {
        }
        session = null;
        camera = null;
        opened = false;
        if (wantRec && !closed && retryOpen < 2) {
            retryOpen++;
            main.postDelayed(() -> {
                if (!closed && camera == null && !opened) {
                    open();
                }
            }, 800);
            return;
        }
        fail(msg);
    }
}
