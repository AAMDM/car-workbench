package com.example.vehiclespeed;

import java.util.Locale;

/**
 * C6：属性序列录制/标定采集核心（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 专门解决文档中大批「待实车标定」属性缺少真机时间序列的问题。
 * 硬约束：默认关闭、属性白名单、≥1s 限频、单文件行数与字节上限、只读不写车机。
 */
public final class PropRecorderCore {

    public static final long MIN_INTERVAL_MS = 1000L;
    public static final int MAX_LINES = 5000;
    public static final long MAX_BYTES = 512 * 1024L;
    public static final int MAX_PROPS = 8;

    /** 白名单：均为 docs/vhal-property-evidence.md §9.4 记录的真实存在但单位/枚举待标定属性 */
    public static final long[] WHITELIST = {
            557844076L, // HZ_ENERGY_FLOW_STATUS (int32, 枚举未知)
            559941244L, // HZ_ENERGY_CONSUMP (float, 单位未知)
            557843992L, // HZ_CHARGE_STATE (int32, 枚举未知)
            559941122L, // HZ_FUEL_LEVEL (float, 单位未知)
            559941221L, // HZ_FUEL_CONSUMPTION_THIS (float, 单位未知)
            559941213L, // HZ_BMS8_STATEOFENERGY (float, 待交叉标定)
            557844112L, // HZ_AVERAGE_POWER (待标定)
            559941219L  // HZ_BATTERY_VOLTAGE (待标定)
    };

    private PropRecorderCore() {
    }

    public static boolean allowed(long propId) {
        for (long p : WHITELIST) {
            if (p == propId) {
                return true;
            }
        }
        return false;
    }

    /** 限频判定：首次直接允许；间隔小于 minIntervalMs（下限 1s）拒绝 */
    public static boolean shouldSample(long nowMono, Long lastMono, long minIntervalMs) {
        long gate = Math.max(MIN_INTERVAL_MS, minIntervalMs);
        return lastMono == null || nowMono - lastMono >= gate;
    }

    /** 单文件上限判定（含表头） */
    public static boolean withinLimit(int lines, long bytes) {
        return lines < MAX_LINES && bytes < MAX_BYTES;
    }

    /** 生成一行 CSV：wall,prop,int32Values,floatValues（原始 JSON 内的数值数组，逗号转义） */
    public static String line(long wall, long propId, String intValues, String floatValues) {
        return wall + "," + propId + ","
                + LedgerExporter.escape(nullToEmpty(intValues)) + ","
                + LedgerExporter.escape(nullToEmpty(floatValues)) + LedgerExporter.EOL;
    }

    public static String header() {
        return LedgerExporter.BOM + "wall_ms,prop_id,int32Values,floatValues" + LedgerExporter.EOL;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 页面展示用白名单摘要 */
    public static String whitelistText() {
        StringBuilder sb = new StringBuilder();
        for (long p : WHITELIST) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(String.format(Locale.US, "0x%X", p));
        }
        return sb.toString();
    }
}
