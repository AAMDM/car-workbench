package com.example.vehiclespeed;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 跨进程诊断：把 :vehicle_root 进程（root 进程）里的执行痕迹写到文件，
 * 供主进程读取展示，从而无需 adb logcat 即可判断：
 *
 *   - 文件不存在/为空  => app_process 进程根本没被 Shizuku server 拉起
 *   - 有 "Application"  => 进程起来了
 *   - 有 "onCreate"     => Service 被实例化
 *   - 有 "onBind"       => Service 的 onBind 被调用了
 *   - 有 "EXCEPTION"    => 具体异常堆栈
 *
 * 同时写两个位置：App 自己的 filesDir，以及 root 可写的 /data/local/tmp，
 * 并用 chmod 0666 兜底（root 进程创建的文件 App 未必可读）。
 */
public final class Trace {

    private static final String TAG = "VehicleTrace";
    private static final String NAME = "root_trace.txt";
    private static final String GLOBAL = "/data/local/tmp/" + NAME;

    /** 单文件上限 512KB：超限即清空重来，防止长期运行无限增长（v1.46） */
    private static final long MAX_BYTES = 512L * 1024L;

    private Trace() {
    }

    static void write(Context context, String line) {
        String msg = timeStamp() + " " + line;
        Log.i(TAG, line);
        append(new File(context.getFilesDir(), NAME), msg);
        File g = new File(GLOBAL);
        append(g, msg);
        try {
            Runtime.getRuntime().exec(new String[]{"chmod", "666", g.getAbsolutePath()});
        } catch (Throwable ignored) {
        }
    }

    /** 无 Context 轻量版（RuleEngine 等 root 进程内组件用）：Log + /data/local/tmp */
    static void write(String line) {
        String msg = timeStamp() + " " + line;
        Log.i(TAG, line);
        append(new File(GLOBAL), msg);
    }

    static String read(Context context) {
        StringBuilder sb = new StringBuilder();
        readInto(new File(context.getFilesDir(), NAME), sb);
        readInto(new File(GLOBAL), sb);
        String s = sb.toString().trim();
        return s.isEmpty() ? "（无记录：:vehicle_root 进程未被拉起，或没来得及写入）" : s;
    }

    static void clear(Context context) {
        try {
            new File(context.getFilesDir(), NAME).delete();
            Runtime.getRuntime().exec(new String[]{"sh", "-c", "rm -f " + GLOBAL});
        } catch (Throwable ignored) {
        }
    }

    private static void append(File f, String line) {
        FileOutputStream out = null;
        try {
            // v1.46：超 512KB 直接删掉重建（不保留旧内容——诊断日志只看最近现场，
            // 并发 append 最坏丢一行，可接受；root 侧权限由 write() 里的 chmod 666 兜底）
            if (f.length() > MAX_BYTES) {
                f.delete();
            }
            out = new FileOutputStream(f, true);
            out.write((line + "\n").getBytes("UTF-8"));
        } catch (Throwable t) {
            Log.w(TAG, "写入失败 " + f, t);
        } finally {
            close(out);
        }
    }

    private static void readInto(File f, StringBuilder sb) {
        java.io.FileInputStream in = null;
        try {
            if (!f.exists()) return;
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) f.length() + 1];
            int n = in.read(buf);
            if (n > 0) {
                sb.append(new String(buf, 0, n, "UTF-8"));
            }
        } catch (Throwable t) {
            Log.w(TAG, "读取失败 " + f, t);
        } finally {
            close(in);
        }
    }

    private static void close(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    private static String timeStamp() {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
    }
}
