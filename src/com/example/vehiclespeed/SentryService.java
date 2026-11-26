package com.example.vehiclespeed;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/**
 * 哨兵-P4b：录制前台服务（薄壳）。
 *
 * 定位：只当「生命周期保护伞」，不承载任何相机/录制逻辑——
 * Camera2/MediaRecorder 对象仍归 Activity 持有的 SentryPreview，服务仅负责：
 *   1. startForeground(camera 类型) 把进程抬到前台优先级，息屏/后台后
 *      相机使用为「官方合法前台行为」，不受 ROM 后台相机策略收紧影响；
 *   2. 常驻最低优先级静音通知（Android 8+ 强制），顺带充当录制状态的外部指示。
 *
 * 边界（与用户确认过的场景一致）：若进程真被杀录制会停——哨兵场景
 * （锁车不下电、App 恒前台、无人操作）不存在该路径，故不做录制逻辑迁移。
 *
 * 生命周期：● 全部录制 → start()；停止全部/关闭预览 → stop()。
 * 录制路数变化经 start()/updateNotice() 刷新通知文案（复用同一通知 id）。
 */
public final class SentryService extends Service {

    private static final String CH_ID = "sentry_rec_v2"; // v1.98：换 ID 使 LOW 生效（旧渠道已固化 MIN）
    private static final int NOTI_ID = 10010;
    private static volatile boolean svcUp; // v3.43：服务存活标记（updateNotice 守卫）

    /** P10a：常驻保活（幂等）。App 启动即挂前台服务，进程抬到「可感知级」，
     *  导航+音乐挤内存时 LMK 基本不杀；录制时由 start(n) 切通知文案 */
    public static void startResident(Context c) {
        try {
            Intent i = new Intent(c, SentryService.class).putExtra("n", 0);
            c.startForegroundService(i);
        } catch (Throwable ignore) {
        }
    }

    /** 拉起/刷新前台服务（幂等；n=当前录制路数，仅用于通知文案） */
    public static void start(Context c, int recCount) {
        try {
            Intent i = new Intent(c, SentryService.class).putExtra("n", recCount);
            c.startForegroundService(i); // minSdk 26，直接用 8.0+ API
        } catch (Throwable ignore) {
            // 前台服务启动失败（极端：App 在后台被系统拦）不影响录制本体，
            // 只是失去生命周期保护伞——P4a 实测该 ROM 本就不掐后台相机
        }
    }

    /** 录制路数变化时刷新通知文案（v3.43：服务未运行不再裸发独立通知，防残留） */
    public static void updateNotice(Context c, int recCount) {
        if (!svcUp) {
            return;
        }
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTI_ID, buildNoti(c, recCount));
        } catch (Throwable ignore) {
        }
    }

    public static void stop(Context c) {
        try {
            c.stopService(new Intent(c, SentryService.class));
        } catch (Throwable ignore) {
        }
        try { // v3.43：退出路径兜底撤通知（双通知防御：确保我方 key 必清）
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.cancel(NOTI_ID);
        } catch (Throwable ignore) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int n = intent != null ? intent.getIntExtra("n", 0) : 0;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH_ID, "哨兵录制",
                NotificationManager.IMPORTANCE_LOW)); // v1.98：LOW=状态栏图标常驻，仍无声无横幅
        nm.cancel(NOTI_ID); // v3.43：先撤旧 key 再挂前台通知（同 key 本会合并，防残影）
        Notification noti = buildNoti(this, n);
        try {
            // Android 11 起 FGS 类型需显式声明（与 manifest foregroundServiceType 一致）
            startForeground(NOTI_ID, noti, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } catch (Throwable t) {
            startForeground(NOTI_ID, noti); // 降级：无类型 FGS 仍抬进程优先级
        }
        svcUp = true;
        return START_STICKY; // P10a：被杀后系统重建（intent=null → 常驻态），保活语义闭环
    }

    private static Notification buildNoti(Context c, int recCount) {
        // P10a：n=0 有两种来源（常驻/纯预览），文案合并为常驻语义
        // v3.27：行车记录仪运行时文案按模式区分
        boolean dc = DashcamPage.dcActive;
        return new Notification.Builder(c, CH_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(dc ? "行车记录仪运行中" : "哨兵模式运行中")
                .setContentText(recCount > 0
                        ? (dc ? "录制中 · 分段写入U盘" : "录制中 " + recCount + "/4 路 · 文件写入U盘")
                        : "常驻保活中 · 未录制")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(android.app.PendingIntent.getActivity(c, 0,
                        // v3.24：补 LAUNCHER 语义——裸显式 intent 会污染 task 根，
                        // 之后桌面点击可能触发清栈重建（同 BootReceiver v3.24 修复）
                        new Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)
                                .setClass(c, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                        android.app.PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        svcUp = false;
        try { // v3.43：服务销毁补前台标记清理 + 撤通知（防退出后残留/滑不掉）
            stopForeground(true);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTI_ID);
        } catch (Throwable ignore) {
        }
    }
}
