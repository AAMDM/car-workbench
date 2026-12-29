package com.example.vehiclespeed;

/** host JVM 单测：C6 属性序列录制核心限频与白名单 */
public final class TestPropRecorderCore {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, Object got, Object want) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=[" + got + "] want=[" + want + "]");
        }
    }

    public static void main(String[] args) {
        eq("白名单大小", PropRecorderCore.WHITELIST.length, 8);
        eq("白名单上限", PropRecorderCore.WHITELIST.length <= PropRecorderCore.MAX_PROPS, true);
        eq("允许 0x2140066C", PropRecorderCore.allowed(557844076L), true);
        eq("拒绝车速(已验证属性无需标定)", PropRecorderCore.allowed(559941197L), false);
        eq("拒绝 0", PropRecorderCore.allowed(0L), false);

        eq("首次允许", PropRecorderCore.shouldSample(1000, null, 1000), true);
        eq("1s 内拒绝", PropRecorderCore.shouldSample(1500, 1000L, 1000), false);
        eq("满 1s 允许", PropRecorderCore.shouldSample(2000, 1000L, 1000), true);
        eq("低于下限仍按 1s", PropRecorderCore.shouldSample(1500, 1000L, 10), false);
        eq("高于下限按设定", PropRecorderCore.shouldSample(5000, 1000L, 4000), true);
        eq("时间倒退拒绝", PropRecorderCore.shouldSample(900, 1000L, 1000), false);

        eq("行数上限内", PropRecorderCore.withinLimit(10, 100), true);
        eq("行数超限", PropRecorderCore.withinLimit(PropRecorderCore.MAX_LINES, 100), false);
        eq("字节超限", PropRecorderCore.withinLimit(10, PropRecorderCore.MAX_BYTES), false);

        String row = PropRecorderCore.line(1700000000000L, 557844076L, "[3]", "");
        eq("CSV 行内容", row, "1700000000000,557844076,[3],\r\n");
        String escaped = PropRecorderCore.line(1L, 2L, "[1,2]", "[3.5]");
        eq("逗号转义", escaped, "1,2,\"[1,2]\",[3.5]\r\n");
        eq("表头含 BOM", PropRecorderCore.header().startsWith(LedgerExporter.BOM), true);
        eq("白名单摘要非空", PropRecorderCore.whitelistText().contains("0x2140066C"), true);

        System.out.println("TestPropRecorderCore pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
