package com.example.vehiclespeed;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** host JVM 单测：v3.144 独立存储上限与满盘自动删旧 */
public final class TestStorageLimitPolicy {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, Object got, Object want) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=[" + got + "] want=[" + want + "]");
        }
    }

    public static void main(String[] args) {
        List<StorageLimitPolicy.Session> ss = Arrays.asList(
                new StorageLimitPolicy.Session("20261229080000", 300 * StorageLimitPolicy.MB),
                new StorageLimitPolicy.Session("20261229090000", 300 * StorageLimitPolicy.MB),
                new StorageLimitPolicy.Session("20261229100000", 300 * StorageLimitPolicy.MB),
                new StorageLimitPolicy.Session("20261229110000", 300 * StorageLimitPolicy.MB)
        );
        // 上限 900MB，free=5000MB → 只需删最旧 1 段
        List<String> v1 = StorageLimitPolicy.pickVictims(ss, "20261229110000", 900, 5000);
        eq("按上限删最旧 1 段", v1, Collections.singletonList("20261229080000"));

        // 上限 600MB → 删 2 段
        List<String> v2 = StorageLimitPolicy.pickVictims(ss, "20261229110000", 600, 5000);
        eq("上限 600MB 删 2 段", v2,
                Arrays.asList("20261229080000", "20261229090000"));

        // 满盘：free=10MB < 2048，即使删到只剩当前会话仍不足 → 如实返回全部可删
        List<String> v3 = StorageLimitPolicy.pickVictims(ss, "20261229110000", 4096, 10);
        eq("满盘删到仅剩当前", v3.size(), 3);
        eq("满盘保留 keep", v3.contains("20261229110000"), false);
        eq("满盘仍不足上报", StorageLimitPolicy.stillFull(300 * StorageLimitPolicy.MB, 4096, 10), true);

        eq("哨兵与记录仪上限独立", StorageLimitPolicy.needCleanup(1200 * StorageLimitPolicy.MB, 2048, 5000), false);
        eq("超记录仪上限", StorageLimitPolicy.needCleanup(1200 * StorageLimitPolicy.MB, 1000, 5000), true);
        eq("limitMb=0 仅看空间", StorageLimitPolicy.needCleanup(99999 * StorageLimitPolicy.MB, 0, 5000), false);
        eq("空间不足触发", StorageLimitPolicy.needCleanup(0, 0, 100), true);
        eq("摘要含告警", StorageLimitPolicy.summary(3, 900, true).contains("仍超上限"), true);
        eq("MB 格式", StorageLimitPolicy.fmtMb(3 * StorageLimitPolicy.MB), "3");

        System.out.println("TestStorageLimitPolicy pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
