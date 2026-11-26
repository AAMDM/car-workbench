package com.example.vehiclespeed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * v1.58 开机自启：车机启动完成后拉起主界面，onCreate 检测到 autostart extra
 * 后延迟自动执行本地 ADB 连接。
 *
 * 回路全貌（2026-10-04 实测定案）：
 *   车机重启后一切调试归零（persist.adb.tls_server.enable 回 0、无任何监听）
 *   → 本 Receiver 拉起 App → App 延迟自动连接
 *   → 连接失败触发 LocalAdbManager.bootstrapAndConnect：
 *     setprop persist.adb.tls_server.enable 1（零权限，固件 SELinux 放行）
 *     → init 拉起 TLS adbd（随机端口写 service.adb.tls.port）
 *     → TLS 握手 → adb root → 引擎拉起 → 按键捕获恢复
 *
 * 注意：部分厂商 ROM 拦截三方应用的开机广播，请在车机系统设置的
 * 「自启动管理」里给本应用开启自启动权限，否则需手动打开 App 触发。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action);
        if (!boot) {
            return;
        }
        android.util.Log.i("BootReceiver", "收到开机广播: " + action + "，拉起主界面");
        try {
            // v3.24：intent 必须带 ACTION_MAIN+CATEGORY_LAUNCHER——launcher 点击时 AMS
            // 校验 task 根 intent 的 LAUNCHER 语义，不匹配会清栈重建 MainActivity
            //（表现：进程活着但 Activity 重建、「回前台确认」日志永不出现）。
            // filterEquals 不比 extras，autostart 参数照常传递。去掉 CLEAR_TOP
            //（NEW_TASK 下 CLEAR_TOP 会销毁重建而非复用）。
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setClass(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            i.putExtra("autostart", true);
            context.startActivity(i);
        } catch (Throwable t) {
            // Android 10+ 后台启动 Activity 受限的 ROM 上可能被拦截：
            // 此时用户手动打开 App 即可触发同样的自举链路
            android.util.Log.w("BootReceiver", "开机拉起主界面失败（需自启动权限）: " + t);
        }
    }
}
