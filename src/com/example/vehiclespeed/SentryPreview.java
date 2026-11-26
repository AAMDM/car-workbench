package com.example.vehiclespeed;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

/**
 * 哨兵单路预览（哨兵-P1/P2）——纯预览引擎，v1.86 起与录制彻底解耦：
 * 本类不持有任何录制状态/回调，只负责「开相机 → 出流到 TextureView」。
 * 录制走独立的 SentryRecorder 引擎，两者互不引用、互不影响；
 * 预览与录制互斥（同一路相机同一时刻只能被其中一个引擎持有）。
 *
 * Camera2 打开指定 ID → 独立 session → TextureView，TEMPLATE_PREVIEW 连续对焦。
 * 设计为可多实例：P2 四路并发 = 实例化 4 份互不干扰（每路独立 session）。
 * 显示端约定：TextureView 由外部持有；页面切走时外层用 INVISIBLE（不销毁
 * Surface），因此本类不做 surface 存续管理，attach() 时 Surface 已就绪即开路。
 */
public final class SentryPreview {

    /** P1 预览上限（省内存红线：2G 可用内存，4 路 ×640×480 buffer 足够小） */
    private static final int MAX_W = 640;
    private static final int MAX_H = 480;

    private final CameraManager cm;
    private final String camId;
    private final SentryCamListener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private TextureView texture;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private Size previewSize;
    private volatile boolean closed;
    private volatile boolean opened;
    private boolean opening; // openCamera 已发出未回调（防同一相机双重 open）

    public SentryPreview(Context ctx, String camId, SentryCamListener listener) {
        this.cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        this.camId = camId;
        this.listener = listener;
    }

    public String getCamId() {
        return camId;
    }

    public Size getPreviewSize() {
        return previewSize;
    }

    public boolean isOpened() {
        return opened;
    }

    /**
     * 绑定显示端并启动预览。若 Surface 已就绪立即开路；否则挂监听等 available。
     * 重复 attach 无害（已开路直接返回）。
     */
    public void attach(TextureView tv) {
        if (closed || opened || opening) {
            return;
        }
        texture = tv;
        if (texture.isAvailable()) {
            open();
        } else {
            texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    open();
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                }
            });
        }
    }

    /** 打开相机 → 建 session → 起流（内部幂等：已开/已关/重复回调直接跳过） */
    private void open() {
        if (closed || camera != null || opened || opening) {
            return;
        }
        if (texture == null || !texture.isAvailable()) {
            fail("Surface 未就绪");
            return;
        }
        try {
            if (!hasCamera(camId)) {
                fail("无此摄像头 ID（枚举列表里没有 " + camId + "）");
                return;
            }
            previewSize = pickSize();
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
                    createSession();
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

    private void createSession() {
        try {
            SurfaceTexture st = texture.getSurfaceTexture();
            if (st == null) {
                fail("SurfaceTexture 丢失");
                return;
            }
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            camera.createCaptureSession(java.util.Collections.singletonList(new Surface(st)),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            if (closed || camera == null) {
                                s.close();
                                return;
                            }
                            session = s;
                            try {
                                CaptureRequest.Builder rb = camera.createCaptureRequest(
                                        CameraDevice.TEMPLATE_PREVIEW);
                                rb.addTarget(new Surface(st));
                                rb.set(CaptureRequest.CONTROL_AF_MODE,
                                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                session.setRepeatingRequest(rb.build(), null, main);
                                opened = true;
                                main.post(() -> {
                                    if (!closed && listener != null) {
                                        listener.onOpened(camId, previewSize);
                                    }
                                });
                            } catch (Exception e) {
                                fail("起流失败: " + e.getMessage());
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            fail("session 配置失败（分辨率可能不受支持）");
                        }
                    }, main);
        } catch (Exception e) {
            fail("createSession: " + e.getMessage());
        }
    }

    /** 从支持的输出尺寸里挑 ≤640×480 中面积最大的一档；无小档回落 sizes[0]（本机 HAL 只有 1280×960 大档） */
    private Size pickSize() throws Exception {
        CameraCharacteristics ch = cm.getCameraCharacteristics(camId);
        StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(SurfaceTexture.class);
        Size best = null;
        long bestA = -1;
        if (sizes != null) {
            for (Size s : sizes) {
                if (s.getWidth() <= MAX_W && s.getHeight() <= MAX_H) {
                    long a = (long) s.getWidth() * s.getHeight();
                    if (a > bestA) {
                        bestA = a;
                        best = s;
                    }
                }
            }
            if (best == null && sizes.length > 0) {
                best = sizes[0]; // v1.91 修复：恢复 v1.85 回落逻辑（HAL 无小档时）
            }
        }
        return best != null ? best : new Size(640, 480);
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

    /** 相机回调线程里的失败路径：释放资源再报错 */
    private void failSafe(String msg) {
        opening = false;
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception ignore) {
        }
        session = null;
        camera = null;
        fail(msg);
    }
}
