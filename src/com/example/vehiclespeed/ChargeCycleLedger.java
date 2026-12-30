package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * C2：充电循环与衰减趋势账本（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 数据来自 TripStore 行程起止 SOC 与 EnergyStore 事件的 socFrom/socTo，
 * 不新增采样、不采信无依据的 HZ_CHARGE_STATE 枚举。以 SOC 上升段推导
 * 「等效满充次数（ΣΔSOC/100）」，仅作长期趋势参考，不宣称电池健康度百分比。
 */
public final class ChargeCycleLedger {

    public static final double MIN_RISE_PCT = 5.0;
    public static final double STEP_NOISE_PCT = 1.0;
    public static final long MIN_RISE_MS = 5 * 60_000L;
    public static final long MAX_RISE_MS = 24 * 60 * 60_000L;
    public static final long MAX_GAP_MS = 30 * 60_000L;

    public static final class Point {
        public final long wall;
        public final double soc;
        public final String source;

        public Point(long wall, double soc, String source) {
            this.wall = wall;
            this.soc = soc;
            this.source = source == null ? "" : source;
        }
    }

    public static final class ChargeEvent {
        public long startWall;
        public long endWall;
        public double socFrom;
        public double socTo;
        public double deltaPct;
        public double equivalentCycles;

        public String brief() {
            return span(startWall) + "→" + span(endWall)
                    + " " + String.format(Locale.US, "%.1f", socFrom)
                    + "%→" + String.format(Locale.US, "%.1f", socTo)
                    + "%（+" + String.format(Locale.US, "%.1f", deltaPct)
                    + "%，≈" + String.format(Locale.US, "%.3f", equivalentCycles) + " 次满充）";
        }
    }

    public static final class Summary {
        public int events;
        public double equivalentCycles;
        public double avgDeltaPct = Double.NaN;
        public final Map<String, Double> cyclesByMonth = new LinkedHashMap<>();

        public String brief() {
            StringBuilder sb = new StringBuilder();
            sb.append("识别 ").append(events).append(" 段 SOC 上升，累计 ≈")
                    .append(String.format(Locale.US, "%.2f", equivalentCycles)).append(" 次等效满充");
            if (!Double.isNaN(avgDeltaPct)) {
                sb.append("，平均单次 +")
                        .append(String.format(Locale.US, "%.1f", avgDeltaPct)).append("%");
            }
            return sb.toString();
        }
    }

    private ChargeCycleLedger() {
    }

    private static String span(long wall) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(wall);
        return String.format(Locale.US, "%02d-%02d %02d:%02d",
                c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    /** 从无序 SOC 点中识别连续上升段 */
    public static List<ChargeEvent> detect(List<Point> raw) {
        List<Point> pts = new ArrayList<>();
        if (raw != null) {
            for (Point p : raw) {
                if (p != null && !Double.isNaN(p.soc) && !Double.isInfinite(p.soc)
                        && p.soc >= 0 && p.soc <= 100 && p.wall > 0) {
                    pts.add(p);
                }
            }
        }
        Collections.sort(pts, Comparator.comparingLong(p -> p.wall));
        List<ChargeEvent> out = new ArrayList<>();
        int i = 0;
        while (i + 1 < pts.size()) {
            Point a = pts.get(i);
            Point b = pts.get(i + 1);
            double step = b.soc - a.soc;
            long gap = b.wall - a.wall;
            if (step < STEP_NOISE_PCT || gap <= 0 || gap > MAX_GAP_MS) {
                i++;
                continue;
            }
            // 上升段开始：收集后续仍在上坡的点
            double peak = b.soc;
            long end = b.wall;
            int j = i + 2;
            boolean closed = false;
            while (j < pts.size()) {
                Point cur = pts.get(j);
                long g = cur.wall - end;
                if (g <= 0 || g > MAX_GAP_MS) {
                    closed = true;
                    break;
                }
                if (cur.soc < peak - STEP_NOISE_PCT) {
                    closed = true;
                    break; // 显著下降 → 段结束，下一轮从下降沿重新扫描
                }
                if (cur.soc > peak) {
                    peak = cur.soc;
                }
                end = cur.wall;
                j++;
            }
            long dur = end - a.wall;
            double delta = peak - a.soc;
            if (delta >= MIN_RISE_PCT && dur >= MIN_RISE_MS && dur <= MAX_RISE_MS) {
                ChargeEvent ev = new ChargeEvent();
                ev.startWall = a.wall;
                ev.endWall = end;
                ev.socFrom = a.soc;
                ev.socTo = peak;
                ev.deltaPct = delta;
                ev.equivalentCycles = delta / 100.0;
                out.add(ev);
            }
            i = closed ? Math.max(i + 1, j - 1) : j;
        }
        return out;
    }

    /** 汇总等效满充次数与月度分布 */
    public static Summary summarize(List<ChargeEvent> events) {
        Summary s = new Summary();
        if (events == null || events.isEmpty()) {
            return s;
        }
        double totalDelta = 0;
        for (ChargeEvent e : events) {
            if (e == null) {
                continue;
            }
            s.events++;
            s.equivalentCycles += e.equivalentCycles;
            totalDelta += e.deltaPct;
            String month = monthOf(e.startWall);
            Double prev = s.cyclesByMonth.get(month);
            s.cyclesByMonth.put(month, (prev == null ? 0 : prev) + e.equivalentCycles);
        }
        if (s.events > 0) {
            s.avgDeltaPct = totalDelta / s.events;
        }
        return s;
    }

    private static String monthOf(long wall) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(wall);
        return String.format(Locale.US, "%04d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1);
    }

    public static String disclaimer() {
        return "等效满充次数由已有 SOC 上升段推导，未采信未标定的车机充电状态枚举；"
                + "不能等同电池健康度百分比，容量衰减需结合长期实车容量读数核对。";
    }
}
