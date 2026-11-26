package com.example.vehiclespeed;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.function.Consumer;

/**
 * P7.5b：振动检测（原生加速度计 @50Hz，逐轴向量重力跟踪）。
 *
 * 幅值：向量差的模（v2.23 修正——标量基线对切向振动是二阶小量）。
 * 基线：逐轴慢速低通，时间常数 GRAV_TAU_MS 按实际 dt 换算系数（与采样率解耦）。
 *
 * 单通道判定（v2.29 删除 A 通道：直通线 0.03 低于一切档位阈值，A 永远不可达）：
 *   直通：连续 PEAK_STREAK 次采样超线即事件（单点毛刺免疫），10s 冷却防刷。
 *   v2.49：双特征判决——幅值超档位阈值 **或** jerk 超 jerk 阈值（低0.5/中0.25/高0.11，
 *   实测底噪0.08/拍门0.12不触发、关门1.13/晃车1.21稳过），事件通道标注 ACC/JERK。
 *
 * 看门狗：50Hz 下 2s 无回调或注册后 3s 零回调 → 重注册一次；再失败放弃本次会话。
 * 档位（直通线跟随）：setSens(0低0.08/1中0.05/2高0.03)；3=关闭由调用方不建实例实现。
 */
public final class VibrationSensor implements SensorEventListener {

    public interface Listener {
        /** ~10Hz：100ms 窗口峰值幅值 + jerk 峰值 m/s³（v2.47 观测通道，主线程） */
        void onSample(float amp, float jerk);

        /** 振动事件（主线程）：ch="ACC"/"JERK"，score=触发通道的峰值（m/s² 或 m/s³），
         *  other=对侧通道当时窗口峰值（v2.50 诊断：ACC 事件带 jerk 值，JERK 事件带幅值） */
        void onEvent(String ch, float score, float other, long ts);
    }

    // 档位阈值（v2.25 标定：底噪 0.01 / 关门 0.1 / 晃车 0.18）
    public static final float TH_LOW = 0.07f;    // v2.30：全档 -0.01
    public static final float TH_MID = 0.04f;
    public static final float TH_HIGH = 0.02f;
    public static final float[] TH_BY_LEVEL = {TH_LOW, TH_MID, TH_HIGH};

    // jerk 阈值（v2.48 实测标定：底噪 0.08 / 拍门 0.12 / 关门 1.13 / 晃车 1.21）
    public static final float JTH_LOW = 0.5f;
    public static final float JTH_MID = 0.25f;
    public static final float JTH_HIGH = 0.11f;
    public static final float[] JTH_BY_LEVEL = {JTH_LOW, JTH_MID, JTH_HIGH};

    private static final int PEAK_STREAK = 2;    // 默认连续 2 采样超直通线（防单点毛刺）
    private static final long COOLDOWN_MS = 10_000;
    private static final long UI_MS = 100;       // UI/波形节流
    private static final float GRAV_TAU_MS = 113f; // 重力基线时间常数（v2.27）
    private static final int RATE_US = 5000;       // v2.30：200Hz（抓快尖峰）
    private static final long WD_SILENT_MS = 2000; // 看门狗：曾经有数据后静默阈值
    private static final long WD_FIRST_MS = 3000;  // 看门狗：注册后零回调判定
    private static final long WD_TICK_MS = 1000;   // 看门狗巡检周期

    private final SensorManager sm;
    private final Sensor sensor;
    private final Listener cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Consumer<String> logFn;

    private long lastEvent;
    private long lastUi;
    private float winMax;
    private volatile boolean running;
    private float peakTh = TH_MID;   // 幅值直通线（跟随灵敏度档位）
    private float jerkTh = JTH_MID;  // jerk 直通线（v2.49）
    private int peakStreakNeed = PEAK_STREAK; // 触发所需连续采样数（高档=1）
    private int peakStreak;          // 连续超直通线计数
    private float gx, gy, gz;        // 逐轴重力基线
    private boolean gravSet;
    private long lastNs;
    private float pdx, pdy, pdz;     // 上一采样线性加速度矢量（jerk 用）
    private boolean dSet;            // 上一采样是否有效
    private float winMaxJ;           // 100ms 窗口 jerk 峰值

    // 看门狗状态
    private long firstCbAt;          // start() 时刻（elapsedRealtime）
    private long lastCbNs;           // 最近一次回调
    private boolean everData;        // 是否收到过数据
    private boolean reRegistered;    // 自愈只有一次机会
    private boolean failed;          // 放弃标志
    private final Runnable wdTick = new Runnable() {
        @Override
        public void run() {
            if (!running || failed) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            boolean dead = everData
                    ? (now - lastCbNs > WD_SILENT_MS)
                    : (now - firstCbAt > WD_FIRST_MS);
            if (dead) {
                if (!reRegistered) {
                    reRegistered = true;
                    notifyLog("⚠ 振动传感器无数据流，尝试重新注册…");
                    try {
                        sm.unregisterListener(VibrationSensor.this);
                        sm.registerListener(VibrationSensor.this, sensor, RATE_US);
                    } catch (Throwable t) {
                        giveUp("重注册失败: " + t.getMessage());
                        return;
                    }
                } else {
                    giveUp("重注册后仍无数据，本次会话放弃振动检测");
                    return;
                }
            }
            main.postDelayed(this, WD_TICK_MS);
        }
    };

    public VibrationSensor(Context ctx, Listener cb) {
        this.sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        this.sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        this.cb = cb;
    }

    /** 生产日志通道（数据流状态/看门狗/放弃原因） */
    public void setLogger(Consumer<String> fn) {
        this.logFn = fn;
    }

    /** 档位：0=低 1=中 2=高（3=关闭由调用方不建实例实现）；
     *  直通线跟随档位；高档单采样直通（v2.30 提灵敏），低/中档保持 2 采样防毛刺 */
    public void setSens(int level) {
        int i = Math.max(0, Math.min(2, level));
        peakTh = TH_BY_LEVEL[i];
        jerkTh = JTH_BY_LEVEL[i];
        peakStreakNeed = (i == 2) ? 1 : PEAK_STREAK;
    }

    public boolean available() {
        return sensor != null;
    }

    public void start() {
        if (running || sensor == null) {
            return;
        }
        running = true;
        peakStreak = 0;
        lastEvent = 0;
        lastUi = 0;
        winMax = 0;
        gravSet = false;
        lastNs = 0;
        dSet = false;
        winMaxJ = 0;
        everData = false;
        reRegistered = false;
        failed = false;
        firstCbAt = SystemClock.elapsedRealtime();
        try {
            sm.registerListener(this, sensor, RATE_US);
        } catch (Throwable t) {
            running = false;
            notifyLog("振动传感器注册失败: " + t.getMessage());
            return;
        }
        main.postDelayed(wdTick, WD_TICK_MS);
    }

    public void stop() {
        running = false;
        main.removeCallbacks(wdTick);
        try {
            sm.unregisterListener(this);
        } catch (Throwable ignore) {
        }
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isFailed() {
        return failed;
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (!running) {
            return;
        }
        lastCbNs = SystemClock.elapsedRealtime();
        if (!everData) {
            everData = true;
            notifyLog("振动传感器数据流正常（ACC线 " + peakTh + " / JERK线 " + jerkTh + "）");
        }
        float ax = e.values[0], ay = e.values[1], az = e.values[2];
        float dtMs = -1f;
        // 逐轴慢速低通跟踪重力矢量（坡度/姿态慢变跟得上，几十 ms 尖峰吸收有限）
        float k;
        if (!gravSet) {
            gx = ax;
            gy = ay;
            gz = az;
            gravSet = true;
            lastNs = e.timestamp;
            k = 0;
        } else {
            dtMs = (e.timestamp - lastNs) / 1_000_000f;
            lastNs = e.timestamp;
            k = Math.min(1f, dtMs / GRAV_TAU_MS);
        }
        gx += k * (ax - gx);
        gy += k * (ay - gy);
        gz += k * (az - gz);
        float dx = ax - gx, dy = ay - gy, dz = az - gz;
        // jerk：线性加速度矢量差 / dt（尖锐瞬态 jerk 大、低频晃动 jerk 小，v2.47 观测通道）
        float jerk = 0;
        if (dSet && dtMs > 0.5f) {
            float inv = 1000f / dtMs;
            float jx = (dx - pdx) * inv, jy = (dy - pdy) * inv, jz = (dz - pdz) * inv;
            jerk = (float) Math.sqrt(jx * jx + jy * jy + jz * jz);
        }
        pdx = dx;
        pdy = dy;
        pdz = dz;
        dSet = true;
        float amp = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        long now = SystemClock.uptimeMillis();

        // ---- 直通通道：连续 N 采样超线（幅值或 jerk 任一，v2.49） ----
        boolean fired = false;
        if (amp > peakTh || jerk > jerkTh) {
            peakStreak++;
            if (peakStreak >= peakStreakNeed && now - lastEvent > COOLDOWN_MS) {
                lastEvent = now;
                fired = true;
                final String ch = (amp > peakTh) ? "ACC" : "JERK";
                final float sc = (amp > peakTh)
                        ? Math.max(winMax, amp) : Math.max(winMaxJ, jerk);
                // v2.50 诊断：对侧通道窗口峰值（被冷却/未过线的一方，量化"差多少"）
                final float other = (amp > peakTh)
                        ? Math.max(winMaxJ, jerk) : Math.max(winMax, amp);
                winMax = 0;
                winMaxJ = 0;
                main.post(() -> {
                    if (running && cb != null) {
                        cb.onEvent(ch, sc, other, now);
                    }
                });
            }
        } else {
            peakStreak = 0;
        }

        // UI/波形节流（100ms 窗口峰值，脉冲不丢；事件帧直接清零防重复计入）
        winMaxJ = Math.max(winMaxJ, jerk);
        if (now - lastUi >= UI_MS || fired) {
            lastUi = now;
            final float out = Math.max(winMax, amp);
            winMax = 0;
            final float outJ = winMaxJ;
            winMaxJ = 0;
            main.post(() -> {
                if (running && cb != null) {
                    cb.onSample(out, outJ);
                }
            });
        } else {
            winMax = Math.max(winMax, amp);
        }
    }

    private void giveUp(String why) {
        failed = true;
        running = false;
        main.removeCallbacks(wdTick);
        try {
            sm.unregisterListener(this);
        } catch (Throwable ignore) {
        }
        notifyLog("✗ " + why);
    }

    private void notifyLog(String msg) {
        Consumer<String> f = logFn;
        if (f != null) {
            try {
                f.accept(msg);
            } catch (Throwable ignore) {
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
