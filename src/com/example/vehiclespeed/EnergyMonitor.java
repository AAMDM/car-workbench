package com.example.vehiclespeed;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * v3.135 能量流异常监测：独立采样线程 + 告警（进程级，与 Activity 生死无关）。
 *
 * 接入方式与 TripRecorder 同款：AppCore.init() 调 init()（幂等）。
 *  - 采样：独立 HandlerThread("energy-guard")，常态 3s；检测到充电中 2s（跳变更密）。
 *    只读 SOC + 车速两个现有属性（getRawProp），不改 AIDL/引擎/工作流；
 *  - 判定：委托 EnergyGuard（纯 Java，可单测）；
 *  - 告警：写 energy_events.json + App 日志 + 系统通知（高优先级，点通知进 App）；
 *  - 关闭监测开关后零采样（零 IPC）。
 */
public final class EnergyMonitor {

    private static final String LOG = "[能量] ";
    private static final long P_SOC = 559941152L;   // HZ_STATE_CHARGE
    private static final long P_SPEED = 559941197L; // HZ_SPEED_STATUS
    private static final long P_CHARGE_STATE = 557843992L; // HZ_CHARGE_STATE 车机充电状态（v3.136）
    private static final long TICK_MS = 3_000L;
    private static final long TICK_CHARGING_MS = 2_000L;

    private static final String CH_ID = "energy_alert";
    private static final int NOTI_ID = 0x454E; // "EN"

    private static volatile boolean started;
    private static Context appCtx;
    private static HandlerThread thread;
    private static Handler handler;
    private static EnergyGuard guard;
    private static volatile long lastSampleWall;
    private static volatile double lastSoc = Double.NaN;
    private static volatile int lastChargeState = -1; // 车机 HZ_CHARGE_STATE 原值（-1=未读到）
    private static final List<EnergyGuard.Event> sEvents = new ArrayList<>();

    private EnergyMonitor() {
    }

    public static synchronized void init(Context c) {
        if (started) {
            return;
        }
        appCtx = c.getApplicationContext();
        guard = new EnergyGuard();
        synchronized (sEvents) {
            sEvents.clear();
            sEvents.addAll(EnergyStore.load(appCtx));
        }
        ensureChannel(appCtx);
        started = true;
        thread = new HandlerThread("energy-guard");
        thread.setDaemon(true);
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(sTick, 1500L);
        AppCore.log(LOG + "已启动（监测=" + (EnergyStore.enabled(appCtx) ? "开" : "关")
                + "，历史事件 " + sEvents.size() + " 条）");
    }

    private static final Runnable sTick = new Runnable() {
        @Override
        public void run() {
            try {
                tickOnce();
            } catch (Throwable t) {
                AppCore.log(LOG + "采样异常: " + t.getMessage());
            }
            final Handler h = handler;
            if (h != null) {
                // v3.137：采样频率仅由 SOC 趋势推断的充电态决定（不再受未验证枚举影响）
                long next = (guard != null && guard.charging()) ? TICK_CHARGING_MS : TICK_MS;
                h.postDelayed(this, next);
            }
        }
    };

    private static void tickOnce() {
        if (appCtx == null || guard == null) {
            return;
        }
        if (!EnergyStore.enabled(appCtx)) {
            return; // 监测关闭：零采样
        }
        IVehicleBridge b = AppCore.bridge;
        if (b == null) {
            return;
        }
        EnergyGuard.Sample s = new EnergyGuard.Sample();
        s.mono = SystemClock.elapsedRealtime();
        s.wall = System.currentTimeMillis();
        s.soc = readFloat(b, P_SOC);
        s.speedKmh = readFloat(b, P_SPEED);
        // v3.137：HZ_CHARGE_STATE 枚举语义无文档依据，仅作佐证（不再驱动采样频率与场景判定）
        int cs = readInt(b, P_CHARGE_STATE);
        s.chargeState = cs;
        if (cs != lastChargeState) {
            lastChargeState = cs;
            AppCore.log(LOG + "车机 HZ_CHARGE_STATE 原值=" + cs
                    + "（枚举语义未验证，仅作佐证；场景判定以 SOC 趋势为主）");
        }
        if (guard.chargeStateConflict(cs)) {
            AppCore.log(LOG + "注意：车机充电状态(" + cs + ")与 SOC 趋势推断("
                    + (guard.charging() ? "充电中" : "未充电") + ")分歧，请核对枚举语义");
        }
        lastSampleWall = s.wall;
        if (!Double.isNaN(s.soc)) {
            lastSoc = s.soc;
        }
        EnergyGuard.Event ev = guard.onSample(s);
        if (ev != null) {
            onEvent(ev);
        }
    }

    private static void onEvent(EnergyGuard.Event ev) {
        EnergyStore.append(appCtx, ev);
        synchronized (sEvents) {
            sEvents.add(ev);
            while (sEvents.size() > EnergyStore.MAX_EVENTS) {
                sEvents.remove(0);
            }
        }
        String msg = ev.label + " " + String.format(Locale.US, "%.0f%% → %.0f%%", ev.socFrom, ev.socTo)
                + String.format(Locale.US, "（%+.1f%% / %.1fs，%.2f%%/s）",
                ev.deltaPct, ev.windowMs / 1000.0, ev.ratePctPerSec);
        if (ev.suppressedBefore > 0) {
            msg += "（此前 " + ev.suppressedBefore + " 次同类跳变在冷却期内未重复告警）";
        }
        AppCore.log(LOG + "异常 " + msg + " [" + ev.context + "]"
                + (ev.chargeStateConflict ? " · 车机充电状态分歧(原值=" + ev.chargeStateRaw + ")" : ""));
        notifyAlert(msg, ev);
    }

    // ---------------- 告警通知 ----------------

    private static void ensureChannel(Context c) {
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(CH_ID, "能量异常告警",
                        NotificationManager.IMPORTANCE_HIGH));
            }
        } catch (Throwable ignore) {
        }
    }

    private static void notifyAlert(String msg, EnergyGuard.Event ev) {
        try {
            Context c = appCtx;
            if (c == null) {
                return;
            }
            ensureChannel(c);
            Intent it = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClass(c, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            PendingIntent pi = PendingIntent.getActivity(c, 0, it,
                    PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c, CH_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("动力电池 SOC 异常跳变")
                    .setContentText(msg)
                    .setStyle(new Notification.BigTextStyle().bigText(msg
                            + "\n场景：" + ev.context
                            + "\n可能为 BMS 校准/虚电跳变或电池异常，请留意后续续航表现。"))
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build();
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTI_ID, n);
            }
        } catch (Throwable ignore) {
        }
    }

    public static void dismissNotification(Context c) {
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTI_ID);
            }
        } catch (Throwable ignore) {
        }
    }

    // ---------------- 对外接口（EnergyPage 调用） ----------------

    public static List<EnergyGuard.Event> eventsSnapshot() {
        synchronized (sEvents) {
            List<EnergyGuard.Event> copy = new ArrayList<>(sEvents);
            Collections.reverse(copy); // 最新在前
            return copy;
        }
    }

    public static void clearEvents(Context c) {
        EnergyStore.clear(c.getApplicationContext());
        synchronized (sEvents) {
            sEvents.clear();
        }
    }

    public static void setEnabled(Context c, boolean on) {
        EnergyStore.setEnabled(c, on);
        AppCore.log(LOG + "监测已" + (on ? "开启" : "关闭"));
        if (!on) {
            final Handler h = handler;
            if (h != null) {
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (guard != null) {
                            guard.reset();
                        }
                        lastSoc = Double.NaN;
                    }
                });
            }
        }
    }

    public static boolean isCharging() {
        return guard != null && guard.charging();
    }

    public static double currentSoc() {
        return guard != null && !Double.isNaN(guard.lastSoc()) ? guard.lastSoc() : lastSoc;
    }

    public static long lastSampleWall() {
        return lastSampleWall;
    }

    /** 最近一次读到的车机充电状态原值（-1=未读到）。 */
    public static int lastChargeState() {
        return lastChargeState;
    }

    // ---------------- 属性读取 ----------------

    private static int readInt(IVehicleBridge b, long prop) {
        try {
            JSONObject o = new JSONObject(b.getRawProp(prop, 0));
            JSONArray i = o.optJSONArray("int32Values");
            if (i != null && i.length() > 0) {
                return i.optInt(0, -1);
            }
            JSONArray f = o.optJSONArray("floatValues");
            if (f != null && f.length() > 0) {
                return (int) Math.round(f.optDouble(0, -1));
            }
        } catch (Throwable ignore) {
        }
        return -1;
    }

    private static double readFloat(IVehicleBridge b, long prop) {
        try {
            JSONObject o = new JSONObject(b.getRawProp(prop, 0));
            JSONArray f = o.optJSONArray("floatValues");
            if (f != null && f.length() > 0) {
                return f.optDouble(0, Double.NaN);
            }
            JSONArray i = o.optJSONArray("int32Values");
            if (i != null && i.length() > 0) {
                return i.optInt(0, Integer.MIN_VALUE);
            }
        } catch (Throwable ignore) {
        }
        return Double.NaN;
    }
}
