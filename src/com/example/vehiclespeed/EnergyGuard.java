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
 *
 * v3.137 审核修正（重要）：
 *  1) 车机 HZ_CHARGE_STATE 的枚举语义在项目内**没有任何文档依据**（HIDL 表只有常量、无注释，
 *     PropCatalog 未收录）。v3.136 曾按「1=充电中 2=已充满 3=未充电」直接采信并覆盖趋势推断，
 *     一旦实车枚举不同就会把充电误判为未充电（或反之），且会连带改变采样频率。
 *     现改为：**SOC 趋势推断为主，车机值仅在两者一致时作为佐证**；不一致时按趋势判定，
 *     并在事件里标注分歧（chargeStateConflict=true）供实车标定。
 *  2) 充电末段（SOC ≥ 97%）的 SOC 上跳是 BMS 主动降流+校准的正常行为，不是故障，
 *     原实现会把「98%→100%」必然报成异常。现增加末段白名单：充电场景下高 SOC 的上跳不告警。
 *  3) 增加同类事件冷却（60s），避免连续跳水时重复弹通知、堆重复记录。
 */
public final class EnergyGuard {

    // ---- 判定阈值（可审阅/可测试） ----
    public static final double MIN_JUMP_PCT = 2.0;      // 单窗口最小跳变幅度（百分点）
    public static final double RATE_LIMIT_PCT_S = 0.25; // 最小异常速率（%/s）
    public static final long MAX_WINDOW_MS = 8_000L;    // 判定窗口上限（更长的间隔不判“瞬间”）
    public static final long MIN_WINDOW_MS = 500L;      // 判定窗口下限（过短视为重复读）
    public static final long FLAT_CHARGING_OFF_MS = 180_000L; // 长时间不涨视为已停充
    /** v3.137 充电末段白名单：充电场景下 SOC ≥ 该值的上跳视为 BMS 末段校准，不告警 */
    public static final double CHARGE_TAIL_SOC_PCT = 97.0;
    /** v3.137 同类事件冷却：同一类型在冷却期内不重复产生（避免连跳重复告警） */
    public static final long ALERT_COOLDOWN_MS = 60_000L;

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
         * 枚举语义无文档依据，v3.137 起仅作佐证，不单独采信。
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
        /** v3.137：车机 HZ_CHARGE_STATE 原值（-1=未读到），仅供实车标定 */
        public int chargeStateRaw = -1;
        /** v3.137：车机充电状态与 SOC 趋势推断是否分歧（true 时提示人工核对枚举语义） */
        public boolean chargeStateConflict;
        /** v3.137：因冷却期被抑制的连续同类事件计数（>0 说明之前有被压制的重复事件） */
        public int suppressedBefore;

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
    /** v3.137 各类型上次事件时间（mono），用于冷却 */
    private final java.util.HashMap<String, Long> lastEventMono = new java.util.HashMap<>();
    /** v3.137 冷却期内被抑制的同类事件计数 */
    private final java.util.HashMap<String, Integer> suppressed = new java.util.HashMap<>();

    /**
     * 车机充电状态枚举提示（v3.137：语义无文档依据，仅作佐证）。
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
        boolean jump = dt <= MAX_WINDOW_MS && dt >= MIN_WINDOW_MS
                && Math.abs(delta) >= MIN_JUMP_PCT
                && Math.abs(delta) / (dt / 1000.0) >= RATE_LIMIT_PCT_S;
        if (jump) {
            ev = build(s, delta, dt, Math.abs(delta) / (dt / 1000.0));
        } else {
            // v3.137：趋势推断始终执行（不再被车机值短路），车机值只在 build/一致性校验里作佐证
            updateTrend(delta, s.mono, s.speedKmh);
        }
        lastSoc = s.soc;
        lastMono = s.mono;
        lastWall = s.wall;
        return ev;
    }

    /** 当前是否推断为充电中（UI 展示用；v3.137 起以 SOC 趋势为主） */
    public synchronized boolean charging() {
        return charging;
    }

    /** v3.137：车机充电状态与趋势推断是否分歧（供 UI 提示人工标定）。 */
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
        charging = false;
        risingStreak = 0;
        flatSince = 0;
        lastEventMono.clear();
        suppressed.clear();
    }

    /**
     * 构造事件。返回 null 表示该跳变被抑制（末段白名单 / 冷却期）。
     * v3.137：场景一律按「行驶 > SOC 趋势充电态」判定，车机值仅记录与标注分歧。
     */
    private Event build(Sample s, double delta, long dt, double rate) {
        boolean up = delta > 0;
        boolean driving = !Double.isNaN(s.speedKmh) && s.speedKmh >= 1.0;
        // 场景以趋势推断为准（行驶优先），不再让未验证的车机枚举覆盖
        boolean chargeCtx = !driving && charging;

        // v3.137 末段白名单：充电场景下高 SOC 上跳 = BMS 末段校准，正常现象不告警
        if (chargeCtx && up && Math.max(s.soc, lastSoc) >= CHARGE_TAIL_SOC_PCT) {
            flatSince = s.mono;
            return null;
        }

        Event e = new Event();
        e.wall = s.wall;
        e.socFrom = lastSoc;
        e.socTo = s.soc;
        e.deltaPct = delta;
        e.windowMs = dt;
        e.ratePctPerSec = rate;
        e.chargeStateRaw = s.chargeState;
        e.chargeStateConflict = chargeStateConflict(s.chargeState);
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

        // v3.137 冷却：同类事件 60s 内不重复（连跳只报第一次，避免通知轰炸）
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
}
