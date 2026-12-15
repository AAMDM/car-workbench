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
import java.util.List;

/**
 * v3.135 能量异常事件持久化（模块独立存储，不与其他模块共享文件）。
 *  - 事件：filesDir/energy_events.json（JSON 数组，最新在后，最多 MAX_EVENTS 条，原子写）
 *  - 设置：SharedPreferences "energy"（enabled 监测开关）
 * 容错：读失败按空；逐条跳过坏数据；写失败静默。
 */
public final class EnergyStore {

    private static final String PREFS = "energy";
    private static final String KEY_ENABLED = "enabled";
    private static final String FILE = "energy_events.json";
    public static final int MAX_EVENTS = 200;

    private static final Object LOCK = new Object();

    private EnergyStore() {
    }

    public static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, on).apply();
    }

    static JSONObject toJson(EnergyGuard.Event e) {
        JSONObject o = new JSONObject();
        try {
            o.put("wall", e.wall);
            o.put("type", e.type);
            o.put("label", e.label);
            o.put("context", e.context);
            o.put("socFrom", e.socFrom);
            o.put("socTo", e.socTo);
            o.put("deltaPct", e.deltaPct);
            o.put("windowMs", e.windowMs);
            o.put("ratePctPerSec", e.ratePctPerSec);
            // v3.137：车机充电状态原值与分歧标记（供实车标定枚举语义）
            o.put("chargeStateRaw", e.chargeStateRaw);
            o.put("chargeStateConflict", e.chargeStateConflict);
            o.put("suppressedBefore", e.suppressedBefore);
        } catch (Throwable ignore) {
        }
        return o;
    }

    static EnergyGuard.Event fromJson(JSONObject o) {
        EnergyGuard.Event e = new EnergyGuard.Event();
        e.wall = o.optLong("wall", 0L);
        e.type = o.optString("type", "");
        e.label = o.optString("label", e.type);
        e.context = o.optString("context", "");
        e.socFrom = o.optDouble("socFrom", 0);
        e.socTo = o.optDouble("socTo", 0);
        e.deltaPct = o.optDouble("deltaPct", 0);
        e.windowMs = o.optLong("windowMs", 0L);
        e.ratePctPerSec = o.optDouble("ratePctPerSec", 0);
        e.chargeStateRaw = o.optInt("chargeStateRaw", -1);
        e.chargeStateConflict = o.optBoolean("chargeStateConflict", false);
        e.suppressedBefore = o.optInt("suppressedBefore", 0);
        return e;
    }

    public static List<EnergyGuard.Event> load(Context c) {
        synchronized (LOCK) {
            return loadLocked(c);
        }
    }

    private static List<EnergyGuard.Event> loadLocked(Context c) {
        List<EnergyGuard.Event> out = new ArrayList<>();
        try {
            File f = new File(c.getFilesDir(), FILE);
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
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static void append(Context c, EnergyGuard.Event e) {
        if (e == null) {
            return;
        }
        synchronized (LOCK) {
            List<EnergyGuard.Event> list = loadLocked(c);
            list.add(e);
            while (list.size() > MAX_EVENTS) {
                list.remove(0);
            }
            JSONArray a = new JSONArray();
            for (EnergyGuard.Event x : list) {
                a.put(toJson(x));
            }
            writeAtomic(new File(c.getFilesDir(), FILE), a.toString());
        }
    }

    public static void clear(Context c) {
        synchronized (LOCK) {
            writeAtomic(new File(c.getFilesDir(), FILE), "[]");
        }
    }

    private static void writeAtomic(File f, String content) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                out.close();
            }
            if (f.exists()) {
                f.delete();
            }
            tmp.renameTo(f);
        } catch (Throwable ignore) {
        }
    }

    private static String readFile(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
