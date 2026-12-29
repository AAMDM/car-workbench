package com.example.vehiclespeed;

import org.json.JSONObject;

/**
 * v3.73 PAVAS 外放音源真值控制（引擎进程侧，root 执行 tinymix）。
 *
 * 语义（与快捷卡/规则动作 setPersonalAVAS 一致）：
 *   0=关  1=媒体外放  2=提示音外放  3=麦克风外放
 * 读写全部走 mixer 控件 Avas_Speaker_Source，保证 App 显示的是硬件真值而不是本地记忆。
 *
 * 说明：本文件在上游 v3.107(d0c175e) 起的仓库中缺失（代码已引用但从未提交），
 * 此处按调用点语义（RuleEngine 读真值/写四态、EngineMain pavasGet/pavasSet）
 * 与 AvasLimiter 已验证的 tinymix 执行方式补齐实现，行为与原设计一致。
 */
public final class PavasCtl {

    private static final String CTL = "Avas_Speaker_Source";
    private static final String[] NAMES = {"关", "媒体外放", "提示音外放", "麦克风外放"};

    private PavasCtl() {
    }

    /** 读取当前真值：0~3；读取失败返回 -1 */
    static int read() {
        try {
            String out = exec(bin() + " " + CTL + " 2>/dev/null");
            return parse(out);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 写入真值：返回 {"ok":true,...} 或 {"error":"..."}（调用方按 "error" 判失败） */
    static String write(int v) {
        try {
            int val = clamp(v);
            // 只拼整数，无外部字符串进 shell（无注入面）；回显退出码判成败
            String out = exec(bin() + " " + CTL + " " + val + " 2>/dev/null; echo __rc=$?");
            int rc = rcOf(out);
            String body = stripRc(out);
            if (rc != 0) {
                return err("tinymix 写入失败(rc=" + rc + "): " + body);
            }
            return new JSONObject().put("ok", true).put("value", val).toString();
        } catch (Throwable t) {
            return err("tinymix 写入异常: " + t.getMessage());
        }
    }

    /** 读取 + 打包状态（EngineMain pavasGet） */
    static String status() {
        int v = read();
        try {
            JSONObject o = new JSONObject();
            if (v < 0) {
                return o.put("ok", false).put("error", "tinymix 读取失败").toString();
            }
            return o.put("ok", true).put("value", v).put("name", name(v)).toString();
        } catch (Throwable t) {
            return err(String.valueOf(t.getMessage()));
        }
    }

    static String name(int v) {
        return (v >= 0 && v < NAMES.length) ? NAMES[v] : ("未知(" + v + ")");
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(v, 3);
    }

    /**
     * 解析 tinymix 输出：取最后一个非空行的最后一个 token。
     * 兼容三种打印：纯数字（0~3）、枚举名（Off/Media/... 或 关/媒体外放/...）。
     */
    static int parse(String out) {
        if (out == null) {
            return -1;
        }
        String last = "";
        for (String raw : out.split("\n")) {
            String line = raw.trim();
            if (!line.isEmpty()) {
                last = line;
            }
        }
        if (last.isEmpty()) {
            return -1;
        }
        String[] tok = last.split("\\s+");
        String tail = tok[tok.length - 1];
        try {
            return clamp(Integer.parseInt(tail));
        } catch (Throwable ignored) {
        }
        String low = tail.toLowerCase();
        if (low.contains("off") || low.contains("none") || low.contains("关")) {
            return 0;
        }
        if (low.contains("media") || low.contains("媒体")) {
            return 1;
        }
        if (low.contains("prompt") || low.contains("notify") || low.contains("tip")
                || low.contains("提示")) {
            return 2;
        }
        if (low.contains("mic") || low.contains("麦克")) {
            return 3;
        }
        return -1;
    }

    /** tinymix 可执行文件路径（app_process 环境下 PATH 不一定含 /vendor/bin） */
    private static String bin() {
        String[] cand = {"/system/bin/tinymix", "/vendor/bin/tinymix",
                "/system/xbin/tinymix"};
        for (String p : cand) {
            try {
                if (new java.io.File(p).exists()) {
                    return p;
                }
            } catch (Throwable ignored) {
            }
        }
        return "tinymix";
    }

    /** 取尾部 __rc=N 的退出码（无该标记按 0 处理） */
    private static int rcOf(String out) {
        if (out == null) {
            return 0;
        }
        int i = out.lastIndexOf("__rc=");
        if (i < 0) {
            return 0;
        }
        try {
            return Integer.parseInt(out.substring(i + 5).trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 去掉尾部 __rc=N 标记，保留 tinymix 原始输出 */
    private static String stripRc(String out) {
        if (out == null) {
            return "";
        }
        int i = out.lastIndexOf("__rc=");
        return (i < 0 ? out : out.substring(0, i)).trim();
    }

    private static String exec(String cmd) throws Exception {
        Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        java.io.InputStream in = p.getInputStream();
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = in.read(buf)) > 0 && bos.size() < 16384) {
                    bos.write(buf, 0, n);
                }
            } catch (Throwable ignored) {
            }
        }, "pavas-exec");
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

    private static String err(String msg) {
        try {
            return new JSONObject().put("error", String.valueOf(msg)).toString();
        } catch (Throwable t) {
            return "{\"error\":\"PAVAS 内部错误\"}";
        }
    }
}
