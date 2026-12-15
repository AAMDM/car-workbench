package com.example.vehiclespeed;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * v3.134 行车行程记录：持久化（本模块独立存储，不与其他模块共享/不依赖引擎文件）。
 *
 *  - 历史：filesDir/trips.json（JSON 数组，最新在前，最多 300 条，原子写）
 *  - 现场：filesDir/trip_active.json（进行中行程快照 + lastWall，供崩溃恢复）
 *  - 设置：SharedPreferences "trip"（auto 自动记录开关；cap_kwh 电池容量 kWh）
 *
 * 容错：读失败按空处理；逐条解析、坏条目跳过；写失败静默（不崩溃，内存态继续）。
 */
public final class TripStore {

    private static final String PREFS = "trip";
    private static final String KEY_AUTO = "auto";
    private static final String KEY_CAP = "cap_kwh";          // 仅用户手动覆盖时写入
    private static final String KEY_VEH_CAP = "vehicle_cap_kwh"; // 车机 INFO_EV_BATTERY_CAPACITY 读取值
    private static final String KEY_FUEL_TANK = "fuel_tank_l";   // 车机 INFO_FUEL_CAPACITY 读取值

    public static final double DEFAULT_CAP_KWH = 40.0; // 哪吒 L 增程版约 40.3kWh
    public static final double MIN_CAP_KWH = 10.0;
    public static final double MAX_CAP_KWH = 150.0;

    private static final String FILE_TRIPS = "trips.json";
    private static final String FILE_ACTIVE = "trip_active.json";
    public static final int MAX_TRIPS = 300;

    private static final Object LOCK = new Object();

    private TripStore() {
    }

    // ---------------- 设置（SharedPreferences "trip"） ----------------

    public static boolean autoEnabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO, true);
    }

    public static void setAutoEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO, on).apply();
    }

    /** 手动设置的容量（无手动设置时返回默认值；用于对话框回显）。 */
    public static double capacityKwh(Context c) {
        float f = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getFloat(KEY_CAP, (float) DEFAULT_CAP_KWH);
        return clampCap(f);
    }

    /** 用户手动覆盖容量（优先级最高）。 */
    public static void setCapacityKwh(Context c, double v) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putFloat(KEY_CAP, (float) clampCap(v)).apply();
    }

    public static boolean hasManualCap(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY_CAP);
    }

    public static void clearManualCap(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_CAP).apply();
    }

    /** 车机读到的电池容量（kWh，NaN=车机未提供）。 */
    public static double vehicleCapacityKwh(Context c) {
        float f = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_VEH_CAP, -1f);
        return f > 0 ? clampCap(f) : Double.NaN;
    }

    public static void setVehicleCapacityKwh(Context c, double v) {
        if (v > 0 && !Double.isNaN(v)) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putFloat(KEY_VEH_CAP, (float) clampCap(v)).apply();
        }
    }

    /** 容量来源：manual=手动覆盖 / vehicle=车机读取 / default=内置默认。 */
    public static String capacitySource(Context c) {
        if (hasManualCap(c)) {
            return "manual";
        }
        if (!Double.isNaN(vehicleCapacityKwh(c))) {
            return "vehicle";
        }
        return "default";
    }

    /** 实际用于电耗估算的容量：手动 > 车机读取 > 默认 40kWh。 */
    public static double effectiveCapacityKwh(Context c) {
        if (hasManualCap(c)) {
            return capacityKwh(c);
        }
        double v = vehicleCapacityKwh(c);
        return Double.isNaN(v) ? DEFAULT_CAP_KWH : v;
    }

    public static double fuelTankL(Context c) {
        float f = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_FUEL_TANK, -1f);
        return f > 0 ? f : Double.NaN;
    }

    public static void setFuelTankL(Context c, double v) {
        if (v > 0 && !Double.isNaN(v)) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putFloat(KEY_FUEL_TANK, (float) v).apply();
        }
    }

    public static double clampCap(double v) {
        if (Double.isNaN(v)) {
            return DEFAULT_CAP_KWH;
        }
        if (v < MIN_CAP_KWH) {
            return MIN_CAP_KWH;
        }
        if (v > MAX_CAP_KWH) {
            return MAX_CAP_KWH;
        }
        return v;
    }

    // ---------------- JSON 编解码 ----------------

    static JSONObject toJson(TripEngine.Trip t) {
        JSONObject o = new JSONObject();
        try {
            o.put("startWall", t.startWall);
            o.put("endWall", t.endWall);
            o.put("durationMs", t.durationMs);
            o.put("movingMs", t.movingMs);
            o.put("distanceKm", t.distanceKm);
            o.put("maxSpeedKmh", t.maxSpeedKmh);
            if (!Double.isNaN(t.socStart)) {
                o.put("socStart", t.socStart);
            }
            if (!Double.isNaN(t.socEnd)) {
                o.put("socEnd", t.socEnd);
            }
            o.put("capacityKwh", t.capacityKwh);
            o.put("avgSpeedKmh", t.avgSpeedKmh);
            o.put("movingAvgKmh", t.movingAvgKmh);
            if (!Double.isNaN(t.energyKwh)) {
                o.put("energyKwh", t.energyKwh);
            }
            if (!Double.isNaN(t.kwhPer100km)) {
                o.put("kwhPer100km", t.kwhPer100km);
            }
            o.put("endReason", t.endReason == null ? "" : t.endReason);
            if (!Double.isNaN(t.odoStart)) {
                o.put("odoStart", t.odoStart);
            }
            if (!Double.isNaN(t.odoEnd)) {
                o.put("odoEnd", t.odoEnd);
            }
            o.put("distanceSource", t.distanceSource == null ? "integral" : t.distanceSource);
            if (!Double.isNaN(t.energyStartKwh)) {
                o.put("energyStartKwh", t.energyStartKwh);
            }
            if (!Double.isNaN(t.energyEndKwh)) {
                o.put("energyEndKwh", t.energyEndKwh);
            }
            o.put("energySource", t.energySource == null ? "soc" : t.energySource);
            if (!Double.isNaN(t.fuelLevelStart)) {
                o.put("fuelLevelStart", t.fuelLevelStart);
            }
            if (!Double.isNaN(t.fuelLevelEnd)) {
                o.put("fuelLevelEnd", t.fuelLevelEnd);
            }
            if (!Double.isNaN(t.fuelConsumeThis)) {
                o.put("fuelConsumeThis", t.fuelConsumeThis);
            }
            if (!Double.isNaN(t.fuelLPer100km)) {
                o.put("fuelLPer100km", t.fuelLPer100km);
            }
            o.put("fuelSource", t.fuelSource == null ? "" : t.fuelSource);
            if (!Double.isNaN(t.fuelTankL)) {
                o.put("fuelTankL", t.fuelTankL);
            }
        } catch (Throwable ignore) {
        }
        return o;
    }

    static TripEngine.Trip fromJson(JSONObject o) {
        TripEngine.Trip t = new TripEngine.Trip();
        t.startWall = o.optLong("startWall", 0L);
        t.endWall = o.optLong("endWall", t.startWall);
        t.durationMs = o.optLong("durationMs", 0L);
        t.movingMs = o.optLong("movingMs", 0L);
        t.distanceKm = o.optDouble("distanceKm", 0);
        t.maxSpeedKmh = o.optDouble("maxSpeedKmh", 0);
        t.socStart = o.has("socStart") ? o.optDouble("socStart", Double.NaN) : Double.NaN;
        t.socEnd = o.has("socEnd") ? o.optDouble("socEnd", Double.NaN) : Double.NaN;
        t.capacityKwh = o.optDouble("capacityKwh", DEFAULT_CAP_KWH);
        t.avgSpeedKmh = o.optDouble("avgSpeedKmh", 0);
        t.movingAvgKmh = o.optDouble("movingAvgKmh", 0);
        t.energyKwh = o.has("energyKwh") ? o.optDouble("energyKwh", Double.NaN) : Double.NaN;
        t.kwhPer100km = o.has("kwhPer100km") ? o.optDouble("kwhPer100km", Double.NaN) : Double.NaN;
        t.endReason = o.optString("endReason", "");
        t.odoStart = o.has("odoStart") ? o.optDouble("odoStart", Double.NaN) : Double.NaN;
        t.odoEnd = o.has("odoEnd") ? o.optDouble("odoEnd", Double.NaN) : Double.NaN;
        t.distanceSource = o.optString("distanceSource", "integral");
        t.energyStartKwh = o.has("energyStartKwh") ? o.optDouble("energyStartKwh", Double.NaN) : Double.NaN;
        t.energyEndKwh = o.has("energyEndKwh") ? o.optDouble("energyEndKwh", Double.NaN) : Double.NaN;
        t.energySource = o.optString("energySource", "soc");
        t.fuelLevelStart = o.has("fuelLevelStart") ? o.optDouble("fuelLevelStart", Double.NaN) : Double.NaN;
        t.fuelLevelEnd = o.has("fuelLevelEnd") ? o.optDouble("fuelLevelEnd", Double.NaN) : Double.NaN;
        t.fuelConsumeThis = o.has("fuelConsumeThis") ? o.optDouble("fuelConsumeThis", Double.NaN) : Double.NaN;
        t.fuelLPer100km = o.has("fuelLPer100km") ? o.optDouble("fuelLPer100km", Double.NaN) : Double.NaN;
        t.fuelSource = o.optString("fuelSource", "");
        t.fuelTankL = o.has("fuelTankL") ? o.optDouble("fuelTankL", Double.NaN) : Double.NaN;
        return t;
    }

    // ---------------- 历史行程 ----------------

    public static List<TripEngine.Trip> loadTrips(Context c) {
        synchronized (LOCK) {
            return loadTripsLocked(c);
        }
    }

    private static List<TripEngine.Trip> loadTripsLocked(Context c) {
        List<TripEngine.Trip> out = new ArrayList<>();
        try {
            File f = new File(c.getFilesDir(), FILE_TRIPS);
            if (!f.exists()) {
                return out;
            }
            String s = readFile(f);
            if (s == null || s.isEmpty()) {
                return out;
            }
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                try {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null) {
                        out.add(fromJson(o));
                    }
                } catch (Throwable ignore) {
                    // 坏条目跳过，不因一条坏数据丢全部
                }
            }
        } catch (Throwable ignore) {
        }
        sortNewestFirst(out);
        return out;
    }

    /** 追加一条行程并落盘（自动排序/裁剪到 MAX_TRIPS）。 */
    public static void append(Context c, TripEngine.Trip t) {
        if (t == null) {
            return;
        }
        synchronized (LOCK) {
            List<TripEngine.Trip> list = loadTripsLocked(c);
            list.add(t);
            saveTripsLocked(c, list);
        }
    }

    public static boolean delete(Context c, long startWall) {
        synchronized (LOCK) {
            List<TripEngine.Trip> list = loadTripsLocked(c);
            boolean removed = false;
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).startWall == startWall) {
                    list.remove(i);
                    removed = true;
                    break;
                }
            }
            if (removed) {
                saveTripsLocked(c, list);
            }
            return removed;
        }
    }

    public static void clearTrips(Context c) {
        synchronized (LOCK) {
            writeAtomic(new File(c.getFilesDir(), FILE_TRIPS), "[]");
        }
    }

    private static void saveTripsLocked(Context c, List<TripEngine.Trip> list) {
        try {
            sortNewestFirst(list);
            while (list.size() > MAX_TRIPS) {
                list.remove(list.size() - 1);
            }
            JSONArray a = new JSONArray();
            for (TripEngine.Trip t : list) {
                a.put(toJson(t));
            }
            writeAtomic(new File(c.getFilesDir(), FILE_TRIPS), a.toString());
        } catch (Throwable ignore) {
        }
    }

    private static void sortNewestFirst(List<TripEngine.Trip> list) {
        Collections.sort(list, (x, y) -> Long.compare(y.startWall, x.startWall));
    }

    // ---------------- 进行中行程现场（崩溃恢复） ----------------

    public static void saveActive(Context c, TripEngine.Trip t, long lastWall) {
        if (t == null) {
            return;
        }
        synchronized (LOCK) {
            JSONObject o = toJson(t);
            try {
                o.put("lastWall", lastWall);
            } catch (Throwable ignore) {
            }
            writeAtomic(new File(c.getFilesDir(), FILE_ACTIVE), o.toString());
        }
    }

    public static JSONObject loadActive(Context c) {
        synchronized (LOCK) {
            try {
                File f = new File(c.getFilesDir(), FILE_ACTIVE);
                if (!f.exists()) {
                    return null;
                }
                String s = readFile(f);
                if (s == null || s.isEmpty()) {
                    return null;
                }
                return new JSONObject(s);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    public static void clearActive(Context c) {
        synchronized (LOCK) {
            try {
                File f = new File(c.getFilesDir(), FILE_ACTIVE);
                if (f.exists()) {
                    f.delete();
                }
            } catch (Throwable ignore) {
            }
        }
    }

    // ---------------- 文件工具 ----------------

    private static String readFile(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /** 临时文件写完再 rename，避免半截 JSON（断电/杀进程安全）。 */
    private static boolean writeAtomic(File dst, String content) {
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        FileOutputStream fo = null;
        try {
            fo = new FileOutputStream(tmp);
            fo.write(content.getBytes(StandardCharsets.UTF_8));
            fo.flush();
            try {
                fo.getFD().sync();
            } catch (Throwable ignore) {
            }
            fo.close();
            fo = null;
            if (tmp.renameTo(dst)) {
                return true;
            }
            if (dst.exists()) {
                dst.delete();
            }
            return tmp.renameTo(dst);
        } catch (Throwable t) {
            return false;
        } finally {
            if (fo != null) {
                try {
                    fo.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }
}
