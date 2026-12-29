package com.example.vehiclespeed;

/**
 * PAVAS 外放音源真值解析（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 语义：0=关 1=媒体外放 2=提示音外放 3=麦克风外放；无法确认返回 -1。
 * v3.141 修复：原 PavasCtl.parse 用 clamp() 把 4/99/-1 等越界读数静默夹成 3 或 0，
 * 会把无效 mixer 读数误判为「麦克风外放」或「关」。这里严格拒绝越界枚举值。
 */
public final class PavasValue {

    public static final int OFF = 0;
    public static final int MEDIA = 1;
    public static final int PROMPT = 2;
    public static final int MIC = 3;

    private PavasValue() {
    }

    /** 解析 tinymix 输出：取最后一个非空行的最后一个 token，兼容数字与中英文枚举名 */
    public static int parse(String out) {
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
            int v = Integer.parseInt(tail);
            return (v >= OFF && v <= MIC) ? v : -1;
        } catch (NumberFormatException ignored) {
        }
        String low = tail.toLowerCase(java.util.Locale.US);
        if (low.contains("off") || low.contains("none") || low.contains("关")) {
            return OFF;
        }
        if (low.contains("media") || low.contains("媒体")) {
            return MEDIA;
        }
        if (low.contains("prompt") || low.contains("notify") || low.contains("tip")
                || low.contains("提示")) {
            return PROMPT;
        }
        if (low.contains("mic") || low.contains("麦克")) {
            return MIC;
        }
        return -1;
    }

    /** 写入值夹到 0~3（仅用于写入防越界，不用于读取真值判定） */
    public static int clampForWrite(int v) {
        return v < OFF ? OFF : Math.min(v, MIC);
    }
}
