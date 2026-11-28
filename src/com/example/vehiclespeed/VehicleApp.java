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

    // ---------------- v3.55 跨进程单例锁 ----------------
    // 车机重启后，厂商「自启动管理」与本项目 BootReceiver 可能把 App 拉起两个进程；
    // 两个进程各自的看门狗都会建立带合法 token 的连接，而引擎是「新连接顶掉旧连接」
    // 设计 => 两进程无限互踢（现象：车辆重启后反复「已连接 → socket 已断开」循环，
    // 重启 App/引擎均无效——杀掉前台进程，另一个影子进程还在踢）。
    // 文件锁保证同一时刻只有一个主实例存活：抢锁失败的进程直接退出。
    // 三个引用必须持有为 static：FileChannel/FileLock 被 GC 回收或流关闭会释放锁。
    private static java.nio.channels.FileLock sLock;
    private static java.nio.channels.FileChannel sLockChannel;
    private static java.io.RandomAccessFile sLockFile;

    /** true = 本进程是主实例；false = 已有主实例，本进程应退出 */
    private boolean acquireSingletonLock() {
        try {
            java.io.File f = new java.io.File(getFilesDir(), "vs_singleton.lock");
            sLockFile = new java.io.RandomAccessFile(f, "rw");
            sLockChannel = sLockFile.getChannel();
            sLock = sLockChannel.tryLock();
            if (sLock != null) {
                Trace.write(this, "单例锁已获取（pid=" + android.os.Process.myPid()
                        + "，主实例）");
                return true;
            }
            Trace.write(this, "单例锁被占用：已有主实例运行，本进程退出（防双进程互踢）");
            return false;
        } catch (Throwable t) {
            // 锁机制异常时放行（fail-open）：宁可退化回可双进程，也不能让 App 无法启动
            Trace.write(this, "单例锁获取异常（放行）: " + t);
            return true;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();

        // v3.55：双进程互踢防护——抢不到单例锁的影子进程立即退场。
        // 必须放在一切初始化（含看门狗/连接逻辑）之前。
        if (!acquireSingletonLock()) {
            System.exit(0);
            return;
        }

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
