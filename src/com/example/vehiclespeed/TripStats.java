package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * C1：行程周/月能耗聚合报表（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 只消费 TripStore 已落盘字段，零新采样。百公里电耗用「总电耗 ÷ 总里程」加权，
 * 不对单次比率取平均；电耗保留符号（净回充为负）；高耗离群仅作相对提示，
 * 不宣称故障或计费依据（与 TripEngine 的口径标注一致）。
 */
public final class TripStats {

    public static final double SHORT_TRIP_KM = 5.0;
    public static final double LONG_TRIP_KM = 50.0;
    public static final double OUTLIER_RATIO = 1.5;
    public static final double OUTLIER_ABS_KWH100 = 2.0;
    public static final int OUTLIER_MIN_SAMPLES = 3;

    public static final class Item {
        public long startWall;
        public double distanceKm = Double.NaN;
        public double durationMs = Double.NaN;
        public double energyKwh = Double.NaN;
        public double kwhPer100km = Double.NaN;
        public double maxSpeedKmh = Double.NaN;

        public Item(long startWall, double distanceKm, double durationMs,
                    double energyKwh, double kwhPer100km, double maxSpeedKmh) {
            this.startWall = startWall;
            this.distanceKm = distanceKm;
            this.durationMs = durationMs;
            this.energyKwh = energyKwh;
            this.kwhPer100km = kwhPer100km;
            this.maxSpeedKmh = maxSpeedKmh;
        }
    }

    public static final class Group {
        public String key;
        public int trips;
        public double distanceKm;
        public double energyKwh;
        public boolean hasEnergy;
        public double kwhPer100km = Double.NaN;
        public double avgDistanceKm;
        public int shortTrips;
        public int longTrips;
        public int outliers;

        public String brief() {
            StringBuilder sb = new StringBuilder();
            sb.append(key).append("：").append(trips).append(" 次 / ")
                    .append(String.format(Locale.US, "%.1f", distanceKm)).append(" km");
            if (hasEnergy) {
                sb.append(" / 电耗 ").append(String.format(Locale.US, "%.2f", energyKwh))
                        .append(" kWh / 百公里 ")
                        .append(String.format(Locale.US, "%.1f", kwhPer100km));
            }
            if (shortTrips > 0 || longTrips > 0 || outliers > 0) {
                sb.append("（短途 ").append(shortTrips)
                        .append("，长途 ").append(longTrips)
                        .append("，高耗离群 ").append(outliers).append("）");
            }
            return sb.toString();
        }
    }

    private TripStats() {
    }

    /** 按自然周（周一为首日）聚合；返回 key 升序 */
    public static List<Group> byWeek(List<Item> items) {
        return aggregate(items, true);
    }

    /** 按自然月聚合；返回 key 升序 */
    public static List<Group> byMonth(List<Item> items) {
        return aggregate(items, false);
    }

    private static List<Group> aggregate(List<Item> items, boolean week) {
        Map<String, List<Item>> buckets = new LinkedHashMap<>();
        if (items != null) {
            for (Item it : items) {
                if (it == null || it.startWall <= 0) {
                    continue;
                }
                String key = keyOf(it.startWall, week);
                List<Item> list = buckets.get(key);
                if (list == null) {
                    list = new ArrayList<>();
                    buckets.put(key, list);
                }
                list.add(it);
            }
        }
        List<String> keys = new ArrayList<>(buckets.keySet());
        Collections.sort(keys);
        List<Group> out = new ArrayList<>();
        for (String key : keys) {
            out.add(build(key, buckets.get(key)));
        }
        return out;
    }

    private static String keyOf(long wall, boolean week) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(wall);
        int y = cal.get(Calendar.YEAR);
        if (!week) {
            return String.format(Locale.US, "%04d-%02d", y, cal.get(Calendar.MONTH) + 1);
        }
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        cal.setMinimalDaysInFirstWeek(4);
        int w = cal.get(Calendar.WEEK_OF_YEAR);
        // 跨年周归属：若该周主要落在下一年，年份以星期四所在年为准（ISO 8601 口径）
        int thuYear = cal.get(Calendar.YEAR);
        int dow = cal.get(Calendar.DAY_OF_WEEK);
        int delta = Calendar.THURSDAY - dow;
        if (delta > 0 && cal.get(Calendar.MONTH) == Calendar.DECEMBER && cal.get(Calendar.DAY_OF_MONTH) + delta > 31) {
            thuYear++;
        } else if (delta < 0 && cal.get(Calendar.MONTH) == Calendar.JANUARY && cal.get(Calendar.DAY_OF_MONTH) + delta < 1) {
            thuYear--;
        }
        return String.format(Locale.US, "%04d-W%02d", thuYear, w);
    }

    private static Group build(String key, List<Item> list) {
        Group g = new Group();
        g.key = key;
        g.trips = list.size();
        double totalEnergy = 0;
        int energySamples = 0;
        List<Double> rates = new ArrayList<>();
        for (Item it : list) {
            if (finitePositive(it.distanceKm)) {
                g.distanceKm += it.distanceKm;
                if (it.distanceKm < SHORT_TRIP_KM) {
                    g.shortTrips++;
                }
                if (it.distanceKm >= LONG_TRIP_KM) {
                    g.longTrips++;
                }
            }
            if (finite(it.energyKwh)) {
                totalEnergy += it.energyKwh;
                energySamples++;
                g.hasEnergy = true;
            }
            if (finitePositive(it.kwhPer100km)) {
                rates.add(it.kwhPer100km);
            }
        }
        g.avgDistanceKm = g.trips > 0 ? g.distanceKm / g.trips : 0;
        if (energySamples > 0) {
            g.energyKwh = totalEnergy;
            if (finitePositive(g.distanceKm)) {
                g.kwhPer100km = totalEnergy / g.distanceKm * 100.0;
            }
        }
        if (rates.size() >= OUTLIER_MIN_SAMPLES) {
            double[] sorted = new double[rates.size()];
            for (int i = 0; i < rates.size(); i++) {
                sorted[i] = rates.get(i);
            }
            Arrays.sort(sorted);
            double med = sorted[sorted.length / 2];
            for (double r : rates) {
                if (r > med * OUTLIER_RATIO && r > med + OUTLIER_ABS_KWH100) {
                    g.outliers++;
                }
            }
        }
        return g;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    private static boolean finitePositive(double v) {
        return finite(v) && v > 0;
    }

    /** 口径说明（供页面展示，避免用户把估算当计费/诊断结论） */
    public static String disclaimer() {
        return "统计来自本地行程记录；里程含积分估算，电耗按车机剩余电量/SOC 折算，"
                + "未扣除空调与充放电损耗，仅供趋势参考，不作计费或故障依据。";
    }
}
