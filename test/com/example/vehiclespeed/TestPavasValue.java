package com.example.vehiclespeed;

/** host JVM 回归单测：PAVAS 真值解析越界拒绝（v3.141 BUG-2） */
public final class TestPavasValue {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, int got, int want) {
        if (got == want) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=" + got + " want=" + want);
        }
    }

    public static void main(String[] args) {
        eq("数字 0", PavasValue.parse("Avas_Speaker_Source:\t0"), 0);
        eq("数字 1", PavasValue.parse("1"), 1);
        eq("数字 2", PavasValue.parse("  2  "), 2);
        eq("数字 3", PavasValue.parse("3"), 3);
        eq("越界 4 拒绝", PavasValue.parse("4"), -1);
        eq("越界 99 拒绝(原误夹为3)", PavasValue.parse("99"), -1);
        eq("负数 -1 拒绝(原误夹为0)", PavasValue.parse("-1"), -1);
        eq("多行取末行", PavasValue.parse("head\nAvas_Speaker_Source: 2\n"), 2);
        eq("空输出", PavasValue.parse(""), -1);
        eq("null", PavasValue.parse(null), -1);
        eq("英文 Off", PavasValue.parse("Avas_Speaker_Source: Off"), 0);
        eq("英文 Media", PavasValue.parse("Avas_Speaker_Source: Media"), 1);
        eq("英文 Prompt", PavasValue.parse("Avas_Speaker_Source: Prompt"), 2);
        eq("英文 Mic", PavasValue.parse("Avas_Speaker_Source: Mic"), 3);
        eq("中文 关", PavasValue.parse("关"), 0);
        eq("中文 媒体外放", PavasValue.parse("媒体外放"), 1);
        eq("中文 提示音外放", PavasValue.parse("提示音外放"), 2);
        eq("中文 麦克风外放", PavasValue.parse("麦克风外放"), 3);
        eq("未知文本", PavasValue.parse("unknown_token"), -1);
        eq("写入夹值下限", PavasValue.clampForWrite(-5), 0);
        eq("写入夹值上限", PavasValue.clampForWrite(9), 3);
        eq("写入合法值", PavasValue.clampForWrite(2), 2);
        System.out.println("TestPavasValue pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
