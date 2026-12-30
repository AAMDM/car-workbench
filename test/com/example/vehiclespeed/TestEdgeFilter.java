package com.example.vehiclespeed;

/** host JVM 单测：v3.144 工作流同值重复事件沿过滤 */
public final class TestEdgeFilter {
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
        EdgeFilter f = new EdgeFilter();
        eq("首事件通过", f.accept(557844012L, 0, 4, false), true);
        eq("同值重复过滤", f.accept(557844012L, 0, 4, false), false);
        eq("同值再次过滤", f.accept(557844012L, 0, 4, false), false);
        eq("值变化通过", f.accept(557844012L, 0, 1, false), true);
        eq("同值重复再过滤", f.accept(557844012L, 0, 1, false), false);
        eq("area 不同视为新沿", f.accept(641729875L, 1, 1, false), true);
        eq("同属性同值不同 area 通过", f.accept(641729875L, 4, 1, false), true);
        eq("按键连按不去重(1)", f.accept(289475088L, 0, 780, true), true);
        eq("按键连按不去重(2)", f.accept(289475088L, 0, 780, true), true);
        eq("统计 events", f.statsJson().contains("\"events\":9"), true);
        eq("统计 edge", f.statsJson().contains("\"edge\":6"), true);
        eq("统计 dup", f.statsJson().contains("\"dup\":3"), true);
        eq("口径说明非空", EdgeFilter.statNote().contains("dup"), true);

        f.reset();
        eq("重置后首事件通过", f.accept(557844012L, 0, 4, false), true);
        eq("重置清零", f.statsJson(), "\"events\":1,\"edge\":1,\"dup\":0");

        System.out.println("TestEdgeFilter pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
