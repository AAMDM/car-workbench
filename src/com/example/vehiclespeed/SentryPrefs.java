package com.example.vehiclespeed;

import android.content.Context;

/**
 * 哨兵设置存储（哨兵-P1）。
 * P1 仅摄像头 ID 映射（实测枚举：前20/后21/左22/右23，可改）；
 * 后续 P 线在此文件扩展分辨率/帧率/码率/分段时长/存储目录等。
 */
public final class SentryPrefs {

    private static final String FILE = "sentry_prefs";
    private static final String KEY_CAM_IDS = "cam_ids"; // "前,后,左,右"
    private static final String KEY_SAVE_DIR = "save_dir"; // P3b：手动保存目录（空=自动探测）
    private static final String KEY_SEG_MIN = "seg_min"; // P5：分段时长（分钟，0=不分段）
    private static final String KEY_BIT_MBPS = "bit_mbps"; // P5：录像码率（Mbps）

    private SentryPrefs() {
    }

    /** 返回 [前, 后, 左, 右] 四路摄像头 ID（缺失位为空串）。
     *  默认值来自用户实测枚举：前22 / 后20 / 左23 / 右21 */
    public static String[] camIds(Context c) {
        String s = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(KEY_CAM_IDS, "22,20,23,21");
        String[] p = s.split(",");
        String[] r = new String[4];
        for (int i = 0; i < 4; i++) {
            r[i] = (i < p.length) ? p[i].trim() : "";
        }
        return r;
    }

    public static void setCamIds(Context c, String front, String rear, String left, String right) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putString(KEY_CAM_IDS, front + "," + rear + "," + left + "," + right)
                .apply();
    }

    /** P3b：手动保存目录（如 /storage/usb1）；空串=自动探测 */
    public static String saveDir(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(KEY_SAVE_DIR, "");
    }

    public static void setSaveDir(Context c, String dir) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putString(KEY_SAVE_DIR, dir == null ? "" : dir.trim())
                .apply();
    }

    /** P5：分段时长（分钟）。默认 3；0=不分段（单文件到底） */
    public static int segMinutes(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getInt(KEY_SEG_MIN, 3);
    }

    public static void setSegMinutes(Context c, int min) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_SEG_MIN, min).apply();
    }

    /** P5：录像码率（Mbps）。默认 4（静态场景最优性价比） */
    public static int bitMbps(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getInt(KEY_BIT_MBPS, 4);
    }

    public static void setBitMbps(Context c, int mbps) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_BIT_MBPS, mbps).apply();
    }

    // ---- P9a-3：录制格式 / 四向 码率 / 四向 分辨率 ----

    private static final String KEY_REC_FORMAT = "rec_format"; // 0=四路分文件 1=四向
    private static final String KEY_QUAD_BIT = "quad_bit_mbps"; // 四向 码率（标档锚定值）
    private static final String KEY_QUAD_RES = "quad_res"; // v3.26 档位：0=省 1=标 2=高
    private static final String KEY_QUAD_ASPECT = "quad_aspect"; // v3.26：0=4:3 1=16:9（盲区同款裁切）

    /** 录制格式：0=四路分文件（默认），1=四向 单文件 */
    public static int recFormat(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_REC_FORMAT, 0);
    }

    public static void setRecFormat(Context c, int f) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_REC_FORMAT, f).apply();
    }

    /** 四向 码率（Mbps）。默认 16（四格合一张图的起步值） */
    public static int quadBitMbps(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_QUAD_BIT, 16);
    }

    public static void setQuadBitMbps(Context c, int mbps) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_QUAD_BIT, mbps).apply();
    }

    /** 四向 档位：0=省 1=标（默认） 2=高（1:1 零损） */
    public static int quadRes(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_QUAD_RES, 1);
    }

    public static void setQuadRes(Context c, int res) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_QUAD_RES, res).apply();
    }

    /** v3.26 合成比例：0=4:3（原视野）1=16:9（盲区同款裁切） */
    public static int quadAspect(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_QUAD_ASPECT, 0);
    }

    // ---- v3.46 行车记录仪档位联动 ----

    private static final String KEY_DC_GEAR_LINK = "dc_gear_link"; // 非 P 开录 · P 停录

    /** 行车记录仪档位联动：false=关（默认，纯手动）true=非 P 档自动开录、P 档停录 */
    public static boolean dcGearLink(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_DC_GEAR_LINK, false);
    }

    public static void setDcGearLink(Context c, boolean on) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_DC_GEAR_LINK, on).apply();
    }

    // ---- v3.56 行车记录仪 P 档自动停录 ----

    private static final String KEY_DC_P_STOP = "dc_p_stop"; // 手动录制 · 回P自动结束

    /** P 档自动停录：false=关（默认）true=手动录制挂 P 后自动停（与档位联动互斥） */
    public static boolean dcPStop(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_DC_P_STOP, false);
    }

    public static void setDcPStop(Context c, boolean on) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_DC_P_STOP, on).apply();
    }

    public static void setQuadAspect(Context c, int aspect) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_QUAD_ASPECT, aspect).apply();
    }

    /** v3.26：档位 × 比例 → 宽高（[w,h]），非法档回落标档 4:3。
     *  每象限：省=640×480/640×360（0.5× 超采样） 标=960×720/960×540（0.75×）
     *  高=1280×960/1280×720（与相机流 1:1，像素零损天花板） */
    public static int[] quadResSize(int res, boolean aspect169) {
        switch (res) {
            case 0: // 省
                return aspect169 ? new int[]{1280, 720} : new int[]{1280, 960};
            case 2: // 高
                return aspect169 ? new int[]{2560, 1440} : new int[]{2560, 1920};
            default: // 标
                return aspect169 ? new int[]{1920, 1080} : new int[]{1920, 1440};
        }
    }

    /** v3.27 行车记录仪 分段时长（分钟）。独立于哨兵 segMinutes，默认 3 */
    public static int dcSegMinutes(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("dc_seg_min", 3);
    }

    public static void setDcSegMinutes(Context c, int min) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt("dc_seg_min", min).apply();
    }

    // ---- P7b：运动检测灵敏度（0=低 1=中 2=高） ----

    private static final String KEY_SENS = "motion_sens";

    public static int motionSens(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_SENS, 1);
    }

    public static void setMotionSens(Context c, int sens) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_SENS, sens).apply();
    }

    // ---- P7.5b：振动检测灵敏度（0=低 1=中 2=高 3=关闭） ----

    private static final String KEY_VIB_SENS = "vib_sens";

    public static int vibSens(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_VIB_SENS, 1);
    }

    public static void setVibSens(Context c, int sens) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_VIB_SENS, sens).apply();
    }

    // ---- v3.144：哨兵与行车记录仪分开的存储上限（MB，0=仅按可用空间红线） ----

    private static final String KEY_SENTRY_LIMIT_MB = "sentry_limit_mb";
    private static final String KEY_DC_LIMIT_MB = "dc_limit_mb";

    public static int sentryLimitMb(Context c) {
        return clampLimitMb(c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getInt(KEY_SENTRY_LIMIT_MB, 2048));
    }

    public static void setSentryLimitMb(Context c, int mb) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_SENTRY_LIMIT_MB, clampLimitMb(mb)).apply();
    }

    public static int dashcamLimitMb(Context c) {
        return clampLimitMb(c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getInt(KEY_DC_LIMIT_MB, 4096));
    }

    public static void setDashcamLimitMb(Context c, int mb) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt(KEY_DC_LIMIT_MB, clampLimitMb(mb)).apply();
    }

    /** 0=不设目录上限（仅按可用空间红线）；其余夹到 100~65536 MB */
    private static int clampLimitMb(int mb) {
        if (mb <= 0) {
            return 0;
        }
        return Math.max(100, Math.min(65536, mb));
    }
}
