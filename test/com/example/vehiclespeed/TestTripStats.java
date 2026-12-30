package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Arrays;
import java.util.List;

/** host JVM 单测：C1 行程周/月能耗聚合报表 */
public final class TestTripStats {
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

    private static long wall(int year, int month, int day, int hour) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month - 1, day, hour, 0, 0);
        return c.getTimeInMillis();
    }

    public static void main(String[] args) {
        List<TripStats.Item> items = Arrays.asList(
                new TripStats.Item(wall(2026, 12, 1, 8), 10, 1200000, 1.5, 15, 60),
                new TripStats.Item(wall(2026, 12, 2, 9), 2, 300000, 0.4, 20, 40),
                new TripStats.Item(wall(2026, 12, 3, 10), 60, 3600000, 9.0, 15, 90),
                new TripStats.Item(wall(2026, 12, 15, 8), 20, 1800000, 8.0, 40, 70),
                new TripStats.Item(wall(2026, 12, 16, 8), 20, 1800000, 3.0, 15, 65),
                new TripStats.Item(wall(2026, 12, 17, 8), 20, 1800000, 3.0, 15, 65),
                new TripStats.Item(wall(2026, 12, 18, 8), 20, 1800000, 3.0, 15, 65),
                new TripStats.Item(wall(2027, 1, 2, 8), Double.NaN, 0, Double.NaN, Double.NaN, Double.NaN)
        );
        List<TripStats.Group> months = TripStats.byMonth(items);
        eq("月份组数", months.size(), 2);
        eq("12月行程数", months.get(0).trips, 7);
        eq("12月总里程", months.get(0).distanceKm, 152.0);
        eq("12月总电耗", months.get(0).energyKwh, 27.9);
        eq("12月加权百公里电耗", months.get(0).kwhPer100km, 27.9 / 152.0 * 100.0);
        eq("12月短途", months.get(0).shortTrips, 1);
        eq("12月长途", months.get(0).longTrips, 1);
        eq("12月高耗离群", months.get(0).outliers, 1);
        eq("1月无效里程不计", months.get(1).distanceKm, 0.0);
        eq("1月无电耗标记", months.get(1).hasEnergy, false);

        List<TripStats.Group> weeks = TripStats.byWeek(items);
        eq("周分组非空", weeks.isEmpty(), false);
        eq("周 key 升序", weeks.get(0).key.compareTo(weeks.get(weeks.size() - 1).key) <= 0, true);
        eq("口径说明非空", TripStats.disclaimer().length() > 20, true);

        List<TripStats.Item> regen = new ArrayList<>();
        regen.add(new TripStats.Item(wall(2026, 12, 5, 8), 10, 600000, -0.5, -5, 50));
        List<TripStats.Group> rg = TripStats.byMonth(regen);
        eq("净回充电耗保留负号", rg.get(0).energyKwh, -0.5);
        eq("空输入", TripStats.byWeek(null).size(), 0);

        System.out.println("TestTripStats pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
