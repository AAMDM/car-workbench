package com.example.vehiclespeed;

/**
 * v3.135 能量流异常监测：SOC「跳电」检测与归类（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 判定模型（为什么这样定阈值）：
 *  - 三元锂电池正常充电最快约 0.1%/s（120kW / 40kWh ≈ 0.083%/s），正常行驶放电约 0.03~0.05%/s，
 *    驻车静置更慢；相邻样本（3s 采样）内 SOC 变化正常情况下 ≤0.3 个点。
 *  - 因此「快窗内 SOC 跳变 ≥2 个点，且速率 ≥0.25%/s」可判定为异常跳电：
 *    2 个点吸收整数舍入噪声，0.25%/s 是正常上限的 2.5 倍以上；
 *  - 只看 ≤8s 的相邻样本：间隔更长（进程被杀/断流）不判定，避免把正常累积当跳变。
 *
 * 归类：方向（上跳/下跳）× 场景（行驶中/充电中/驻车）。
 * v3.136：充电状态优先取车机属性 HZ_CHARGE_STATE（1=充电中 2=已充满 → 充电场景，3=未充电），
 *         车机未提供/值未知时才回退「SOC 趋势」推断。
 */
public final class EnergyGuard {

    // ---- 判定阈值（可审阅/可测试） ----
    public static final double MIN_JUMP_PCT = 2.0;      // 单窗口最小跳变幅度（百分点）
    public static final double RATE_LIMIT_PCT_S = 0.25; // 最小异常速率（%/s）
    public static final long MAX_WINDOW_MS = 8_000L;    // 判定窗口上限（更长的间隔不判“瞬间”）
    public static final long MIN_WINDOW_MS = 500L;      // 判定窗口下限（过短视为重复读）
    public static final long FLAT_CHARGING_OFF_MS = 180_000L; // 长时间不涨视为已停充

    // ---- 事件类型 ----
    public static final String T_CHARGE_UP = "charge_up";
    public static final String T_CHARGE_DOWN = "charge_down";
    public static final String T_DRIVE_UP = "drive_up";
    public static final String T_DRIVE_DOWN = "drive_down";
    public static final String T_PARK_UP = "park_up";
    public static final String T_PARK_DOWN = "park_down";

    public static final class Sample {
        public long mono;
        public long wall;
        public double soc = Double.NaN;        // %
        public double speedKmh = Double.NaN;   // km/h（NaN=未知）
        public int chargeState = -1;           // HZ_CHARGE_STATE 车机原值（-1=未读到）
    }

    public static final class Event {
        public long wall;
        public String type;
        public String label;      // 中文类型名
        public String context;    // 行驶中 / 充电中 / 驻车
        public double socFrom, socTo;
        public double deltaPct;   // socTo - socFrom（带符号）
        public long windowMs;
        public double ratePctPerSec; // |delta| / 秒

        public String brief() {
            return label + " " + fmtPct(socFrom) + " → " + fmtPct(socTo)
                    + "（" + (deltaPct >= 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f", deltaPct)
                    + "% / " + String.format(java.util.Locale.US, "%.1f", windowMs / 1000.0) + "s）";
        }
    }

    private boolean hasBaseline;
    private double lastSoc = Double.NaN;
    private long lastMono;
    private long lastWall;
    private boolean charging;
    private int risingStreak;
    private long flatSince;

    /** 车机充电状态枚举提示：1=充电中 / 2=已充满 → 充电场景；3=未充电；其余为未知。 */
    public static int chargeHint(int raw) {
        if (raw == 1 || raw == 2) {
            return 1;
        }
        if (raw == 3) {
            return 0;
        }
        return -1;
    }

    /** 新样本；若构成异常跳变返回事件，否则返回 null。 */
    public synchronized Event onSample(Sample s) {
        if (s == null || !isValidSoc(s.soc)) {
            return null;
        }
        if (!hasBaseline) {
            hasBaseline = true;
            lastSoc = s.soc;
            lastMono = s.mono;
            lastWall = s.wall;
            flatSince = s.mono;
            return null;
        }
        long dt = s.mono - lastMono;
        if (dt <= 0) {
            lastSoc = s.soc;
            return null;
        }

        double delta = s.soc - lastSoc;
        Event ev = null;
        int hint = chargeHint(s.chargeState);
        boolean jump = dt <= MAX_WINDOW_MS && dt >= MIN_WINDOW_MS
                && Math.abs(delta) >= MIN_JUMP_PCT
                && Math.abs(delta) / (dt / 1000.0) >= RATE_LIMIT_PCT_S;
        if (jump) {
            ev = build(s, delta, dt, Math.abs(delta) / (dt / 1000.0));
            if (hint >= 0) {
                charging = hint == 1;
            }
        } else {
            if (hint >= 0) {
                // 车机直接给出充电状态：以车机为准，不再依赖 SOC 趋势推断
                charging = hint == 1;
                risingStreak = 0;
                flatSince = s.mono;
            } else {
                // 车机未提供充电状态（或值未知）：回退 SOC 趋势推断（窗口过长时只更新趋势与基线）
                updateTrend(delta, s.mono, s.speedKmh);
            }
        }
        lastSoc = s.soc;
        lastMono = s.mono;
        lastWall = s.wall;
        return ev;
    }

    /** 当前是否推断为充电中（UI 展示用） */
    public synchronized boolean charging() {
        return charging;
    }

    public synchronized double lastSoc() {
        return lastSoc;
    }

    public synchronized void reset() {
        hasBaseline = false;
        lastSoc = Double.NaN;
        lastMono = 0;
        lastWall = 0;
        charging = false;
        risingStreak = 0;
        flatSince = 0;
    }

    private Event build(Sample s, double delta, long dt, double rate) {
        boolean up = delta > 0;
        boolean driving = !Double.isNaN(s.speedKmh) && s.speedKmh >= 1.0;
        int hint = chargeHint(s.chargeState);
        boolean chargeCtx = hint >= 0 ? hint == 1 : charging;
        Event e = new Event();
        e.wall = s.wall;
        e.socFrom = lastSoc;
        e.socTo = s.soc;
        e.deltaPct = delta;
        e.windowMs = dt;
        e.ratePctPerSec = rate;
        if (driving) {
            e.context = "行驶中";
            e.type = up ? T_DRIVE_UP : T_DRIVE_DOWN;
            e.label = up ? "行驶跳升" : "行驶跳水";
        } else if (chargeCtx) {
            e.context = "充电中";
            e.type = up ? T_CHARGE_UP : T_CHARGE_DOWN;
            e.label = up ? "充电跳升" : "充电掉电";
        } else {
            e.context = "驻车";
            e.type = up ? T_PARK_UP : T_PARK_DOWN;
            e.label = up ? "驻车跳升" : "驻车掉电";
        }
        // 跳变后趋势归零，避免下一次用旧斜率误判充电态（车机已给出状态时以车机为准）
        if (hint >= 0) {
            charging = hint == 1;
        } else if (!up) {
            charging = false;
        }
        risingStreak = 0;
        flatSince = s.mono;
        return e;
    }

    private void updateTrend(double delta, long mono, double speedKmh) {
        boolean driving = !Double.isNaN(speedKmh) && speedKmh >= 1.0;
        if (driving) {
            charging = false;
            risingStreak = 0;
            return;
        }
        if (delta > 0.005) {
            // 慢充（7kW 交流约 0.005%/s）在 3s 窗口常为 0.01~0.02 个点，任何净上升都算涨势
            risingStreak++;
            flatSince = mono;
            if (risingStreak >= 3) {
                charging = true;
            }
        } else if (delta < -0.05) {
            risingStreak = 0;
            charging = false;
        } else {
            // 平台期：充电末端涓流或已停充
            if (flatSince > 0 && mono - flatSince > FLAT_CHARGING_OFF_MS) {
                charging = false;
                risingStreak = 0;
            }
        }
    }

    private static boolean isValidSoc(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v) && v >= 0 && v <= 100;
    }

    private static String fmtPct(double v) {
        return String.format(java.util.Locale.US, "%.0f%%", v);
    }
}
