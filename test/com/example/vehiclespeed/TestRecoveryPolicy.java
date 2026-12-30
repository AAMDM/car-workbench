package com.example.vehiclespeed;

/** host JVM 单测：v3.144 录制失败自愈冷却与失败上限 */
public final class TestRecoveryPolicy {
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
        RecoveryPolicy p = new RecoveryPolicy(5000, 3);
        eq("首次允许", p.check(1000).allowed, true);
        p.recordAttempt(1000);
        eq("冷却内拒绝", p.check(5000).allowed, false);
        eq("冷却后允许", p.check(8000).allowed, true);
        p.recordAttempt(8000);
        eq("退避后允许", p.check(15000).allowed, true);
        p.recordAttempt(15000);
        eq("第三次后达上限", p.check(30000).allowed, false);
        eq("上限原因含 fail-safe", p.check(30000).reason.contains("fail-safe"), true);
        eq("连续失败数", p.consecutive(), 3);

        // 模拟三次失败计数
        p.reset();
        p.recordAttempt(1000);
        p.recordSuccess();
        eq("成功后清零", p.check(1500).allowed, true);
        p.reset();
        eq("重置后可重试", p.check(0).allowed, true);

        System.out.println("TestRecoveryPolicy pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
