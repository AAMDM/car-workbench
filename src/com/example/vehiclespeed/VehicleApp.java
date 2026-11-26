package com.example.vehiclespeed;

import android.app.Application;
import android.util.Log;

import rikka.shizuku.ShizukuProvider;

/**
 * 官方 Shizuku demo 有自定义 Application（.DemoApplication），此处补齐。
 *
 * 作用：在主进程（非 provider 进程）中启用 Shizuku 的跨进程 binder 获取通路。
 *  - enableMultiProcessSupport(true)：让 provider 收到 server 推来的 binder 后广播
 *    ACTION_BINDER_RECEIVED，其它进程才能感知。
 *  - requestBinderForNonProviderProcess(this)：注册该广播接收器，并主动向
 *    provider 进程调一次 METHOD_GET_BINDER 取回 binder。
 *
 * 必须在 ShizukuProvider.onCreate() 之前调用（Application.onCreate 早于
 * ContentProvider 创建），故放在这里。
 */
public class VehicleApp extends Application {

    private static final String TAG = "VehicleApp";

    @Override
    public void onCreate() {
        super.onCreate();

        // 每个进程都会执行：主进程留一条痕迹（Trace 类保留用于排查）
        String self = getProcessNameSafe();
        Trace.write(this, "VehicleApp.onCreate process=" + self
                + " pid=" + android.os.Process.myPid()
                + " uid=" + android.os.Process.myUid());

        try {
            ShizukuProvider.enableMultiProcessSupport(true);
            Log.i(TAG, "ShizukuProvider.enableMultiProcessSupport(true) 已启用");
        } catch (Throwable t) {
            Log.w(TAG, "enableMultiProcessSupport 失败（忽略）", t);
        }

        try {
            ShizukuProvider.requestBinderForNonProviderProcess(this);
            Log.i(TAG, "requestBinderForNonProviderProcess 已调用（已注册 binder 广播接收器）");
        } catch (Throwable t) {
            Log.w(TAG, "requestBinderForNonProviderProcess 失败", t);
        }
    }

    private String getProcessNameSafe() {
        try {
            int pid = android.os.Process.myPid();
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (android.app.ActivityManager.RunningAppProcessInfo info
                        : am.getRunningAppProcesses()) {
                    if (info.pid == pid && info.processName != null) {
                        return info.processName;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "unknown";
    }
}
