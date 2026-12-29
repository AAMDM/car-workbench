package com.example.vehiclespeed;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * C6：属性序列录制/标定采集器（Android 适配层）。
 *
 * 默认关闭；开启后以 owner="capture" 加入 AppCore 订阅协调器（不改引擎/AIDL），
 * 只读记录白名单属性的真机变化序列到 filesDir/capture/*.csv，专供「待实车标定」取证。
 * 限频 ≥1s、单文件 5000 行 / 512KB 上限、绝不写车机属性或执行 root 命令。
 */
public final class PropCapture {

    private static final String PREFS = "capture";
    private static final String KEY_ON = "on";
    private static final String DIR = "capture";

    private static volatile boolean sEnabled;
    private static File sFile;
    private static OutputStreamWriter sWriter;
    private static int sLines;
    private static long sBytes;
    private static Long sLastMono;

    private PropCapture() {
    }

    public static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false);
    }

    /** 开关录制；关闭时释放订阅与文件句柄 */
    public static synchronized void setEnabled(Context c, boolean on) {
        sEnabled = on;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply();
        if (on) {
            AppCore.subAdd("capture", PropRecorderCore.WHITELIST);
        } else {
            close();
            AppCore.subRemove("capture");
        }
    }

    /** 进程级挂载（AppCore.init 调用）：默认关闭时零订阅、零文件开销 */
    public static void init(Context c) {
        sEnabled = enabled(c);
        if (sEnabled) {
            AppCore.subAdd("capture", PropRecorderCore.WHITELIST);
        }
    }

    /** AppCore.eventCb 进程级入口；关闭时一次 volatile 读即返回，不干扰其他事件消费 */
    public static void onEvent(Context c, String json) {
        if (!sEnabled || json == null || !json.contains("\"t\":\"ev\"")) {
            return;
        }
        synchronized (PropCapture.class) {
            onEventLocked(c, json);
        }
    }

    private static void onEventLocked(Context c, String json) {
        try {
            JSONObject o = new JSONObject(json);
            long prop = o.optLong("prop", -1);
            if (!PropRecorderCore.allowed(prop)) {
                return;
            }
            long now = android.os.SystemClock.elapsedRealtime();
            if (!PropRecorderCore.shouldSample(now, sLastMono, PropRecorderCore.MIN_INTERVAL_MS)) {
                return;
            }
            if (!PropRecorderCore.withinLimit(sLines, sBytes)) {
                close(); // 达上限则停写，等待用户手动重新开始
                return;
            }
            if (sWriter == null) {
                open(c);
            }
            if (sWriter == null) {
                return;
            }
            String i32 = arrText(o.optJSONArray("int32"));
            String f32 = arrText(o.optJSONArray("float"));
            String line = PropRecorderCore.line(System.currentTimeMillis(), prop, i32, f32);
            sWriter.write(line);
            sWriter.flush();
            sLines++;
            sBytes += line.getBytes(StandardCharsets.UTF_8).length;
            sLastMono = now;
        } catch (Throwable ignore) {
            // 录制是诊断辅助，任何异常绝不影响主链路
        }
    }

    /** 手动开启新一段录制（清空限频基准并新建文件） */
    public static synchronized void startNew(Context c) {
        close();
        sLastMono = null;
        setEnabled(c, true);
    }

    private static void open(Context c) throws Exception {
        File dir = new File(c.getFilesDir(), DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new java.io.IOException("无法创建录制目录");
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File base = dir.getCanonicalFile();
        File f = new File(base, "session_" + stamp + ".csv").getCanonicalFile();
        if (!f.getPath().startsWith(base.getPath() + File.separator)) {
            throw new java.io.SecurityException("录制路径越界");
        }
        if (f.exists()) {
            f = new File(base, "session_" + stamp + "_" + System.nanoTime() + ".csv").getCanonicalFile();
        }
        String head = PropRecorderCore.header();
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(head.getBytes(StandardCharsets.UTF_8));
        }
        sWriter = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8);
        sFile = f;
        sLines = 1;
        sBytes = head.getBytes(StandardCharsets.UTF_8).length;
    }

    private static void close() {
        if (sWriter != null) {
            try {
                sWriter.close();
            } catch (Throwable ignored) {
            }
            sWriter = null;
        }
    }

    private static String arrText(JSONArray a) {
        if (a == null || a.length() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length() && i < 8; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(a.optString(i, ""));
        }
        return sb.append(']').toString();
    }

    /** 当前状态文本（供工具页展示） */
    public static synchronized String status(Context c) {
        if (!enabled(c)) {
            return "关闭（默认，零订阅零写盘）";
        }
        return "录制中：" + (sFile == null ? "等待首个事件" : sFile.getName())
                + "（" + sLines + "/" + PropRecorderCore.MAX_LINES + " 行）";
    }
}
