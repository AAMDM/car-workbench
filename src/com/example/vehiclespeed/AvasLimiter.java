package com.example.vehiclespeed;

import org.json.JSONObject;

/** v3.59 AVAS 限速解除（引擎侧测试功能，纯手动、不持久化）。
 *
 * 行为：
 * - 解除 start(intervalMs)：读一次 Avas_Speed / Avas_Gear 原始输出（原样带回 App 打日志，
 *   纯记录不解析）→ 一次性写 tinymix Avas_Mode 0 → 起循环每 intervalMs 重写
 *   Avas_Speed 0 + Avas_Gear 1000（间隔由 App 传参，引擎存局部变量，循环零读取开销）
 * - 恢复 stop()：只停循环，不写回任何值（音控自行回写复位）
 * - 生命周期：引擎进程死亡循环自动停（fail-safe 回安全侧）；车机/引擎重启后回到
 *   未解除态，需手动再解除。间隔在解除中修改不生效（参数只在解除时传入一次）。
 */
public final class AvasLimiter {

    private static final long MIN_INTERVAL_MS = 200L;
    private static final long MAX_INTERVAL_MS = 60_000L;

    private static volatile Thread loop;
    private static volatile long startTs;
    private static volatile long intervalMs = 1000L;
    /** 解除瞬间捕获的原始输出（原样带回，纯记录） */
    private static volatile String origSpeedRaw = "";
    private static volatile String origGearRaw = "";

    private AvasLimiter() {
    }

    /** 解除：记录原值 → 写 Avas_Mode 0 → 起循环。幂等（already 时维持原间隔） */
    static synchronized String start(long itvMs) {
        try {
            JSONObject o = new JSONObject();
            if (loop != null) {
                o.put("ok", true).put("already", true)
                        .put("intervalMs", intervalMs)
                        .put("minutes", runningMinutes());
                return o.toString();
            }
            intervalMs = Math.max(MIN_INTERVAL_MS, Math.min(MAX_INTERVAL_MS, itvMs));
            origSpeedRaw = exec("tinymix Avas_Speed 2>/dev/null"); // 原值原样记录
            origGearRaw = exec("tinymix Avas_Gear 2>/dev/null");
            String modeOut = exec("tinymix Avas_Mode 0 2>/dev/null"); // 起循环前一次性写
            Trace.write("AVAS限速解除：间隔 " + intervalMs + "ms，Avas_Mode 0 "
                    + (modeOut.isEmpty() ? "已写" : "(输出:" + modeOut + ")")
                    + "，原值 Speed[" + origSpeedRaw + "] Gear[" + origGearRaw + "]");
            Thread t = new Thread(AvasLimiter::runLoop, "avas-limiter");
            t.setDaemon(true);
            startTs = android.os.SystemClock.elapsedRealtime();
            loop = t;
            t.start();
            o.put("ok", true)
                    .put("intervalMs", intervalMs)
                    .put("origSpeedRaw", origSpeedRaw)
                    .put("origGearRaw", origGearRaw);
            return o.toString();
        } catch (Throwable e) {
            return err(e);
        }
    }

    private static void runLoop() {
        Thread self = Thread.currentThread();
        final long itv = intervalMs; // 循环内零读取（局部变量快照）
        while (loop != null && self == loop) {
            try {
                exec("tinymix Avas_Speed 0; tinymix Avas_Gear 1000");
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(itv);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    /** 恢复：只停循环，不写回任何值。幂等 */
    static synchronized String stop() {
        try {
            JSONObject o = new JSONObject();
            Thread t = loop;
            if (t == null) {
                o.put("ok", true).put("idle", true);
                return o.toString();
            }
            loop = null; // runLoop 自检退出
            t.interrupt();
            t.join(2000);
            Trace.write("AVAS限速恢复：循环已停止（不写回，音控自行复位）");
            o.put("ok", true);
            return o.toString();
        } catch (Throwable e) {
            return err(e);
        }
    }

    /** 状态查询 */
    static String status() {
        try {
            JSONObject o = new JSONObject();
            o.put("running", loop != null);
            if (loop != null) {
                o.put("minutes", runningMinutes());
                o.put("intervalMs", intervalMs);
            }
            return o.toString();
        } catch (Throwable e) {
            return err(e);
        }
    }

    private static long runningMinutes() {
        return (android.os.SystemClock.elapsedRealtime() - startTs) / 60000L;
    }

    private static String exec(String cmd) throws Exception {
        Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        java.io.InputStream in = p.getInputStream();
        // 输出另线程读，防管道满阻塞 + 主等待可超时
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = in.read(buf)) > 0 && bos.size() < 16384) {
                    bos.write(buf, 0, n);
                }
            } catch (Throwable ignored) {
            }
        }, "avas-exec");
        reader.setDaemon(true);
        reader.start();
        boolean done = p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS);
        if (!done) {
            p.destroy();
            throw new Exception("tinymix 超时: " + cmd);
        }
        reader.join(1000);
        return bos.toString("UTF-8").trim();
    }

    private static String err(Throwable e) {
        try {
            return new JSONObject().put("error", String.valueOf(e.getMessage())).toString();
        } catch (Throwable t2) {
            return "{\"error\":\"AVAS 内部错误\"}";
        }
    }
}
