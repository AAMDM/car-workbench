package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** host JVM 单测：C4 账本 CSV 序列化 */
public final class TestLedgerExporter {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, Object got, Object want) {
        if (want == null ? got == null : want.equals(got)) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=[" + got + "] want=[" + want + "]");
        }
    }

    public static void main(String[] args) {
        eq("普通字段", LedgerExporter.escape("abc"), "abc");
        eq("逗号转义", LedgerExporter.escape("a,b"), "\"a,b\"");
        eq("引号转义", LedgerExporter.escape("a\"b"), "\"a\"\"b\"");
        eq("换行转义", LedgerExporter.escape("a\nb"), "\"a\nb\"");
        eq("null 空串", LedgerExporter.escape(null), "");
        eq("NaN 空串", LedgerExporter.fmt(Double.NaN, 2), "");
        eq("Infinity 空串", LedgerExporter.fmt(Double.POSITIVE_INFINITY, 2), "");
        eq("小数格式", LedgerExporter.fmt(12.345, 2), "12.35");
        eq("整数格式", LedgerExporter.fmt(40.0, 1), "40.0");

        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"2026-12-29 08:00", "行程,通勤", "", "12.3"});
        rows.add(null);
        rows.add(new String[]{"", "\"备注\"", "0", ""});
        String csv = LedgerExporter.toCsv(new String[]{"A", "B", "C", "D"}, rows);
        eq("BOM 前缀", csv.startsWith(LedgerExporter.BOM), true);
        String expected = LedgerExporter.BOM
                + "A,B,C,D\r\n"
                + "2026-12-29 08:00,\"行程,通勤\",,12.3\r\n"
                + ",\"\"\"备注\"\"\",0,\r\n";
        eq("完整 CSV", csv, expected);

        eq("空行表", LedgerExporter.toCsv(new String[]{"X"}, null),
                LedgerExporter.BOM + "X\r\n");
        eq("行程表头列数", LedgerExporter.TRIP_HEADER.length, 15);
        eq("能量表头列数", LedgerExporter.ENERGY_HEADER.length, 12);
        boolean headerHasComma = false;
        for (String h : LedgerExporter.TRIP_HEADER) {
            if (h.contains(",")) headerHasComma = true;
        }
        eq("表头各列无逗号", headerHasComma, false);

        System.out.println("TestLedgerExporter pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
