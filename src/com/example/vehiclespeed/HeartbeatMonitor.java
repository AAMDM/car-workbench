package com.example.vehiclespeed;

import java.io.File;

/**
 * P7a：录像文件心跳——防「静默断流」（引擎活着但文件不再写入）。
 * 每 5s 采样当前段文件大小：连续 2 次无增长 → 告警（回调），由调用方决定自愈动作。
 * 独立低优线程，文件 IO 仅 length()，开销可忽略。
 */
public final class HeartbeatMonitor {

    public interface Source {
        /** 当前正在写的段文件（无/未在录返回 null） */
        File file();

        /** 引擎是否处于录制态 */
        boolean active();
    }

    private final Source src;
    private final java.util.function.Consumer<String> onStall;
    private final long intervalMs;
    private volatile boolean running;
    private Thread t;

    public HeartbeatMonitor(Source src, java.util.function.Consumer<String> onStall,
                            long intervalMs) {
        this.src = src;
        this.onStall = onStall;
        this.intervalMs = intervalMs;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        t = new Thread(() -> {
            long last = -1;
            int miss = 0;
            while (running) {
                try {
                    Thread.sleep(intervalMs);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    if (!src.active()) {
                        last = -1;
                        miss = 0;
                        continue;
                    }
                    File f = src.file();
                    if (f == null) {
                        continue;
                    }
                    long sz = f.length();
                    if (last >= 0 && sz == last) {
                        miss++;
                        if (miss >= 2) {
                            miss = 0;
                            if (onStall != null) {
                                onStall.accept("录像文件 10s 无增长: " + f.getName());
                            }
                        }
                    } else {
                        miss = 0;
                    }
                    last = sz;
                } catch (Throwable ignore) {
                }
            }
        }, "quad-heartbeat");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    public void stop() {
        running = false;
        Thread tt = t;
        if (tt != null) {
            tt.interrupt();
        }
        t = null;
    }
}
