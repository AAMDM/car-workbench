package com.example.vehiclespeed;

/**
 * v3.134 行车行程记录：状态机与积分算法（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 输入：采样点（单调时钟 mono / 墙钟 wall / 车速 km/h / SOC % / 档位 / 电源模式）。
 * 输出：起程/结束事件 + 行程账本（里程/时长/速度/SOC/电耗）。
 *
 * 边界（对应设计方案 R1/R2）：
 *  - 起步：车速 ≥ START_SPEED_KMH 连续 START_TICKS 个采样点，且档位≠P、电源≠OFF；
 *  - 结束：P 档持续 END_P_MS / 电源 OFF 持续 END_OFF_MS / 车速<小于行驶下限持续 END_IDLE_MS /
 *          连续 NO_DATA_END_MS 无有效车速 / 手动结束；
 *  - 里程：梯形积分 (v_prev + v_cur)/2 × dt；dt 用单调时钟，夹到 ≤ DT_CLAMP_MS；
 *  - 采样间隔 > GAP_SKIP_MS 视为断流：该段不积分、不计时、重置上一速度；
 *  - 最短行程过滤：duration < MIN_TRIP_MS 且 distance < MIN_TRIP_KM 则丢弃。
 */
public final class TripEngine {

    public static final int IDLE = 0;
    public static final int RUNNING = 1;

    // ---- 可审阅/可测试阈值（与设计方案定稿一致） ----
    public static final double START_SPEED_KMH = 3.0;      // 起步阈值
    public static final long START_HOLD_MS = 2_000L;       // 满足起步条件持续 2s 才起程（防抖，按时间不按 tick 数）
    public static final double MOVING_SPEED_KMH = 1.0;     // 计入「行驶时长」的下限
    public static final long END_P_MS = 5_000L;            // P 档持续 5s → 结束
    public static final long END_IDLE_MS = 180_000L;       // 静止 3 分钟 → 结束（等红灯不截断）
    public static final long END_OFF_MS = 30_000L;         // 电源 OFF 持续 30s → 结束
    public static final long NO_DATA_END_MS = 300_000L;    // 5 分钟无有效车速 → 自动收尾
    public static final long GAP_SKIP_MS = 30_000L;        // 采样间隔 >30s 视为断流
    public static final long DT_CLAMP_MS = 5_000L;         // 单次积分时长上限
    public static final double MAX_VALID_SPEED_KMH = 250.0; // 脏数据上限
    public static final double MIN_TRIP_KM = 0.02;         // 最短有效里程
    public static final long MIN_TRIP_MS = 30_000L;        // 最短有效时长
    public static final long RESTART_LOCK_MS = 5_000L;     // 结束后的起程锁定（防抖）
    public static final double MIN_ODO_CHECK_KM = 0.1;     // ODO 校验最小里程（过短不做单位判定）
    /** v3.137：ODO 里程必须落在积分里程的 [0.8, 1.25] 倍内才采信，否则回退积分 */
    public static final double ODO_RATIO_MIN = 0.8;
    public static final double ODO_RATIO_MAX = 1.25;

    // v3.140：电池容量解析。标准 VHAL INFO_EV_BATTERY_CAPACITY 单位为 Wh。
    // 哪吒 L 电池约 40kWh；合理 kWh 区间 [10,150] → Wh 区间 [10000,150000]。
    public static final double CAP_MIN_KWH = 10.0;
    public static final double CAP_MAX_KWH = 150.0;
    public static final double CAP_WH_MIN = CAP_MIN_KWH * 1000.0;
    public static final double CAP_WH_MAX = CAP_MAX_KWH * 1000.0;

    /** 一条行程账本。JSON 序列化在 TripStore（保持本类零依赖）。 */
    public static final class Trip {
        public long startWall, endWall;      // 起止时间（墙钟 ms）
        public long durationMs, movingMs;    // 总时长 / 行驶时长（单调时钟累计）
        public double distanceKm;            // 里程（速度积分，估算）
        public double maxSpeedKmh;           // 最高车速
        public double socStart = Double.NaN, socEnd = Double.NaN; // SOC 起止 %
        public double capacityKwh;           // 计算电耗时采用的电池容量
        public String endReason = "";        // 结束原因
        public double odoStart = Double.NaN, odoEnd = Double.NaN; // 仪表里程读数（v3.139 起单位确认为 km）
        public String distanceSource = "integral"; // 里程来源：odo=仪表里程 / integral=车速积分
        // ---- 下列均来自车辆属性（v3.136 复查后补全） ----
        public double energyStartKwh = Double.NaN, energyEndKwh = Double.NaN; // HZ_BMS8_STATEOFENERGY 剩余电量 kWh
        public String energySource = "soc"; // bms=车机剩余电量差 / soc=SOC×容量估算
        public double fuelLevelStart = Double.NaN, fuelLevelEnd = Double.NaN; // HZ_FUEL_LEVEL 车机油量原值
        public double fuelConsumeThis = Double.NaN; // HZ_FUEL_CONSUMPTION_THIS 车机本次油耗原值
        public double fuelLPer100km = Double.NaN;   // 本次油耗 L/100km（车机值或油量差×油箱容量）
        public String fuelSource = "";              // car=车机本次油耗 / level=油量差估算 / ""=不可用
        public double fuelTankL = Double.NaN;       // INFO_FUEL_CAPACITY 油箱容量 L

        // ---- 派生字段（finalizeDerived 计算，便于展示/排序） ----
        public double avgSpeedKmh;           // 全程均速 = 里程/总时长
        public double movingAvgKmh;          // 行驶均速 = 里程/行驶时长
        public double energyKwh = Double.NaN;     // 电耗 kWh（估算）
        public double kwhPer100km = Double.NaN;   // 百公里电耗

        /** 计算派生统计（幂等；不会改 startWall/endWall 之外的时间字段） */
        public void finalizeDerived() {
            double hours = durationMs / 3_600_000.0;
            avgSpeedKmh = hours > 0 ? distanceKm / hours : 0;
            double mh = movingMs / 3_600_000.0;
            movingAvgKmh = mh > 0 ? distanceKm / mh : 0;
            // 电耗优先取车机剩余电量（HZ_BMS8_STATEOFENERGY）起止差；无该属性时回退 SOC×容量
            energyKwh = Double.NaN;
            kwhPer100km = Double.NaN;
            boolean fromBms = false;
            double cap = capacityKwh > 0 ? capacityKwh : 40.0;
            if (!Double.isNaN(energyStartKwh) && !Double.isNaN(energyEndKwh) && energyStartKwh > 0) {
                double usedBms = energyStartKwh - energyEndKwh;
                if (usedBms > -cap * 0.1 && usedBms < cap * 2.5) {
                    // v3.137：保留符号（净回充为负），不再 Math.max(0,..) 压成 0，
                    // 否则下坡回收/边充边走的信息会丢失。
                    energyKwh = usedBms;
                    energySource = "bms";
                    fromBms = true;
                }
            }
            if (!fromBms && !Double.isNaN(socStart) && !Double.isNaN(socEnd) && capacityKwh > 0) {
                // v3.137：同上，保留符号
                energyKwh = (socStart - socEnd) / 100.0 * capacityKwh;
                energySource = "soc";
            }
            if (!Double.isNaN(energyKwh) && distanceKm > 0.001) {
                kwhPer100km = energyKwh / distanceKm * 100.0;
            }
            // 油耗：优先车机「本次油耗」属性；否则用车机油量差 × 车机油箱容量估算
            fuelLPer100km = Double.NaN;
            fuelSource = "";
            if (!Double.isNaN(fuelConsumeThis) && fuelConsumeThis > 0 && fuelConsumeThis < 100) {
                fuelLPer100km = fuelConsumeThis;
                fuelSource = "car";
            } else if (!Double.isNaN(fuelLevelStart) && !Double.isNaN(fuelLevelEnd)
                    && fuelLevelEnd < fuelLevelStart && fuelLevelStart <= 100
                    && distanceKm >= 0.2 && fuelTankL > 0) {
                double usedL = (fuelLevelStart - fuelLevelEnd) / 100.0 * fuelTankL;
                if (usedL > 0 && usedL <= fuelTankL) {
                    fuelLPer100km = usedL / distanceKm * 100.0;
                    fuelSource = "level";
                }
            }
        }

        public Trip copy() {
            Trip c = new Trip();
            c.startWall = startWall;
            c.endWall = endWall;
            c.durationMs = durationMs;
            c.movingMs = movingMs;
            c.distanceKm = distanceKm;
            c.maxSpeedKmh = maxSpeedKmh;
            c.socStart = socStart;
            c.socEnd = socEnd;
            c.capacityKwh = capacityKwh;
            c.endReason = endReason;
            c.odoStart = odoStart;
            c.odoEnd = odoEnd;
            c.distanceSource = distanceSource;
            c.avgSpeedKmh = avgSpeedKmh;
            c.movingAvgKmh = movingAvgKmh;
            c.energyKwh = energyKwh;
            c.kwhPer100km = kwhPer100km;
            return c;
        }
    }

    /** 一个采样点（由 TripRecorder 从车辆属性读取后填充；NaN/-1 表示无效/未知）。 */
    public static final class Sample {
        public long mono;           // SystemClock.elapsedRealtime()
        public long wall;           // System.currentTimeMillis()
        public double speedKmh = Double.NaN;
        public double soc = Double.NaN;
        public double odoRaw = Double.NaN; // 仪表里程读数（v3.139 起单位确认为 km，NaN=不可用）
        public double energyKwh = Double.NaN; // HZ_BMS8_STATEOFENERGY 剩余电量 kWh（车机）
        public double fuelLevel = Double.NaN; // HZ_FUEL_LEVEL 车机油量原值
        public double fuelConsumeThis = Double.NaN; // HZ_FUEL_CONSUMPTION_THIS 车机本次油耗
        public int gear = -1;       // 1=P 2=R 3=N 4=D 5=S；-1=未知
        public int power = -1;      // 0=OFF 1=ACC 2=ON 3=CRANK；-1=未知
    }

    /** onSample 的返回事件。 */
    public static final class Result {
        public boolean started;
        public boolean ended;
        public Trip trip;           // ended 且行程有效时非空；过短被丢弃时为 null
    }

    // ---- 状态 ----
    private int state = IDLE;
    private Trip trip;
    private double prevSpeedKmh = Double.NaN;
    private long lastMono;
    private long lastWall;
    private long lastValidMono;
    private long lastValidWall;
    private int startStreak;   // 兼容保留（v3.135 起起步判定改用 movingSince 时间窗）
    private long movingSince = -1;
    private long pSince = -1;
    private long idleSince = -1;
    private long offSince = -1;
    private long restartLockUntil;
    private double capacityKwh = 40.0;
    private double fuelTankL = Double.NaN; // 车机 INFO_FUEL_CAPACITY 油箱容量 L

    public synchronized int state() {
        return state;
    }

    /**
     * v3.137：本次采样是否即将触发结束（供 TripRecorder 在收尾前强制补读电量/油耗）。
     * 判定条件与 onSample 的结束分支一致，但不产生副作用。
     */
    public synchronized boolean isAboutToEnd() {
        if (trip == null) {
            return false;
        }
        long now = lastMono;
        if (now - lastValidMono >= NO_DATA_END_MS) {
            return true;
        }
        return (pSince > 0 && now - pSince >= END_P_MS)
                || (offSince > 0 && now - offSince >= END_OFF_MS)
                || (idleSince > 0 && now - idleSince >= END_IDLE_MS);
    }

    public synchronized boolean isRunning() {
        return state == RUNNING;
    }

    public synchronized void setCapacityKwh(double v) {
        if (v > 0) {
            capacityKwh = v;
        }
    }

    public synchronized void setFuelTankL(double v) {
        if (v > 0) {
            fuelTankL = v;
        }
    }

    public synchronized long lastSampleWall() {
        return lastWall;
    }

    /** 当前行程的只读副本（含实时派生统计），未在记录时返回 null。 */
    public synchronized Trip currentSnapshot() {
        if (trip == null) {
            return null;
        }
        Trip c = trip.copy();
        c.finalizeDerived();
        return c;
    }

    /**
     * 处理一个采样点。
     * state==IDLE 时评估起步；RUNNING 时更新 SOC、评估结束条件、做积分。
     */
    public synchronized Result onSample(Sample s) {
        Result r = new Result();
        if (s == null) {
            return r;
        }
        final long now = s.mono;
        final long wall = s.wall;
        final double speed = isValidSpeed(s.speedKmh) ? s.speedKmh : Double.NaN;
        final double soc = isValidSoc(s.soc) ? s.soc : Double.NaN;
        final double odo = isFinite(s.odoRaw) && s.odoRaw > 0 ? s.odoRaw : Double.NaN;
        final double energy = isFinite(s.energyKwh) && s.energyKwh >= 0 ? s.energyKwh : Double.NaN;
        final double fuel = isFinite(s.fuelLevel) && s.fuelLevel > 0 ? s.fuelLevel : Double.NaN;
        final double fuelC = isFinite(s.fuelConsumeThis) && s.fuelConsumeThis >= 0
                ? s.fuelConsumeThis : Double.NaN;
        final int gear = (s.gear >= 1 && s.gear <= 5) ? s.gear : -1;
        final int power = (s.power >= 0 && s.power <= 3) ? s.power : -1;

        if (state == IDLE) {
            boolean moving = !Double.isNaN(speed) && speed >= START_SPEED_KMH
                    && gear != 1 && power != 0;
            if (moving) {
                if (movingSince < 0) {
                    movingSince = now;
                }
                startStreak++;
            } else {
                movingSince = -1;
                startStreak = 0;
            }
            if (moving && now - movingSince >= START_HOLD_MS && now >= restartLockUntil) {
                startTrip(speed, soc, odo, energy, fuel, fuelC, now, wall);
                startStreak = 0;
                movingSince = -1;
                r.started = true;
            } else {
                return r;
            }
        }

        if (state == RUNNING) {
            // 有效样本打点（供数据超时判定与收尾时间）
            if (!Double.isNaN(speed)) {
                lastValidMono = now;
                lastValidWall = wall;
            }
            if (!Double.isNaN(soc)) {
                if (Double.isNaN(trip.socStart)) {
                    trip.socStart = soc;
                }
                trip.socEnd = soc;
            }
            if (!Double.isNaN(odo)) {
                if (Double.isNaN(trip.odoStart)) {
                    trip.odoStart = odo;
                }
                trip.odoEnd = odo;
            }
            if (!Double.isNaN(energy)) {
                if (Double.isNaN(trip.energyStartKwh)) {
                    trip.energyStartKwh = energy;
                }
                trip.energyEndKwh = energy;
            }
            if (!Double.isNaN(fuel)) {
                if (Double.isNaN(trip.fuelLevelStart)) {
                    trip.fuelLevelStart = fuel;
                }
                trip.fuelLevelEnd = fuel;
            }
            if (!Double.isNaN(fuelC)) {
                trip.fuelConsumeThis = fuelC;
            }

            // 1) 数据超时收尾（引擎断/属性一直读不到）
            if (now - lastValidMono >= NO_DATA_END_MS) {
                r.ended = true;
                r.trip = finish("数据超时(5分钟无有效车速)", lastValidWall, now);
                return r;
            }

            // 2) 结束条件（P 档 / 下电 / 长时间静止）
            if (gear == 1) {
                if (pSince < 0) {
                    pSince = now;
                }
            } else {
                pSince = -1;
            }
            if (power == 0) {
                if (offSince < 0) {
                    offSince = now;
                }
            } else {
                offSince = -1;
            }
            if (!Double.isNaN(speed) && speed < MOVING_SPEED_KMH) {
                if (idleSince < 0) {
                    idleSince = now;
                }
            } else {
                idleSince = -1;
            }
            String reason = null;
            if (pSince > 0 && now - pSince >= END_P_MS) {
                reason = "P档驻车";
            } else if (offSince > 0 && now - offSince >= END_OFF_MS) {
                reason = "车辆下电";
            } else if (idleSince > 0 && now - idleSince >= END_IDLE_MS) {
                reason = "静止超时(3分钟)";
            }
            if (reason != null) {
                r.ended = true;
                r.trip = finish(reason, wall, now);
                return r;
            }

            // 3) 积分（里程/时长/最高速）
            long dt = now - lastMono;
            if (dt > 0) {
                if (dt <= GAP_SKIP_MS) {
                    long dtEff = Math.min(dt, DT_CLAMP_MS);
                    trip.durationMs += dtEff;
                    if (!Double.isNaN(speed)) {
                        if (speed >= MOVING_SPEED_KMH) {
                            trip.movingMs += dtEff;
                        }
                        double prev = Double.isNaN(prevSpeedKmh) ? speed : prevSpeedKmh;
                        trip.distanceKm += (prev + speed) / 2.0 * (dtEff / 3_600_000.0);
                        if (speed > trip.maxSpeedKmh) {
                            trip.maxSpeedKmh = speed;
                        }
                        prevSpeedKmh = speed;
                    }
                } else {
                    // 断流：该段不积分、不计时，仅把上一速度对齐到当前
                    prevSpeedKmh = Double.isNaN(speed) ? Double.NaN : speed;
                }
            }
            lastMono = now;
            lastWall = wall;
        }
        return r;
    }

    /** 手动结束当前行程（返回 null=未在记录或行程过短被丢弃）。 */
    public synchronized Trip forceEnd(long nowMono, long nowWall) {
        if (state != RUNNING || trip == null) {
            return null;
        }
        return finish("手动结束", nowWall, nowMono);
    }

    /** 从持久化现场恢复进行中的行程（进程重启/被杀后）。 */
    public synchronized void restore(Trip t, long lastMono, long lastWall) {
        if (t == null) {
            return;
        }
        trip = t;
        state = RUNNING;
        prevSpeedKmh = Double.NaN;
        this.lastMono = lastMono;
        this.lastWall = lastWall;
        this.lastValidMono = lastMono;
        this.lastValidWall = lastWall;
        startStreak = 0;
        pSince = -1;
        idleSince = -1;
        offSince = -1;
        restartLockUntil = 0;
        if (t.capacityKwh <= 0) {
            t.capacityKwh = capacityKwh;
        }
    }

    /** 过期现场收尾：按最后采样时间结束并返回可保存的行程（过短返回 null）。 */
    public static Trip staleFinalize(Trip t, long endWall) {
        if (t == null) {
            return null;
        }
        t.endWall = endWall;
        if (t.endReason == null || t.endReason.isEmpty()) {
            t.endReason = "上次运行中断，自动收尾";
        }
        t.finalizeDerived();
        boolean keep = t.durationMs >= MIN_TRIP_MS || t.distanceKm >= MIN_TRIP_KM;
        return keep ? t : null;
    }

    private void startTrip(double speed, double soc, double odo, double energy,
                           double fuel, double fuelC, long now, long wall) {
        Trip t = new Trip();
        t.startWall = wall;
        t.endWall = wall;
        t.maxSpeedKmh = !Double.isNaN(speed) ? speed : 0;
        if (!Double.isNaN(soc)) {
            t.socStart = soc;
            t.socEnd = soc;
        }
        if (!Double.isNaN(odo)) {
            t.odoStart = odo;
            t.odoEnd = odo;
        }
        if (!Double.isNaN(energy)) {
            t.energyStartKwh = energy;
            t.energyEndKwh = energy;
        }
        if (!Double.isNaN(fuel)) {
            t.fuelLevelStart = fuel;
            t.fuelLevelEnd = fuel;
        }
        if (!Double.isNaN(fuelC)) {
            t.fuelConsumeThis = fuelC;
        }
        t.fuelTankL = fuelTankL;
        t.capacityKwh = capacityKwh;
        trip = t;
        state = RUNNING;
        lastMono = now;
        lastWall = wall;
        lastValidMono = now;
        lastValidWall = wall;
        prevSpeedKmh = Double.isNaN(speed) ? Double.NaN : speed;
        pSince = -1;
        idleSince = -1;
        offSince = -1;
    }

    private Trip finish(String reason, long endWall, long nowMono) {
        Trip t = trip;
        t.endWall = endWall;
        t.endReason = reason;
        resolveOdo(t);
        t.finalizeDerived();
        boolean keep = t.durationMs >= MIN_TRIP_MS || t.distanceKm >= MIN_TRIP_KM;
        state = IDLE;
        trip = null;
        prevSpeedKmh = Double.NaN;
        startStreak = 0;
        pSince = -1;
        idleSince = -1;
        offSince = -1;
        restartLockUntil = nowMono + RESTART_LOCK_MS;
        return keep ? t : null;
    }

    /**
     * v3.139：仪表 ODO 里程采信判定（单位已由外部真机资料确认）。
     *
     * 依据：uni-launcher-neta 项目的 NetaCarReader 在哪吒 HZEP32 真机上读取
     * HZ_ICU_ODOMETER(0x21600658) 并以 "km" 直接输出（未做任何换算），
     * 其输出字段标注 unitVerified=true；后备 HZ_PREM_MILEAGE_TOTLE(0x21600667)
     * 与 PERF_ODOMETER(0x11600204) 同样按 km 使用。故本模块不再做单位猜测。
     *
     * v3.137 的多尺度猜测（km/0.1km/0.01km/m 四种假设与积分比对）已移除：
     * 四个 scale 跨 3 个数量级，短行程下几乎总能匹配到"接近"的那个，
     * 属于用待验证的估算值去校准另一个值（循环论证）。
     *
     * 仍保留两道保护：
     *  1. 起止差必须为正（ODO 被清零/回退时 raw 非正，直接不采信）；
     *  2. ODO 里程必须落在车速积分里程的 [0.8, 1.25] 倍内，否则回退积分。
     *     这道校验的作用不是"定单位"，而是防止 ODO 在行程中发生跳变、
     *     或读到的属性并非总里程（例如被当成小计里程）时污染结果。
     */
    static void resolveOdo(Trip t) {
        if (t == null || Double.isNaN(t.odoStart) || Double.isNaN(t.odoEnd)) {
            return;
        }
        double raw = t.odoEnd - t.odoStart; // 单位即 km
        double integral = t.distanceKm;
        // 行程中 ODO 被清零/回退：raw 非正，不能用
        if (!(raw > 0) || !(integral >= MIN_ODO_CHECK_KM)) {
            return;
        }
        // 总里程绝对值量级预筛（整车总里程合理区间 0.01km ~ 100 万 km）
        double abs = Math.max(Math.abs(t.odoEnd), Math.abs(t.odoStart));
        if (abs < 0.01 || abs > 1_000_000) {
            return;
        }
        // 与积分里程偏差过大 → 不采信（防跳变/属性语义不符）
        if (raw < integral * ODO_RATIO_MIN || raw > integral * ODO_RATIO_MAX) {
            return;
        }
        t.distanceKm = raw;
        t.distanceSource = "odo";
    }

    /**
     * v3.140：解析车机电池容量原值为 kWh（纯函数，host 可单测）。
     *
     * 背景：标准 VHAL INFO_EV_BATTERY_CAPACITY(0x11600106) 单位为 Wh，哪吒 L 约 40kWh → 原值约 40000。
     * v3.139 及之前用「[1000,300000]→除1000，[5,1000)→直接当 kWh」的量级猜测，
     * 会把 401.7（0.1kWh 单位）、110（Ah）等错误原值当成 kWh，再被 clamp 到 150/10，
     * 这就是用户实车看到的「明显错误的大值/小值」。
     *
     * 新判定：
     *  1) 有交叉校验源（EV_BATTERY_LEVEL 与 SOC，真机 NetaCarReader 验证二者比值即 SOC%）：
     *     反推总容量 Wh = level/(soc/100)，再看 raw 与真值的比值确定单位
     *     （≈1 → Wh，≈1/1000 → kWh），比值超出容差则不采信。
     *  2) 无交叉校验源：严格按标准 Wh，raw∈[10000,150000]→/1000；其余一律 NaN 回退，
     *     绝不再猜单位（避免把 Ah / 0.1kWh 误判）。
     *
     * @param raw     INFO_EV_BATTERY_CAPACITY 原始值
     * @param levelWh  EV_BATTERY_LEVEL 原始值（NaN=读不到）
     * @param soc     SOC 百分比 0~100（NaN=读不到）
     * @return 容量 kWh（NaN=无法判定，调用方回退默认/手填）
     */
    static double parseCapacityKwh(double raw, double levelWh, double soc) {
        if (!isFinite(raw) || raw <= 0) {
            return Double.NaN;
        }
        boolean haveCross = isFinite(levelWh) && levelWh > 0
                && isValidSoc(soc) && soc >= 5.0;
        if (haveCross) {
            double totalWh = levelWh / (soc / 100.0);
            if (isFinite(totalWh) && totalWh >= CAP_WH_MIN && totalWh <= CAP_WH_MAX) {
                // raw 与真值同量级 → 单位是 Wh
                double rWh = raw / totalWh;
                if (rWh >= 0.75 && rWh <= 1.33) {
                    return clampCap(raw / 1000.0);
                }
                // raw 是 kWh 直给（约为真值的 1/1000）
                double rKwh = raw / (totalWh / 1000.0);
                if (rKwh >= 0.75 && rKwh <= 1.33) {
                    return clampCap(raw);
                }
                // 都不匹配：原值不可信，不猜
                return Double.NaN;
            }
        }
        // 无交叉校验：严格按标准 Wh，不猜单位
        if (raw >= CAP_WH_MIN && raw <= CAP_WH_MAX) {
            return clampCap(raw / 1000.0);
        }
        return Double.NaN;
    }

    private static double clampCap(double v) {
        if (!isFinite(v)) {
            return Double.NaN;
        }
        return Math.max(CAP_MIN_KWH, Math.min(CAP_MAX_KWH, v));
    }

    private static boolean isFinite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    private static boolean isValidSpeed(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v)
                && v >= 0 && v <= MAX_VALID_SPEED_KMH;
    }

    private static boolean isValidSoc(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v) && v >= 0 && v <= 100;
    }
}
