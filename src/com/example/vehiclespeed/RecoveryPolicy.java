package com.example.vehiclespeed;

/**
 * v3.144：录制失败自愈策略（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 带冷却、连续失败上限与递增退避，防止「失败→无限重启→再失败」死循环；
 * 连续成功即清零失败计数。用于行车记录仪断流/启动失败自动恢复。
 */
public final class RecoveryPolicy {

    public static final long DEFAULT_COOLDOWN_MS = 5_000L;
    public static final int DEFAULT_MAX_CONSECUTIVE = 3;

    private final long cooldownMs;
    private final int maxConsecutive;
    private long lastAttemptMono = Long.MIN_VALUE;
    private int consecutive;

    public RecoveryPolicy() {
        this(DEFAULT_COOLDOWN_MS, DEFAULT_MAX_CONSECUTIVE);
    }

    public RecoveryPolicy(long cooldownMs, int maxConsecutive) {
        this.cooldownMs = Math.max(1000L, cooldownMs);
        this.maxConsecutive = Math.max(1, maxConsecutive);
    }

    /** @return 描述是否允许本次自愈；不允许时给出原因（冷却中 / 已达上限） */
    public synchronized Decision check(long nowMono) {
        if (consecutive >= maxConsecutive) {
            return new Decision(false, "连续失败 " + consecutive + "/" + maxConsecutive
                    + " 次，停止自动重试（fail-safe）");
        }
        long wait = cooldownMs + Math.min(3, consecutive) * 1000L; // 递增退避
        if (lastAttemptMono != Long.MIN_VALUE && nowMono - lastAttemptMono < wait) {
            return new Decision(false, "自愈冷却中（" + (wait - (nowMono - lastAttemptMono)) / 1000 + "s）");
        }
        return new Decision(true, "允许第 " + (consecutive + 1) + "/" + maxConsecutive + " 次自愈");
    }

    /** 记录发起一次自愈尝试（连续失败计数 +1；成功时由 recordSuccess 清零） */
    public synchronized void recordAttempt(long nowMono) {
        lastAttemptMono = nowMono;
        consecutive++;
    }

    /** 录制确认成功 → 清零连续失败计数 */
    public synchronized void recordSuccess() {
        consecutive = 0;
        lastAttemptMono = Long.MIN_VALUE;
    }

    public synchronized int consecutive() {
        return consecutive;
    }

    public synchronized void reset() {
        consecutive = 0;
        lastAttemptMono = Long.MIN_VALUE;
    }

    public static final class Decision {
        public final boolean allowed;
        public final String reason;

        Decision(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }
    }
}
