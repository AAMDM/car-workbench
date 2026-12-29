package com.example.vehiclespeed;

import java.util.List;
import java.util.Locale;

/**
 * C4：行程/能量账本 CSV 序列化（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 输出 UTF-8 BOM + CRLF，Excel 直接打开中文不乱码；
 * 所有字段统一走 CSV 转义（逗号、双引号、CR/LF）。数值 NaN/Infinity 输出空串，
 * 不伪造 0 或默认值——与项目「不猜测数据」纪律一致。
 */
public final class LedgerExporter {

    public static final String BOM = "\uFEFF";
    public static final String EOL = "\r\n";

    public static final String[] TRIP_HEADER = {
            "开始时间", "结束时间", "时长(分钟)", "里程(km)", "平均车速(km/h)",
            "最高车速(km/h)", "SOC起(%)", "SOC止(%)", "电耗(kWh)", "百公里电耗(kWh)",
            "电耗来源", "百公里油耗(L)", "油耗来源", "里程来源", "结束原因"
    };

    public static final String[] ENERGY_HEADER = {
            "事件时间", "类型", "标签", "场景", "SOC起(%)", "SOC止(%)",
            "变化(%)", "窗口(秒)", "速率(%/s)", "车机充电状态原值", "状态分歧", "摘要"
    };

    private LedgerExporter() {
    }

    /** CSV 字段转义：含逗号/引号/换行时双引号包裹，内部引号加倍 */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        boolean need = s.indexOf(',') >= 0 || s.indexOf('"') >= 0
                || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
        if (!need) {
            return s;
        }
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    /** 生成完整 CSV（含 BOM 与表头）；rows 可为 null/空 */
    public static String toCsv(String[] header, List<String[]> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(BOM);
        appendRow(sb, header);
        if (rows != null) {
            for (String[] r : rows) {
                if (r != null) {
                    appendRow(sb, r);
                }
            }
        }
        return sb.toString();
    }

    private static void appendRow(StringBuilder sb, String[] cols) {
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escape(cols[i]));
        }
        sb.append(EOL);
    }

    /** 数值格式化：NaN/Infinity → 空串；其余按指定小数位（Locale.US 保证小数点） */
    public static String fmt(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return "";
        }
        StringBuilder p = new StringBuilder("%.");
        p.append(Math.max(0, Math.min(6, digits))).append('f');
        return String.format(Locale.US, p.toString(), v);
    }

    public static String fmt(long v) {
        return Long.toString(v);
    }
}
