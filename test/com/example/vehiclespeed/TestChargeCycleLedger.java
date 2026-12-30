package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** host JVM 单测：C2 充电循环与衰减趋势账本 */
public final class TestChargeCycleLedger {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, Object got, Object want) {
        boolean ok = want instanceof Double
                ? (got instanceof Double && Math.abs((Double) got - (Double) want) < 1e-6)
                : (want == null ? got == null : want.equals(got));
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=[" + got + "] want=[" + want + "]");
        }
    }

    public static void main(String[] args) {
        long t0 = 1_700_000_000_000L;
        List<ChargeCycleLedger.Point> pts = new ArrayList<>(Arrays.asList(
                new ChargeCycleLedger.Point(t0 + 10 * 60_000L, 50, "trip"),
                new ChargeCycleLedger.Point(t0, 30, "trip"),
                new ChargeCycleLedger.Point(t0 + 40 * 60_000L, 80, "trip"),
                new ChargeCycleLedger.Point(t0 + 60 * 60_000L, 79, "trip"), // 1% 抖动视为噪声
                new ChargeCycleLedger.Point(t0 + 70 * 60_000L, 90, "event"),
                new ChargeCycleLedger.Point(t0 + 90 * 60_000L, 60, "trip")  // 显著回落 → 段结束
        ));
        List<ChargeCycleLedger.ChargeEvent> evs = ChargeCycleLedger.detect(pts);
        eq("识别上升段数", evs.size(), 1);
        eq("起点SOC", evs.get(0).socFrom, 30.0);
        eq("终点SOC", evs.get(0).socTo, 90.0);
        eq("上升幅度", evs.get(0).deltaPct, 60.0);
        eq("等效满充", evs.get(0).equivalentCycles, 0.6);
        ChargeCycleLedger.Summary s = ChargeCycleLedger.summarize(evs);
        eq("汇总次数", s.events, 1);
        eq("汇总等效满充", s.equivalentCycles, 0.6);
        eq("平均单次", s.avgDeltaPct, 60.0);
        eq("月度分布条数", s.cyclesByMonth.size(), 1);

        // 过滤：幅度不足、时长过短、间隔过长、非法 SOC
        List<ChargeCycleLedger.Point> noise = Arrays.asList(
                new ChargeCycleLedger.Point(t0, 50, "trip"),
                new ChargeCycleLedger.Point(t0 + 60_000L, 53, "ev"),    // 时长不足
                new ChargeCycleLedger.Point(t0 + 10 * 60_000L, 52, "trip"),
                new ChargeCycleLedger.Point(t0 + 20 * 60_000L, 54, "trip"), // 幅度不足
                new ChargeCycleLedger.Point(t0 + 120 * 60_000L, 90, "trip"), // 间隔过长
                new ChargeCycleLedger.Point(t0 + 130 * 60_000L, 150, "bad") // 非法 SOC
        );
        eq("噪声全部过滤", ChargeCycleLedger.detect(noise).size(), 0);
        eq("空输入", ChargeCycleLedger.detect(null).size(), 0);
        eq("空汇总", ChargeCycleLedger.summarize(null).events, 0);
        Collections.reverse(pts); // 乱序仍应正确排序
        eq("乱序输入仍识别 1 段", ChargeCycleLedger.detect(pts).size(), 1);
        eq("口径说明", ChargeCycleLedger.disclaimer().contains("健康度"), true);

        System.out.println("TestChargeCycleLedger pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
