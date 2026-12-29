package com.example.vehiclespeed;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * v1.45 方向盘按键 evdev 直读（root 引擎进程）。
 *
 * 车机实证（哪吒 S，2026-10）：
 *  - 方向盘键不走 VHAL HW_KEY_INPUT（厂商 VHAL config 无此属性，订阅收不到事件）；
 *  - 键值由厂商服务经 uinput 注入虚拟键盘「SVP UINPUT KEYBOARD」（/dev/input/eventX），
 *    evdev 层平时就有事件（getevent 实证：0x30c~0x320、0x3b0/0x3b1 等扫描码，
 *    均超过 Linux 标准 KEY_MAX=767，属厂商私有键值）；
 *  - App 窗口平时收不到这些键（WMS 拦截层放行规则；工程模式用 SWCKEY_STATE 广播放行），
 *    但 evdev 在拦截之前，root 直读即可全量旁路；
 *  - evdev 多读者语义：与系统 InputReader 并行读取互不抢事件（getevent 与系统共存实证）。
 *
 * 事件格式（64 位内核 struct input_event，24 字节，小端）：
 *   [0..15]  timeval（tv_sec 8B + tv_usec 8B）
 *   [16..17] type  u16   1=EV_KEY
 *   [18..19] code  u16   厂商扫描码（内部键值语义，规则匹配用它）
 *   [20..23] value s32   1=按下 0=抬起 2=长按重复（只取按下沿）
 */
public class EvdevKeyMonitor {

    /** 按下沿回调（evdev 线程） */
    public interface Listener {
        void onKeyDown(int code);
    }

    private static final String DEVICE_NAME = "SVP UINPUT KEYBOARD";
    private static final int EV_KEY = 1;
    private static final int EVENT_SIZE = 24;

    private volatile boolean running;
    private volatile boolean grabbed;
    private Thread thread;
    private FileInputStream fis;

    /**
     * v3.68 按键独占（EVIOCGRAB）：抢到后系统 InputReader 收不到该设备事件。
     * v3.74 起该功能已在规则引擎侧下线（调用点恒传 false 仅做释放），
     * 这里保留实现以兼容既有调用：无监听/无 fd 时视为无需操作，返回 null。
     *
     * @return null=成功；非 null=错误描述（调用方仅记录日志）
     */
    public synchronized String setGrab(boolean grab) {
        if (grabbed == grab) {
            return null;
        }
        if (!running || fis == null) {
            grabbed = grab; // 未在监听：无 fd 可抓取，仅同步状态
            return null;
        }
        int fd = fdOf(fis);
        if (fd < 0) {
            return "取 fd 失败";
        }
        // EVIOCGRAB = _IOW('E', 0x90, int)
        final int EVIOCGRAB = 0x40044590;
        try {
            Class<?> libcore = Class.forName("libcore.io.Libcore");
            Object os = libcore.getField("os").get(null);
            java.lang.reflect.Method m = os.getClass()
                    .getMethod("ioctlInt", java.io.FileDescriptor.class,
                            int.class, int.class);
            Object r = m.invoke(os, fis.getFD(), EVIOCGRAB, grab ? 1 : 0);
            if (r instanceof Integer && ((Integer) r) < 0) {
                return "ioctl(EVIOCGRAB) 失败: " + r;
            }
        } catch (Throwable t) {
            return "EVIOCGRAB 不可用: " + t;
        }
        grabbed = grab;
        return null;
    }

    /** 从 FileDescriptor 取裸 fd（隐藏字段，走反射） */
    private static int fdOf(FileInputStream in) {
        try {
            java.io.FileDescriptor fd = in.getFD();
            java.lang.reflect.Field f = java.io.FileDescriptor.class
                    .getDeclaredField("descriptor");
            f.setAccessible(true);
            Object v = f.get(fd);
            if (v instanceof Integer) {
                return (Integer) v;
            }
            java.lang.reflect.Method g = java.io.FileDescriptor.class
                    .getDeclaredMethod("getInt$");
            g.setAccessible(true);
            Object v2 = g.invoke(fd);
            return v2 instanceof Integer ? (Integer) v2 : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 启动监听（幂等：已运行直接成功）。
     * @return null=成功；非 null=错误描述
     */
    public synchronized String start(Listener listener) {
        if (running) {
            return null;
        }
        String path = findDevicePath();
        if (path == null) {
            return "未找到设备「" + DEVICE_NAME + "」（/proc/bus/input/devices）";
        }
        try {
            fis = new FileInputStream(path);
        } catch (Exception e) {
            return "打开 " + path + " 失败: " + e + "（需要 root/输入组权限）";
        }
        running = true;
        final FileInputStream stream = fis;
        thread = new Thread(() -> {
            byte[] buf = new byte[EVENT_SIZE];
            try {
                while (running) {
                    int n = stream.read(buf, 0, EVENT_SIZE);
                    if (n < 0) {
                        break; // 设备被关闭/消失
                    }
                    if (n < EVENT_SIZE) {
                        continue; // 理论上不会出现（read 按块返回），防御半包
                    }
                    int type = u16(buf, 16);
                    int code = u16(buf, 18);
                    int value = s32(buf, 20);
                    if (type == EV_KEY && value == 1) {
                        try {
                            listener.onKeyDown(code);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (IOException e) {
                // 设备消失 / stop() 关闭流解除阻塞：正常退出
            } finally {
                try {
                    stream.close();
                } catch (IOException ignored) {
                }
                running = false;
            }
        }, "evdev-key");
        thread.setDaemon(true);
        thread.start();
        return null;
    }

    /** 停止监听（关闭流以解除阻塞 read） */
    public synchronized void stop() {
        running = false;
        grabbed = false; // 关流即释放独占（fd 关闭时内核自动解除 EVIOCGRAB）
        if (fis != null) {
            try {
                fis.close();
            } catch (IOException ignored) {
            }
            fis = null;
        }
        thread = null;
    }

    /**
     * 扫描 /proc/bus/input/devices：按设备名定位事件节点（Handlers= 里的 eventX）。
     * Java 无法 ioctl(EVIOCGNAME)，用该文本文件是标准做法（root 可读）。
     */
    static String findDevicePath() {
        try {
            String text = new String(readAll(new File("/proc/bus/input/devices")),
                    StandardCharsets.UTF_8);
            String curName = null;
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.startsWith("N: Name=\"") && line.endsWith("\"")) {
                    curName = line.substring(9, line.length() - 1);
                } else if (line.startsWith("H: Handlers=") && DEVICE_NAME.equals(curName)) {
                    for (String tok : line.substring(12).split("\\s+")) {
                        if (tok.startsWith("event")) {
                            return "/dev/input/" + tok;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] tmp = new byte[8192];
            int n;
            while ((n = in.read(tmp)) > 0) {
                out.write(tmp, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int s32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }
}
