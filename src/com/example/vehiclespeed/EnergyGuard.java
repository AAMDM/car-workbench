package com.example.vehiclespeed;

/**
 * v3.135 能量流异常监测：SOC「跳电」检测与归类（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 判定模型（为什么这样定阈值）：
 *  - 三元锂电池正常充电最快约 0.1%/s（120kW / 40kWh ≈ 0.083%/s），正常行驶放电约 0.03~0.05%/s，
 *    驻车静置更慢；相邻样本内 SOC 变化正常情况下 ≤0.3 个点。
 *  - 因此「窗口内 SOC 跳变 ≥2 个点，且速率 ≥0.25%/s」可判定为异常跳电：
 *    2 个点吸收整数舍入噪声，0.25%/s 是正常上限的 2.5 倍以上；
 *  - 只看 ≤8s 的相邻样本：间隔更长（进程被杀/断流）不判定，避免把正常累积当跳变。
 *
 * v3.138 监测窗口（按用户要求改为「条件启动」）：
 *  1) 充电跳电监测：仅当【充电态 且 SOC ≥ 90%】时启动；
 *  2) 放电跳电监测：仅当【放电态 且 SOC ≤ 阈值】时启动，阈值可在 20% / 25% / 30% 三档配置；
 *  3) 窗口外不判定、不告警（趋势推断与基线仍持续更新，用于判断充/放电态与窗口进出）；
 *  4) 可选「全区间监测」开关，恢复 v3.137 的全 SOC 区间行为（默认关闭）。
 *
 *  窗口边界取「跳变两端的最不利值」：充电窗口用 max(socFrom, socTo) ≥ 90，
 *  放电窗口用 min(socFrom, socTo) ≤ 阈值。这样跨越边界的跳变（如 89%→92%、22%→18%）
 *  不会因为终点落在窗口外而漏报——边界跳变恰恰是最需要关注的异常。
 *
 *  充电态判定采用「SOC 趋势推断 OR 车机 HZ_CHARGE_STATE 提示」的并集：
 *  充电末段（SOC ≥ 90%）是涓流/平台期，SOC 趋势常在 180s 平台后失效，
 *  若只靠趋势，98%→100% 这类末段跳电反而永远进不了充电窗口（漏报）。
 *  车机枚举语义仍无文档依据，故事件里继续保留原值与分歧标记（chargeStateConflict）供实车标定。
 *
 * v3.137 审核修正（保留）：
 *  - 车机 HZ_CHARGE_STATE 不覆盖趋势推断，趋势为主、车机值作佐证并标注分歧；
 *  - 同类事件冷却（60s），避免连续跳水时重复弹通知、堆重复记录。
 *
 * v3.138 移除 v3.137 的「充电末段白名单（SOC ≥ 97% 上跳不告警）」：
 *  该白名单与本次需求直接冲突——98%→100% 正是用户要求监测的典型异常，
 *  且新窗口已把充电监测限定在 SOC ≥ 90%，无需再用白名单压掉末段。
 */
public final class EnergyGuard {

    // ---- 跳变判定阈值（可审阅/可测试） ----
    public static final double MIN_JUMP_PCT = 2.0;      // 单窗口最小跳变幅度（百分点）
    public static final double RATE_LIMIT_PCT_S = 0.25; // 最小异常速率（%/s）
    public static final long MAX_WINDOW_MS = 8_000L;    // 判定窗口上限（更长的间隔不判“瞬间”）
    public static final long MIN_WINDOW_MS = 500L;      // 判定窗口下限（过短视为重复读）
    public static final long FLAT_CHARGING_OFF_MS = 180_000L; // 长时间不涨视为已停充
    /** v3.137 同类事件冷却：同一类型在冷却期内不重复产生（避免连跳重复告警） */
    public static final long ALERT_COOLDOWN_MS = 60_000L;

    // ---- v3.138 监测窗口 ----
    /** 充电监测窗口：充电态且 SOC ≥ 该值才启动充电跳电监测 */
    public static final double CHARGE_WINDOW_MIN_SOC = 90.0;
    /** 放电监测窗口可选档位（SOC ≤ 档位值才启动放电跳电监测） */
    public static final double[] DISCHARGE_WINDOW_GEARS = {20.0, 25.0, 30.0};
    public static final double DISCHARGE_WINDOW_DEFAULT_SOC = 20.0;

    public static final int WIN_NONE = 0;       // 窗口外：不判定
    public static final int WIN_CHARGE = 1;     // 充电监测窗口
    public static final int WIN_DISCHARGE = 2;  // 放电监测窗口
    public static final int WIN_FULL = 3;       // 全区间监测（开关打开时）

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
        /**
         * HZ_CHARGE_STATE 车机原值（-1=未读到）。
         * 枚举语义无文档依据：v3.137 起不单独采信；v3.138 起仅用于「窗口激活」的并集判断，
         * 分歧仍以 chargeStateConflict 标注。
         */
        public int chargeState = -1;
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
        /** 车机 HZ_CHARGE_STATE 原值（-1=未读到），仅供实车标定 */
        public int chargeStateRaw = -1;
        /** 车机充电状态与 SOC 趋势推断是否分歧（true 时提示人工核对枚举语义） */
        public boolean chargeStateConflict;
        /** 因冷却期被抑制的连续同类事件计数（>0 说明之前有被压制的重复事件） */
        public int suppressedBefore;
        /** v3.138：本次事件命中的监测窗口（WIN_CHARGE / WIN_DISCHARGE / WIN_FULL） */
        public int window = WIN_NONE;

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
    private double lastSpeed = Double.NaN;
    private int lastChargeState = -1;
    private boolean charging;
    private int risingStreak;
    private long flatSince;
    /** 各类型上次事件时间（mono），用于冷却 */
    private final java.util.HashMap<String, Long> lastEventMono = new java.util.HashMap<>();
    /** 冷却期内被抑制的同类事件计数 */
    private final java.util.HashMap<String, Integer> suppressed = new java.util.HashMap<>();

    // ---- v3.138 窗口配置 ----
    private double dischargeMaxSoc = DISCHARGE_WINDOW_DEFAULT_SOC;
    private boolean fullRange;
    /** v3.138：因落在监测窗口外而未判定的跳变次数（诊断用） */
    private int outsideSkipped;

    /**
     * 车机充电状态枚举提示（语义无文档依据）。
     * 按「1=充电中 2=已充满 → 充电场景；3=未充电」解读，实车若不同以事件里的原值为准。
     */
    public static int chargeHint(int raw) {
        if (raw == 1 || raw == 2) {
            return 1;
        }
        if (raw == 3) {
            return 0;
        }
        return -1;
    }

    // ---------------- v3.138 窗口配置 ----------------

    /** 放电监测窗口阈值（仅接受 20/25/30 三档；非法值忽略并返回当前值）。 */
    public synchronized double setDischargeMaxSoc(double v) {
        for (double g : DISCHARGE_WINDOW_GEARS) {
            if (Math.abs(g - v) < 1e-6) {
                dischargeMaxSoc = g;
                break;
            }
        }
        return dischargeMaxSoc;
    }

    public synchronized double dischargeMaxSoc() {
        return dischargeMaxSoc;
    }

    /** 全区间监测开关：true=恢复 v3.137 行为（不限窗口），false=仅窗口内判定（默认）。 */
    public synchronized void setFullRange(boolean on) {
        fullRange = on;
    }

    public synchronized boolean fullRange() {
        return fullRange;
    }

    public synchronized int outsideSkipped() {
        return outsideSkipped;
    }

    /**
     * v3.138：本次跳变命中的监测窗口。
     * 充电窗口要求「非行驶 且（趋势充电 或 车机提示充电）」且 max(socFrom,socTo) ≥ 90；
     * 放电窗口要求「非充电态」且 min(socFrom,socTo) ≤ 放电阈值。
     */
    public synchronized int windowFor(double socFrom, double socTo, double speedKmh, int raw) {
        if (fullRange) {
            return WIN_FULL;
        }
        boolean driving = !Double.isNaN(speedKmh) && speedKmh >= 1.0;
        boolean chargeActive = !driving && (charging || chargeHint(raw) == 1);
        double hi = Math.max(socFrom, socTo);
        double lo = Math.min(socFrom, socTo);
        if (chargeActive) {
            return hi >= CHARGE_WINDOW_MIN_SOC ? WIN_CHARGE : WIN_NONE;
        }
        return lo <= dischargeMaxSoc ? WIN_DISCHARGE : WIN_NONE;
    }

    /** 当前所处监测窗口（按最近一次样本判断，供 UI 展示与采样频率调整）。 */
    public synchronized int currentWindow() {
        if (fullRange) {
            return WIN_FULL;
        }
        if (!hasBaseline || Double.isNaN(lastSoc)) {
            return WIN_NONE;
        }
        return windowFor(lastSoc, lastSoc, lastSpeed, lastChargeState);
    }

    /** 新样本；若构成异常跳变且命中监测窗口则返回事件，否则返回 null。 */
    public synchronized Event onSample(Sample s) {
        if (s == null || !isValidSoc(s.soc)) {
            return null;
        }
        if (!hasBaseline) {
            hasBaseline = true;
            lastSoc = s.soc;
            lastMono = s.mono;
            lastWall = s.wall;
            lastSpeed = s.speedKmh;
            lastChargeState = s.chargeState;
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
        boolean jump = dt <= MAX_WINDOW_MS && dt >= MIN_WINDOW_MS
                && Math.abs(delta) >= MIN_JUMP_PCT
                && Math.abs(delta) / (dt / 1000.0) >= RATE_LIMIT_PCT_S;
        if (jump) {
            int win = windowFor(lastSoc, s.soc, s.speedKmh, s.chargeState);
            if (win != WIN_NONE) {
                ev = build(s, delta, dt, Math.abs(delta) / (dt / 1000.0), win);
            } else {
                // v3.138 窗口外：只重置趋势（跳变不是趋势），不告警、不计入冷却
                outsideSkipped++;
                risingStreak = 0;
                flatSince = s.mono;
                if (delta < 0) {
                    charging = false;
                }
            }
        } else {
            // 趋势推断始终执行（不被车机值短路），车机值只在窗口/一致性校验里作佐证
            updateTrend(delta, s.mono, s.speedKmh);
        }
        lastSoc = s.soc;
        lastMono = s.mono;
        lastWall = s.wall;
        lastSpeed = s.speedKmh;
        lastChargeState = s.chargeState;
        return ev;
    }

    /** 当前是否推断为充电中（仅 SOC 趋势，UI 展示用） */
    public synchronized boolean charging() {
        return charging;
    }

    /** 充电态（趋势 OR 车机提示），窗口激活与场景归类用。 */
    public synchronized boolean chargeActive(int raw) {
        return charging || chargeHint(raw) == 1;
    }

    /** 车机充电状态与趋势推断是否分歧（供 UI 提示人工标定）。 */
    public synchronized boolean chargeStateConflict(int raw) {
        int hint = chargeHint(raw);
        if (hint < 0) {
            return false;
        }
        return (hint == 1) != charging;
    }

    public synchronized double lastSoc() {
        return lastSoc;
    }

    public synchronized void reset() {
        hasBaseline = false;
        lastSoc = Double.NaN;
        lastMono = 0;
        lastWall = 0;
        lastSpeed = Double.NaN;
        lastChargeState = -1;
        charging = false;
        risingStreak = 0;
        flatSince = 0;
        outsideSkipped = 0;
        lastEventMono.clear();
        suppressed.clear();
    }

    /**
     * 构造事件。返回 null 表示该跳变被冷却期抑制。
     * 场景按「行驶 > 充电态（趋势 OR 车机）> 驻车」判定，车机值仅记录与标注分歧。
     */
    private Event build(Sample s, double delta, long dt, double rate, int win) {
        boolean up = delta > 0;
        boolean driving = !Double.isNaN(s.speedKmh) && s.speedKmh >= 1.0;
        boolean chargeCtx = !driving && chargeActive(s.chargeState);

        Event e = new Event();
        e.wall = s.wall;
        e.socFrom = lastSoc;
        e.socTo = s.soc;
        e.deltaPct = delta;
        e.windowMs = dt;
        e.ratePctPerSec = rate;
        e.chargeStateRaw = s.chargeState;
        e.chargeStateConflict = chargeStateConflict(s.chargeState);
        e.window = win;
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

        // 冷却：同类事件 60s 内不重复（连跳只报第一次，避免通知轰炸）
        Long last = lastEventMono.get(e.type);
        if (last != null && s.mono - last < ALERT_COOLDOWN_MS) {
            int n = suppressed.containsKey(e.type) ? suppressed.get(e.type) : 0;
            suppressed.put(e.type, n + 1);
            risingStreak = 0;
            flatSince = s.mono;
            return null;
        }
        Integer sup = suppressed.remove(e.type);
        e.suppressedBefore = sup == null ? 0 : sup;
        lastEventMono.put(e.type, s.mono);

        // 跳变后趋势归零，避免下一次用旧斜率误判充电态
        if (!up) {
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

    /** 窗口中文名（UI 展示用）。 */
    public static String windowLabel(int win) {
        switch (win) {
            case WIN_CHARGE:
                return "充电窗口（SOC≥" + fmtPct(CHARGE_WINDOW_MIN_SOC) + "）";
            case WIN_DISCHARGE:
                return "放电窗口";
            case WIN_FULL:
                return "全区间";
            default:
                return "窗口外";
        }
    }
}
