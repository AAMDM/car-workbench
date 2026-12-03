package com.example.vehiclespeed;

import org.json.JSONObject;

/** v3.57 AVAS 限速解除（引擎侧测试功能，纯手动、不持久化）。
 *
 * 背景：车机音控侧会周期性回写 AVAS mixer（Avas_Speed/Avas_Gear 挂限速逻辑），
 * 单次 tinymix 写入会被复位 → 引擎常驻线程每 1s 重写一次
 * （tinymix Avas_Speed 0; tinymix Avas_Gear 1000）。
 *
 * 生命周期（按用户要求，刻意不持久）：
 * - 解除 = 先 tinymix 读原始值（仅内存留存），再起 daemon 循环每 1s 重写
 * - 恢复 = 停循环 + 写回原始值（原值没读到则只停循环）
 * - 引擎进程死亡循环自动停（fail-safe 回安全侧）；车机/引擎重启后回到未解除态，
 *   需在工具页手动再解除
 */
public final class AvasLimiter {

    private static final long INTERVAL_MS = 1000L;
    private static final String RELEASE_CMD = "tinymix Avas_Speed 0; tinymix Avas_Gear 1000";

    private static volatile Thread loop;
    private static volatile long startTs;
    private static volatile String origSpeed;  // null = 未读到原值
    private static volatile String origGear;

    private AvasLimiter() {
    }

    /** 解除：捕获原值 → 起循环。幂等（重复调用返回 already） */
    static synchronized String start() {
        try {
            JSONObject o = new JSONObject();
            if (loop != null) {
                o.put("ok", true).put("already", true)
                        .put("minutes", runningMinutes());
                return o.toString();
            }
            origSpeed = readMix("Avas_Speed");
            origGear = readMix("Avas_Gear");
            Thread t = new Thread(AvasLimiter::runLoop, "avas-limiter");
            t.setDaemon(true);
            startTs = android.os.SystemClock.elapsedRealtime();
            loop = t;
            t.start();
            Trace.write("AVAS限速解除：循环启动（原值 Speed=" + origSpeed
                    + " Gear=" + origGear + "）");
            o.put("ok", true)
                    .put("origSpeed", origSpeed == null ? "" : origSpeed)
                    .put("origGear", origGear == null ? "" : origGear);
            return o.toString();
        } catch (Throwable e) {
            return err(e);
        }
    }

    private static void runLoop() {
        Thread self = Thread.currentThread();
        while (loop != null && self == loop) {
            try {
                exec(RELEASE_CMD);
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(INTERVAL_MS);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    /** 恢复：停循环 + 写回原值。幂等 */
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
            StringBuilder sb = new StringBuilder();
            if (origSpeed != null) {
                sb.append(exec("tinymix Avas_Speed " + origSpeed));
            }
            if (origGear != null) {
                sb.append(exec("tinymix Avas_Gear " + origGear));
            }
            Trace.write("AVAS限速恢复：循环停止"
                    + (sb.length() > 0 ? "，已写回原值" : "（无原值记录）"));
            o.put("ok", true).put("restored", sb.length() > 0);
            return o.toString();
        } catch (Throwable e) {
            return err(e);
        }
    }

    /** 状态查询（工具页状态行刷新用） */
    static String status() {
        try {
            JSONObject o = new JSONObject();
            o.put("running", loop != null);
            if (loop != null) {
                o.put("minutes", runningMinutes());
            }
            o.put("origSpeed", origSpeed == null ? "" : origSpeed)
                    .put("origGear", origGear == null ? "" : origGear);
            return o.toString();
        } catch (Throwable e) {
            return err(e);
        }
    }

    private static long runningMinutes() {
        return (android.os.SystemClock.elapsedRealtime() - startTs) / 60000L;
    }

    /** 读 mixer 当前值。
     *  v3.58 实测修正：该车 tinymix 为旧版语法（tinymix 名 → "名: 值 (dsrange ..)"）。
     *  旧版对 "tinymix get 名" 会把 get 当控件名、exit 0 且无输出——
     *  此前 "get || 旧版" 的回退永不触发（|| 只看退出码）→ 原值恒读空；
     *  且旧解析取行尾数字，会被 dsrange 上限 268435455 干扰。两处均已修。 */
    private static String readMix(String name) {
        try {
            String r = exec("tinymix " + name + " 2>/dev/null"); // 旧版语法（实测可用）
            if (r.isEmpty()) {
                r = exec("tinymix get " + name + " 2>/dev/null"); // 兼容新版 tinymix
            }
            if (r.isEmpty()) {
                return null;
            }
            // 形态 "Avas_Speed: 20 (dsrange 0->268435455)"——优先取冒号后的值，
            // 杜绝把 dsrange 上限当原值写回
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile(":\\s*(\\d+)").matcher(r);
            if (m.find()) {
                return m.group(1);
            }
            m = java.util.regex.Pattern.compile("(\\d+)\\s*\\)").matcher(r); // "20 (dsrange..)" 形态
            if (m.find()) {
                return m.group(1);
            }
            m = java.util.regex.Pattern.compile("(\\d+)\\s*$").matcher(r); // 裸数字形态
            return m.find() ? m.group(1) : null;
        } catch (Throwable t) {
            return null;
        }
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
