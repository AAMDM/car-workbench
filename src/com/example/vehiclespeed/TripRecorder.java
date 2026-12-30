package com.example.vehiclespeed;

import android.content.Context;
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
 * v3.134 行车行程记录：采样调度与生命周期（App 进程级，与 Activity 生死无关）。
 *
 * 接入方式与 GearLink / DcPStop 同款：AppCore.init 调用 init()（幂等），
 * 由 SentryService 常驻前台服务撑住进程存活；开机 BootReceiver 拉起 MainActivity
 * 后自动恢复采样与未完成行程。
 *
 * 边界（对应设计方案 R2/R3/R4）：
 *  - 独立 HandlerThread 采样（不占 AppCore.exe 单线程）；行驶 1s / 空闲 2s；
 *    自动记录关闭且无进行中行程时不采样（零 IPC）；
 *  - 只用现有通道 AppCore.bridge.getRawProp 读 4 个属性，不改 AIDL / EngineMain；
 *  - 不订阅事件（订阅只有变化沿，且需改 AppCore.eventCb 分发链）；
 *  - 每 5s + 状态变化写一次 trip_active.json；启动时恢复或收尾。
 */
public final class TripRecorder {

    private static final String LOG = "[行程] ";

    // 车辆属性 ID（PropCatalog：HZ_SPEED_STATUS / HZ_STATE_CHARGE / HZ_GEAR_STATUS / HZ_POWER_MODE）
    // v3.139：车速与 SOC 的类型/单位已由外部真机资料确认——
    //  HZ_SPEED_STATUS(0x2160064D) 为 FLOAT、单位 km/h；
    //  HZ_STATE_CHARGE(0x21600620) 为 FLOAT、单位 %（NetaCarReader 直接按百分比使用）。
    private static final long P_SPEED = 559941197L;
    private static final long P_SOC = 559941152L;
    private static final long P_GEAR = 557844012L;
    private static final long P_POWER = 557844094L;
    // v3.136 数据来源复查：电耗/油耗也全部从车辆属性读取
    private static final long P_ENERGY_KWH = 559941213L;   // HZ_BMS8_STATEOFENERGY 剩余电量 kWh（与首页能量卡同源）
    private static final long P_FUEL_LEVEL = 559941122L;   // HZ_FUEL_LEVEL 油量（增程版；纯电版读不到为 NaN）
    private static final long P_FUEL_CONSUME = 559941221L; // HZ_FUEL_CONSUMPTION_THIS 车机本次油耗
    private static final long INFO_EV_BATTERY_CAPACITY = 291504390L; // 标准 INFO：电池容量 Wh（float）
    private static final long EV_BATTERY_LEVEL = 291504905L;        // 标准：当前剩余电量 Wh（float，交叉校验用）
    private static final long INFO_FUEL_CAPACITY = 291504388L;       // 标准 INFO：油箱容量 mL（float）
    private static final long INFO_RETRY_MS = 600_000L;     // INFO 属性探测重试间隔
    private static final int EXTRA_READ_EVERY = 5;          // 行驶中电量/油耗每 5 个 tick（约 10s）读一次

    // v3.135 采样降频（省电）：行驶 2s（原 1s）/ 空闲 3s（原 2s）/ 驻车下电 4s
    private static final long TICK_RUNNING_MS = 2_000L;
    private static final long TICK_IDLE_MS = 3_000L;
    private static final long TICK_PARK_MS = 4_000L;
    private static final long ODO_REPROBE_MS = 600_000L;

    // 仪表里程候选，按优先级探测；-1=不可用缓存。
    //
    // v3.137 审核修正：移除 HZ_ICU_TRIP(559941266)——小计里程可被用户手动清零，
    // 行车途中清零会让起止差变成错误正值，代码的 raw>0 检查挡不住这种情况。
    //
    // v3.139 依据外部真机资料修正（uni-launcher-neta / NetaCarReader）：
    //  - HZ_BDCS7_ODOMETER(559941211 / 0x2160065B) 在该车机 792 条 VHAL 属性 dump 中
    //    **不存在**，此前作为候选是无效探测，已移除；
    //  - 新增两个已验证后备：HZ_PREM_MILEAGE_TOTLE(559941223 / 0x21600667) 与
    //    标准 PERF_ODOMETER(291504644 / 0x11600204)；
    //  - 单位确认：NetaCarReader 在真机上以 "km" 直接输出 0x21600658（未做任何换算），
    //    并标注 unitVerified=true，故 ODO 原始值即 km。
    private static final long[] ODO_CANDIDATES = {
            559941208L, // HZ_ICU_ODOMETER 仪表总里程（0x21600658，NetaCarReader 主用，单位 km）
            559941223L, // HZ_PREM_MILEAGE_TOTLE 总里程（0x21600667，NetaCarReader 第二后备，单位 km）
            291504644L  // PERF_ODOMETER 标准总里程（0x11600204，NetaCarReader 兜底，单位 km）
    };
    private static final long SNAPSHOT_MS = 5_000L;
    private static final long RESTORE_MAX_GAP_MS = 10 * 60 * 1000L;

    private static volatile boolean started;
    private static Context appCtx;
    private static HandlerThread thread;
    private static Handler handler;
    private static TripEngine engine;
    private static long lastSnapshotMono;
    private static volatile long sOdoProp;      // 0=未探测
    private static volatile long sOdoProbeAt;
    private static volatile int sLastPower = -1;
    private static volatile int sLastGear = -1;
    private static volatile boolean sInfoProbed;
    private static volatile long sInfoProbeAt;
    private static long sTickCount;
    private static final List<TripEngine.Trip> sTrips = new ArrayList<>();

    private TripRecorder() {
    }

    /** 进程级启动（AppCore.init 调用；幂等）。 */
    public static synchronized void init(Context c) {
        if (started) {
            return;
        }
        appCtx = c.getApplicationContext();
        engine = new TripEngine();
        engine.setCapacityKwh(TripStore.effectiveCapacityKwh(appCtx));
        engine.setFuelTankL(TripStore.fuelTankL(appCtx));
        synchronized (sTrips) {
            sTrips.clear();
            sTrips.addAll(TripStore.loadTrips(appCtx));
        }
        restoreActive();
        started = true;
        thread = new HandlerThread("trip-sampler");
        thread.setDaemon(true);
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(sTick, 800L);
        AppCore.log(LOG + "已启动（自动记录=" + (TripStore.autoEnabled(appCtx) ? "开" : "关")
                + "，历史 " + sTrips.size() + " 条）");
    }

    // ---------------- 采样循环 ----------------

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
                h.postDelayed(this, nextDelay());
            }
        }
    };

    private static void tickOnce() {
        if (engine == null || appCtx == null) {
            return;
        }
        boolean auto = TripStore.autoEnabled(appCtx);
        boolean running = engine.isRunning();
        if (!auto && !running) {
            return; // 自动记录关闭且无进行中行程：不采样（零 IPC）
        }
        // v3.137：收尾判定（engine 即将结束行程）时强制补读一次电量/油耗，
        // 否则最后一次读可能是 10s 前的值，起止差有偏差。
        boolean ending = running && engine.isAboutToEnd();
        TripEngine.Sample s = new TripEngine.Sample();
        s.mono = SystemClock.elapsedRealtime();
        s.wall = System.currentTimeMillis();
        IVehicleBridge b = AppCore.bridge;
        sTickCount++;
        if (b != null) {
            probeVehicleInfo(b);
            s.speedKmh = readFloat(b, P_SPEED);
            // 省电（v3.135）：巡航（车速≥5）不必读档位/电源；驻车（空闲且未起步）不必读 SOC/ODO
            boolean slow = Double.isNaN(s.speedKmh) || s.speedKmh < 5.0;
            boolean nearStart = !running && !Double.isNaN(s.speedKmh) && s.speedKmh >= 2.0;
            if (!running || slow) {
                s.gear = readInt(b, P_GEAR);
                s.power = readInt(b, P_POWER);
                if (s.power >= 0) {
                    sLastPower = s.power;
                }
                if (s.gear >= 0) {
                    sLastGear = s.gear;
                }
            }
            if (running || nearStart) {
                s.soc = readFloat(b, P_SOC);
                s.odoRaw = readOdo(b);
                // 电量/油耗：起步瞬间(nearStart)与收尾瞬间(ending)必读，
                // 行驶中每 ~10s 读一次（省 IPC）。v3.137 修正了原实现起止可能漏读的问题。
                if (nearStart || ending || sTickCount % EXTRA_READ_EVERY == 0) {
                    s.energyKwh = readFloat(b, P_ENERGY_KWH);
                    s.fuelLevel = readFloat(b, P_FUEL_LEVEL);
                    s.fuelConsumeThis = readFloat(b, P_FUEL_CONSUME);
                }
            }
        }
        engine.setCapacityKwh(TripStore.effectiveCapacityKwh(appCtx));
        engine.setFuelTankL(TripStore.fuelTankL(appCtx));
        TripEngine.Result r = engine.onSample(s);
        if (r.started) {
            AppCore.log(LOG + "开始记录（车速 " + fmt1(s.speedKmh) + " km/h）");
            snapshotNow();
        }
        if (r.ended) {
            if (r.trip != null) {
                TripStore.append(appCtx, r.trip);
                cacheAdd(r.trip);
                AppCore.log(LOG + "行程结束[" + r.trip.endReason + "]：" + fmt2(r.trip.distanceKm)
                        + " km · " + fmtDur(r.trip.durationMs) + " · 均速 "
                        + fmt1(r.trip.avgSpeedKmh) + " km/h");
            } else {
                AppCore.log(LOG + "行程过短已忽略");
            }
            TripStore.clearActive(appCtx);
            lastSnapshotMono = 0;
        } else if (engine.isRunning()) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastSnapshotMono >= SNAPSHOT_MS) {
                snapshotNow();
            }
        }
    }

    // ---------------- 属性读取 ----------------

    /** 下一次采样间隔：行驶 2s / 驻车下电 4s / 其他空闲 3s */
    private static long nextDelay() {
        if (engine != null && engine.isRunning()) {
            return TICK_RUNNING_MS;
        }
        if (sLastPower == 0 && sLastGear == 1) {
            return TICK_PARK_MS;
        }
        return TICK_IDLE_MS;
    }

    /**
     * 从车辆 INFO 属性读取静态参数（v3.140 修正容量单位误判）：
     *  - INFO_EV_BATTERY_CAPACITY（Wh，float）→ 电池容量 kWh，写入 TripStore，优先于内置默认 40kWh。
     *    v3.140：不再用旧版「[5,1000) 直接当 kWh」的量级猜测（会把 401.7/110 等误判成 401.7/110 kWh，
     *    再被 clamp 到 150/10）——改为严格按 Wh 解析，并用 EV_BATTERY_LEVEL/SOC 比值交叉校验。
     *  - INFO_FUEL_CAPACITY（mL，float）→ 油箱容量 L，用于油量差估算油耗
     * 读不到（车机未实现）时保持用户手填/默认值；10 分钟后再试，不频繁打扰 HAL。
     */
    private static void probeVehicleInfo(IVehicleBridge b) {
        long now = SystemClock.elapsedRealtime();
        if (sInfoProbed && now - sInfoProbeAt < INFO_RETRY_MS) {
            return;
        }
        sInfoProbed = true;
        sInfoProbeAt = now;
        try {
            double capRaw = readFloat(b, INFO_EV_BATTERY_CAPACITY);
            // 交叉校验：EV_BATTERY_LEVEL(Wh) / SOC% → 总容量 Wh（真机 NetaCarReader 验证过比值关系）
            double levelWh = readFloat(b, EV_BATTERY_LEVEL);
            double socNow = readFloat(b, P_SOC);
            double capKwh = TripEngine.parseCapacityKwh(capRaw, levelWh, socNow);
            if (!Double.isNaN(capKwh)) {
                double old = TripStore.vehicleCapacityKwh(appCtx);
                TripStore.setVehicleCapacityKwh(appCtx, capKwh);
                AppCore.log(LOG + "电池容量源：INFO_EV_BATTERY_CAPACITY 原值=" + fmt1(capRaw)
                        + "，EV_BATTERY_LEVEL=" + fmt1(levelWh) + "，SOC=" + fmt1(socNow)
                        + " → 采信 " + fmt1(capKwh) + " kWh"
                        + (Double.isNaN(old) || Math.abs(old - capKwh) > 0.05 ? "" : "（未变）"));
            } else {
                AppCore.log(LOG + "电池容量：INFO 原值=" + fmt1(capRaw)
                        + "（无法判定/不在合理 Wh 区间，已忽略，不再错误 clamp）→ 使用"
                        + ("manual".equals(TripStore.capacitySource(appCtx)) ? "手动值" : "内置默认值"));
            }
            double tankRaw = readFloat(b, INFO_FUEL_CAPACITY);
            if (!Double.isNaN(tankRaw) && tankRaw > 0) {
                // 标准单位 mL；个别车机直接给 L，按量级兼容
                double tankL = tankRaw >= 1000 && tankRaw <= 300000 ? tankRaw / 1000.0
                        : (tankRaw >= 5 && tankRaw < 1000 ? tankRaw : Double.NaN);
                if (!Double.isNaN(tankL)) {
                    TripStore.setFuelTankL(appCtx, tankL);
                    AppCore.log(LOG + "油箱容量源：车机 INFO_FUEL_CAPACITY = "
                            + fmt1(tankRaw) + " → " + fmt1(tankL) + " L");
                }
            }
        } catch (Throwable t) {
            AppCore.log(LOG + "INFO 属性探测失败: " + t.getMessage());
        }
    }

    /**
     * 读仪表 ODO 里程（原始值，单位由 TripEngine 与积分里程交叉校验后确定）。
     * 首次探测候选属性并缓存；全部不可用时 10 分钟内不再重复探测。
     */
    private static double readOdo(IVehicleBridge b) {
        long now = SystemClock.elapsedRealtime();
        long p = sOdoProp;
        if (p == 0 || (p < 0 && now - sOdoProbeAt > ODO_REPROBE_MS)) {
            p = -1;
            for (long cand : ODO_CANDIDATES) {
                double v = readFloat(b, cand);
                if (!Double.isNaN(v) && v > 0) {
                    p = cand;
                    break;
                }
            }
            sOdoProp = p;
            sOdoProbeAt = now;
            if (p > 0) {
                AppCore.log(LOG + "里程源：仪表 ODO 属性 " + p + " 可用（单位 km，优先于车速积分）");
            }
        }
        if (p <= 0) {
            return Double.NaN;
        }
        double v = readFloat(b, p);
        return (!Double.isNaN(v) && v > 0) ? v : Double.NaN;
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

    // ---------------- 现场快照 / 崩溃恢复 ----------------

    private static void snapshotNow() {
        try {
            TripEngine.Trip t = engine.currentSnapshot();
            if (t == null) {
                return;
            }
            TripStore.saveActive(appCtx, t, engine.lastSampleWall());
            lastSnapshotMono = SystemClock.elapsedRealtime();
        } catch (Throwable ignore) {
        }
    }

    private static void restoreActive() {
        try {
            JSONObject o = TripStore.loadActive(appCtx);
            if (o == null) {
                return;
            }
            TripEngine.Trip t = TripStore.fromJson(o);
            long lastWall = o.optLong("lastWall", t.endWall);
            long nowWall = System.currentTimeMillis();
            long gap = nowWall - lastWall;
            if (gap >= -60_000L && gap <= RESTORE_MAX_GAP_MS) {
                long lastMono = SystemClock.elapsedRealtime() - Math.max(0L, gap);
                engine.restore(t, lastMono, lastWall);
                AppCore.log(LOG + "恢复未完成行程（已 " + fmt2(t.distanceKm) + " km）");
            } else {
                TripEngine.Trip done = TripEngine.staleFinalize(t, lastWall);
                if (done != null) {
                    TripStore.append(appCtx, done);
                    cacheAdd(done);
                    AppCore.log(LOG + "上次中断的行程已收尾：" + fmt2(done.distanceKm) + " km");
                }
                TripStore.clearActive(appCtx);
            }
        } catch (Throwable t) {
            AppCore.log(LOG + "恢复现场失败: " + t.getMessage());
        }
    }

    // ---------------- 对外接口（TripPage 调用） ----------------

    public static boolean isRunning() {
        return engine != null && engine.isRunning();
    }

    /** 当前进行中行程的快照（含实时派生统计），未在记录时返回 null。 */
    public static TripEngine.Trip currentTrip() {
        return engine == null ? null : engine.currentSnapshot();
    }

    /** 历史行程副本（内存缓存，最新在前）。 */
    public static List<TripEngine.Trip> tripsSnapshot() {
        synchronized (sTrips) {
            return new ArrayList<>(sTrips);
        }
    }

    public static void setAutoEnabled(Context c, boolean on) {
        TripStore.setAutoEnabled(c, on);
        AppCore.log(LOG + "自动记录已" + (on ? "开启" : "关闭"));
        if (!on) {
            // 关闭自动记录时把进行中的行程结束并保存
            final Handler h = handler;
            if (h != null) {
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        doForceEnd();
                    }
                });
            }
        }
    }

    /** 手动结束当前行程（切到采样线程串行执行，避免与 tick 并发）。 */
    public static void forceEnd(Context c) {
        final Handler h = handler;
        if (h != null) {
            h.post(new Runnable() {
                @Override
                public void run() {
                    doForceEnd();
                }
            });
        }
    }

    private static void doForceEnd() {
        if (engine == null || appCtx == null || !engine.isRunning()) {
            return;
        }
        long nowMono = SystemClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();
        TripEngine.Trip t = engine.forceEnd(nowMono, nowWall);
        if (t != null) {
            TripStore.append(appCtx, t);
            cacheAdd(t);
            AppCore.log(LOG + "行程结束[" + t.endReason + "]：" + fmt2(t.distanceKm)
                    + " km · " + fmtDur(t.durationMs));
        } else {
            AppCore.log(LOG + "行程过短已忽略");
        }
        TripStore.clearActive(appCtx);
        lastSnapshotMono = 0;
    }

    public static void deleteTrip(Context c, long startWall) {
        TripStore.delete(c.getApplicationContext(), startWall);
        synchronized (sTrips) {
            for (int i = sTrips.size() - 1; i >= 0; i--) {
                if (sTrips.get(i).startWall == startWall) {
                    sTrips.remove(i);
                    break;
                }
            }
        }
    }

    public static void clearTrips(Context c) {
        TripStore.clearTrips(c.getApplicationContext());
        synchronized (sTrips) {
            sTrips.clear();
        }
    }

    public static void setCapacityKwh(Context c, double v) {
        double cv = TripStore.clampCap(v);
        TripStore.setCapacityKwh(c, cv);
        if (engine != null) {
            engine.setCapacityKwh(TripStore.effectiveCapacityKwh(c));
        }
        AppCore.log(LOG + "电池容量手动设为 " + cv + " kWh（覆盖车机读取值）");
    }

    /** 清除手动覆盖，恢复使用车机读取的容量（无车机值则回退默认）。 */
    public static void clearManualCapacity(Context c) {
        TripStore.clearManualCap(c);
        if (engine != null) {
            engine.setCapacityKwh(TripStore.effectiveCapacityKwh(c));
        }
        AppCore.log(LOG + "电池容量恢复自动：来源=" + TripStore.capacitySource(c));
    }

    // ---------------- 工具 ----------------

    private static void cacheAdd(TripEngine.Trip t) {
        if (t == null) {
            return;
        }
        synchronized (sTrips) {
            sTrips.add(t);
            Collections.sort(sTrips, (x, y) -> Long.compare(y.startWall, x.startWall));
            while (sTrips.size() > TripStore.MAX_TRIPS) {
                sTrips.remove(sTrips.size() - 1);
            }
        }
    }

    private static String fmt1(double v) {
        return Double.isNaN(v) ? "—" : String.format(Locale.US, "%.1f", v);
    }

    private static String fmt2(double v) {
        return Double.isNaN(v) ? "—" : String.format(Locale.US, "%.2f", v);
    }

    private static String fmtDur(long ms) {
        long sec = Math.max(0L, ms / 1000);
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) {
            return h + "小时" + m + "分";
        }
        if (m > 0) {
            return m + "分" + (s < 10 ? "0" : "") + s + "秒";
        }
        return s + "秒";
    }
}
