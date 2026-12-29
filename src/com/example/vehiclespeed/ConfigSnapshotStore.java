package com.example.vehiclespeed;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * C3：配置快照收集、落盘与回滚（Android 适配层）。
 *
 * 只读写明确白名单内的非敏感 SharedPreferences 键（类型前缀 i:/b:/f: 保真）；
 * 不包含路径、口令、分享目录等敏感项；工作流规则请用工作流页自带导入导出。
 * 回滚前强制自动保存当前快照，避免误操作不可恢复。
 */
public final class ConfigSnapshotStore {

    private static final String DIR = "snapshots";
    private static final String PREFIX = "cwcfg_";
    private static final String[] WHITELIST = {
            "quickops.st_avas:i", "quickops.st_loud:i", "quickops.st_limiter:i",
            "quickops.st_mirror:i", "quickops.st_trunk:i", "quickops.st_fog:i",
            "quickops.st_wless:i", "quickops.st_disp:i",
            "quickops.ball_avas:b", "quickops.ball_loud:b", "quickops.ball_limiter:b",
            "quickops.ball_mirror:b", "quickops.ball_trunk:b", "quickops.ball_fog:b",
            "quickops.ball_wless:b", "quickops.ball_disp:b",
            "quickops.avas_interval_ms:i",
            "trip.auto:b", "trip.cap_kwh:f",
            "energy.enabled:b", "energy.dischargeSoc:f", "energy.fullRange:b",
            "ui.theme_mode:i", "ui.bg_alpha:i", "ui.nav_folded:b"
    };

    private ConfigSnapshotStore() {
    }

    /** 收集当前白名单配置项 */
    public static ConfigSnapshot.Snapshot collect(Context c) {
        ConfigSnapshot.Snapshot s = new ConfigSnapshot.Snapshot();
        s.createdAt = System.currentTimeMillis();
        for (String spec : WHITELIST) {
            int c1 = spec.indexOf('.');
            int c2 = spec.lastIndexOf(':');
            String pref = spec.substring(0, c1);
            String key = spec.substring(c1 + 1, c2);
            String type = spec.substring(c2 + 1);
            SharedPreferences p = c.getSharedPreferences(pref, Context.MODE_PRIVATE);
            String val;
            if ("b".equals(type)) {
                val = "b:" + (p.getBoolean(key, false) ? "1" : "0");
            } else if ("f".equals(type)) {
                val = "f:" + p.getFloat(key, -1f);
            } else {
                val = "i:" + p.getInt(key, 0);
            }
            s.entries.put(pref + "." + key, val);
        }
        return s;
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.exists() && !d.mkdirs()) {
            throw new IllegalStateException("无法创建快照目录");
        }
        return d;
    }

    private static File safeFile(Context c, String name) throws Exception {
        File base = dir(c).getCanonicalFile();
        File f = new File(base, name).getCanonicalFile();
        if (!f.getPath().startsWith(base.getPath() + File.separator)) {
            throw new java.io.SecurityException("快照路径越界");
        }
        return f;
    }

    /** 保存当前配置为快照，返回文件绝对路径 */
    public static String saveNow(Context c) throws Exception {
        ConfigSnapshot.Snapshot s = collect(c);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(s.createdAt));
        File f = safeFile(c, PREFIX + stamp + ".txt");
        if (f.exists()) {
            f = safeFile(c, PREFIX + stamp + "_" + System.nanoTime() + ".txt");
        }
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(ConfigSnapshot.serialize(s).getBytes(StandardCharsets.UTF_8));
        }
        return f.getAbsolutePath();
    }

    /** 列出已保存快照（按文件名倒序，最新在前） */
    public static List<File> list(Context c) {
        File[] arr = dir(c).listFiles((d, n) -> n.startsWith(PREFIX) && n.endsWith(".txt"));
        List<File> out = new ArrayList<>();
        if (arr != null) {
            for (File f : arr) {
                if (f.isFile()) {
                    out.add(f);
                }
            }
        }
        out.sort((a, b) -> b.getName().compareTo(a.getName()));
        return out;
    }

    /** 回滚到指定快照：先自动备份当前配置，再按白名单写回 */
    public static String restore(Context c, ConfigSnapshot.Snapshot target) throws Exception {
        String backup = saveNow(c); // 强制前置备份，防误操作
        for (String spec : WHITELIST) {
            int c1 = spec.indexOf('.');
            int c2 = spec.lastIndexOf(':');
            String pref = spec.substring(0, c1);
            String key = spec.substring(c1 + 1, c2);
            String type = spec.substring(c2 + 1);
            String val = target.entries.get(pref + "." + key);
            if (val == null) {
                continue;
            }
            SharedPreferences.Editor ed = c.getSharedPreferences(pref, Context.MODE_PRIVATE).edit();
            if ("b".equals(type) && val.startsWith("b:")) {
                ed.putBoolean(key, "1".equals(val.substring(2)));
            } else if ("f".equals(type) && val.startsWith("f:")) {
                try {
                    ed.putFloat(key, Float.parseFloat(val.substring(2)));
                } catch (NumberFormatException ignored) {
                    continue;
                }
            } else if ("i".equals(type) && val.startsWith("i:")) {
                try {
                    ed.putInt(key, Integer.parseInt(val.substring(2)));
                } catch (NumberFormatException ignored) {
                    continue;
                }
            } else {
                continue; // 类型不符，跳过而非猜测
            }
            ed.apply();
        }
        QuickOps.postRefreshAll();
        return backup;
    }
}
