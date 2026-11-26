package com.example.vehiclespeed;

/**
 * v2.90 方向盘按键捕获（自 MainActivity 机械迁出，逻辑零改动）。
 */
public final class KeyCapturePage {

    private KeyCapturePage() {
    }

// ---------------- v1.45 方向盘按键捕获（引擎 evdev 直读） ----------------
    // 厂商键值经 uinput 注入虚拟键盘「SVP UINPUT KEYBOARD」，evdev 层平时就有事件
    // （WMS 拦截层挡住了窗口分发，但挡不住 root 引擎直读 /dev/input/eventX）。
    // 捕获：act.bridge.startKeyCapture() 下发请求，下一个按下事件的扫描码以
    // {"t":"keycap","code":N} 从事件通道推回，收到即填入并自动结束。
    static volatile boolean keyCapturing = false;
    static java.util.function.IntConsumer keyCaptureCb;

    /** RuleUi 调用：开始按键捕获，收到第一个按下事件后回调扫描码（UI 线程）并自动结束。
     *  失败时回调 -1。返回 false=服务未连接（连回调都不会发生）。 */
    static boolean start(MainActivity act, java.util.function.IntConsumer cb) {
        if (!act.ensure()) {
            return false;
        }
        keyCaptureCb = cb;
        keyCapturing = true;
        act.executor.execute(() -> {
            try {
                String r = act.bridge.startKeyCapture();
                if (r == null || !r.contains("\"ok\":true")) {
                    keyCapturing = false;
                    final java.util.function.IntConsumer f = keyCaptureCb;
                    keyCaptureCb = null;
                    act.ui.post(() -> {
                        act.log("✗ 按键捕获启动失败: " + r);
                        if (f != null) {
                            f.accept(-1);
                        }
                    });
                }
            } catch (Throwable t) {
                keyCapturing = false;
                final java.util.function.IntConsumer f = keyCaptureCb;
                keyCaptureCb = null;
                act.ui.post(() -> {
                    act.log("✗ 按键捕获异常: " + t.getMessage());
                    if (f != null) {
                        f.accept(-1);
                    }
                });
            }
        });
        return true;
    }

    /** 捕获结束（成功/取消/对话框关闭都走这里） */
    static void stop(MainActivity act) {
        if (!keyCapturing) {
            return;
        }
        keyCapturing = false;
        keyCaptureCb = null;
        act.executor.execute(() -> {
            try {
                if (act.bridge != null) {
                    act.bridge.stopKeyCapture();
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /** 捕获态事件处理：只认 {"t":"keycap","code":N}（引擎 evdev 推回的按下扫描码） */
    static void handle(MainActivity act, String json) {
        try {
            String codeStr = act.jsonNum(json, "code");
            if (codeStr == null) {
                return;
            }
            final int code = (int) Double.parseDouble(codeStr);
            final java.util.function.IntConsumer cb = keyCaptureCb;
            stop(act);
            if (cb != null) {
                cb.accept(code); // 已在 UI 线程（handleEvent post 过来的）
            }
        } catch (Throwable ignored) {
        }
    }

    /** 捕获态（handleEvent 分发用） */
    static boolean capturing() {
        return keyCapturing;
    }
}
