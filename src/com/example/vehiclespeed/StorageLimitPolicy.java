package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * v3.144：录像存储上限与「满盘自动删旧」策略（纯 Java，无 Android 依赖）。
 *
 * 哨兵与行车记录仪各自传入独立上限（MB），按会话目录实际字节数从旧到新删，
 * 直到「已用 ≤ 上限 且 可用空间 ≥ MIN_FREE_MB」或仅剩 keepName。
 * 修复旧版「按目录数判定 + 只剩当前会话就停手」导致的满盘不删旧问题：
 * 删除全部可删会话仍不满足时如实返回 stillFull，供调用方报错/停录。
 */
public final class StorageLimitPolicy {

    public static final long MIN_FREE_MB = 2048L;
    public static final long MB = 1024L * 1024L;

    public static final class Session {
        public final String name;
        public final long bytes;

        public Session(String name, long bytes) {
            this.name = name;
            this.bytes = Math.max(0L, bytes);
        }
    }

    private StorageLimitPolicy() {
    }

    /** limitMb<=0 表示不设目录大小上限，仅按可用空间红线清理 */
    public static boolean needCleanup(long usedBytes, long limitMb, long freeMb) {
        boolean overLimit = limitMb > 0 && usedBytes > limitMb * MB;
        boolean lowFree = freeMb < MIN_FREE_MB;
        return overLimit || lowFree;
    }

    /** 按目录名（时间戳）升序挑出要删除的旧会话 */
    public static List<String> pickVictims(List<Session> sessions, String keepName,
                                           long limitMb, long freeMb) {
        List<Session> sorted = new ArrayList<>();
        if (sessions != null) {
            for (Session s : sessions) {
                if (s != null && s.name != null && !s.name.equals(keepName)) {
                    sorted.add(s);
                }
            }
        }
        Collections.sort(sorted, Comparator.comparing(s -> s.name));
        long used = 0;
        if (sessions != null) {
            for (Session s : sessions) {
                if (s != null) {
                    used += s.bytes;
                }
            }
        }
        long free = Math.max(0L, freeMb) * MB;
        long targetLimit = limitMb > 0 ? limitMb * MB : Long.MAX_VALUE;
        long minFree = MIN_FREE_MB * MB;
        List<String> victims = new ArrayList<>();
        for (Session s : sorted) {
            if (!needCleanup(used, limitMb, free / MB)) {
                break;
            }
            victims.add(s.name);
            used -= s.bytes;
            free += s.bytes;
            if (used <= targetLimit && free >= minFree) {
                break;
            }
        }
        return victims;
    }

    /** 删除后是否仍超上限或空间不足（满盘不删旧的诚实上报） */
    public static boolean stillFull(long usedBytes, long limitMb, long freeMb) {
        return needCleanup(usedBytes, limitMb, freeMb);
    }

    public static String summary(int deleted, long freedMb, boolean stillFull) {
        return "滚动清理：删除 " + deleted + " 个旧会话，释放约 " + freedMb + " MB"
                + (stillFull ? " ⚠ 仍超上限/可用空间不足，请减少录像段或清理存储" : "");
    }

    public static String fmtMb(long bytes) {
        return String.format(Locale.US, "%.0f", bytes / (double) MB);
    }
}
