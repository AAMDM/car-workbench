package com.example.vehiclespeed;

public class TestTripEngine {
    static int pass = 0, fail = 0;

    static void ok(boolean cond, String msg) {
        if (cond) { pass++; System.out.println("  PASS " + msg); }
        else { fail++; System.out.println("  FAIL " + msg); }
    }
    static void near(double a, double b, double eps, String msg) {
        ok(Math.abs(a - b) <= eps, msg + " (got=" + a + ", want=" + b + ")");
    }
    static TripEngine.Sample s(long t, double speed, double soc, int gear, int power) {
        TripEngine.Sample x = new TripEngine.Sample();
        x.mono = t; x.wall = 1_000_000L + t;
        x.speedKmh = speed; x.soc = soc; x.gear = gear; x.power = power;
        return x;
    }
    static TripEngine.Sample so(long t, double speed, double soc, double odo) {
        TripEngine.Sample x = s(t, speed, soc, 4, 2);
        x.odoRaw = odo;
        return x;
    }

    public static void main(String[] a) {
        // ---- 场景1：v3.135 2s 采样：起程(2s 时间窗) → 60s 行驶 → 红灯 120s 不结束 → 静止 3 分钟结束 ----
        System.out.println("[1] 正常行程 + 红灯不截断 + 静止超时收尾（2s tick）");
        TripEngine e = new TripEngine();
        e.setCapacityKwh(40.0);
        boolean started = false, ended = false; TripEngine.Trip done = null;
        for (long t = 0; t <= 60_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, 60, 80, 4, 2));
            if (r.started) started = true;
        }
        ok(started, "started after START_HOLD_MS(2s)");
        // 红灯 120s: t=62s..182s（含减速首 2s 梯形）
        for (long t = 62_000; t <= 182_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, 0, 80, 4, 2));
            ok(!r.ended, "not ended at red light t=" + t);
        }
        // 继续静止到 3 分钟（idleSince=62s → 242s 结束）
        for (long t = 184_000; t <= 260_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, 0, 80, 4, 2));
            if (r.ended) { ended = true; done = r.trip; break; }
        }
        ok(ended && done != null, "ended by idle timeout");
        if (done != null) {
            ok(done.endReason.contains("静止"), "endReason=" + done.endReason);
            // 起程 t=2s，60km/h 到 t=60s（58s），再 2s 减速梯形(30km/h 等效 1s@60)
            near(done.distanceKm, 59.0 * 60.0 / 3600.0, 1e-6, "distance 58s@60 + 2s 梯形(等效1s@60)");
            ok(done.movingMs == 58_000L, "movingMs=58000 got=" + done.movingMs);
            near(done.maxSpeedKmh, 60, 1e-9, "maxSpeed=60");
            near(done.avgSpeedKmh, done.distanceKm / (done.durationMs / 3_600_000.0), 1e-9,
                    "avgSpeed = distance / duration");
        }

        // ---- 场景2：P 档驻车 5s 结束 ----
        System.out.println("[2] P 档驻车 5s 结束");
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 10_000; t += 2000) e.onSample(s(t, 30, 70, 4, 2));
        done = null;
        for (long t = 12_000; t <= 30_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, 0, 70, 1, 2));
            if (r.ended) { done = r.trip; break; }
        }
        ok(done != null && done.endReason.contains("P档"), "ended by P gear");
        if (done != null) ok(done.distanceKm > 0.05, "distance>0.05 got=" + done.distanceKm);

        // ---- 场景3：电源 OFF 30s 结束 ----
        System.out.println("[3] 车辆下电 30s 结束");
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 10_000; t += 2000) e.onSample(s(t, 30, 70, 4, 2));
        done = null;
        for (long t = 12_000; t <= 60_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, 0, 70, -1, 0));
            if (r.ended) { done = r.trip; break; }
        }
        ok(done != null && done.endReason.contains("下电"), "ended by power off");

        // ---- 场景4：断流 45s 不计里程 ----
        System.out.println("[4] 断流 45s 不积分");
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 4_000; t += 2000) e.onSample(s(t, 60, 70, 4, 2));
        double dBefore = e.currentSnapshot().distanceKm;
        e.onSample(s(50_000, 60, 70, 4, 2)); // gap 46s > 30s
        double dAfter = e.currentSnapshot().distanceKm;
        near(dAfter, dBefore, 1e-9, "gap adds no distance");
        e.onSample(s(52_000, 60, 70, 4, 2));
        near(e.currentSnapshot().distanceKm, dBefore + 60.0 * 2.0 / 3600.0, 1e-9,
                "after gap resumes (2s@60)");

        // ---- 场景5：5 分钟无有效车速 → 自动收尾 ----
        System.out.println("[5] 数据超时 5 分钟收尾");
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 10_000; t += 2000) e.onSample(s(t, 30, 70, 4, 2));
        done = null;
        long t0 = 12_000;
        for (long t = t0; t <= t0 + 320_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, Double.NaN, Double.NaN, 4, 2));
            if (r.ended) { done = r.trip; break; }
        }
        ok(done != null && done.endReason.contains("数据超时"), "ended by data timeout");

        // ---- 场景6：过短行程丢弃 ----
        System.out.println("[6] 过短行程丢弃");
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 2_000; t += 2000) e.onSample(s(t, 5, 70, 4, 2)); // start at 2s
        ok(e.isRunning(), "started at t=2s");
        TripEngine.Result endedShort = null;
        for (long t = 4_000; t <= 16_000; t += 2000) {
            TripEngine.Result r = e.onSample(s(t, 0, 70, 1, 2));
            if (r.ended) { endedShort = r; break; }
        }
        ok(endedShort != null && endedShort.trip == null, "short trip discarded");

        // ---- 场景7：SOC→电耗 ----
        System.out.println("[7] SOC 差 → 电耗 / 百公里电耗");
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 60_000; t += 2000) {
            double soc = t <= 2000 ? 80.0 : 80.0 - 2.0 * (t - 2000) / 58000.0;
            e.onSample(s(t, 60, soc, 4, 2));
        }
        TripEngine.Trip t7 = e.forceEnd(62_000, 1_062_000);
        ok(t7 != null, "forceEnd returns trip");
        if (t7 != null) {
            near(t7.energyKwh, 0.8, 1e-9, "energy = 2% * 40kWh = 0.8");
            near(t7.kwhPer100km, 0.8 / t7.distanceKm * 100.0, 1e-9, "kwhPer100km");
            ok(t7.endReason.equals("手动结束"), "manual end reason");
        }

        // ---- 场景8：现场恢复后继续积分 ----
        System.out.println("[8] restore 恢复现场");
        TripEngine.Trip saved = new TripEngine.Trip();
        saved.startWall = 1_000_000L; saved.endWall = 1_000_000L;
        saved.distanceKm = 1.0; saved.durationMs = 60_000L; saved.movingMs = 60_000L;
        saved.maxSpeedKmh = 50; saved.socStart = 80; saved.socEnd = 80; saved.capacityKwh = 40;
        e = new TripEngine(); e.setCapacityKwh(40);
        e.restore(saved, 100_000L, 1_060_000L);
        ok(e.isRunning(), "restored running");
        e.onSample(s(102_000, 60, 79, 4, 2));
        TripEngine.Trip cur = e.currentSnapshot();
        near(cur.distanceKm, 1.0 + 60.0 * 2.0 / 3600.0, 1e-9, "resumes integration (2s)");
        TripEngine.Trip t8 = e.forceEnd(104_000, 1_064_000L);
        ok(t8 != null && t8.distanceKm > 1.0, "ended after restore");

        // ---- 场景9：staleFinalize ----
        System.out.println("[9] staleFinalize");
        TripEngine.Trip stale = new TripEngine.Trip();
        stale.distanceKm = 2.0; stale.durationMs = 90_000; stale.socStart = 70; stale.socEnd = 68; stale.capacityKwh = 40;
        TripEngine.Trip sf = TripEngine.staleFinalize(stale, 2_000_000L);
        ok(sf != null && sf.endReason.contains("中断"), "stale kept and reason set");
        TripEngine.Trip tiny = new TripEngine.Trip();
        tiny.distanceKm = 0.001; tiny.durationMs = 5_000;
        ok(TripEngine.staleFinalize(tiny, 2_000_000L) == null, "tiny stale dropped");

        // ---- 场景10：无效车速/SOC 过滤 ----
        System.out.println("[10] 无效值过滤");
        e = new TripEngine();
        TripEngine.Result r10 = e.onSample(s(0, 9999, 70, 4, 2));
        ok(!r10.started, "9999km/h rejected");
        e.onSample(s(2000, 60, -5, 4, 2));
        e.onSample(s(4000, 60, 70, 4, 2));
        ok(e.isRunning(), "started with valid speed only (hold 2s)");

        // ---- 场景11：ODO 里程优先（km / 0.1km / m 单位自适应） ----
        System.out.println("[11] 仪表 ODO 里程校验与单位自适应");
        // 0..30s @60km/h（起程 t=2s）→ 积分 = 28s * 60/3600 = 0.46667 km
        // (a) ODO 单位 km
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 30_000; t += 2000) {
            e.onSample(so(t, 60, 80, 12345.00 + 60.0 * Math.max(0, t - 2000) / 3_600_000.0));
        }
        TripEngine.Trip t11 = e.forceEnd(32_000, 1_032_000);
        ok(t11 != null && "odo".equals(t11.distanceSource), "source=odo (km) got=" + (t11 == null ? "null" : t11.distanceSource));
        if (t11 != null) near(t11.distanceKm, 0.46667, 0.02, "odo km distance");

        // (b) v3.139：ODO 读数不是 km（例如 0.1km 精度的 123450）→ 不再猜测单位，
        //     与积分偏差过大应回退积分（单位已由外部真机资料确认为 km）
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 30_000; t += 2000) {
            e.onSample(so(t, 60, 80, 123450.0 + 10.0 * 60.0 * Math.max(0, t - 2000) / 3_600_000.0));
        }
        t11 = e.forceEnd(32_000, 1_032_000);
        ok(t11 != null && "integral".equals(t11.distanceSource),
                "non-km odo rejected, src=" + (t11 == null ? "null" : t11.distanceSource));
        if (t11 != null) near(t11.distanceKm, 0.46667, 0.02, "non-km odo keeps integral");

        // (c) v3.139：米制读数同样不再被猜测接受
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 30_000; t += 2000) {
            e.onSample(so(t, 60, 80, 12345000.0 + 1000.0 * 60.0 * Math.max(0, t - 2000) / 3_600_000.0));
        }
        t11 = e.forceEnd(32_000, 1_032_000);
        ok(t11 != null && "integral".equals(t11.distanceSource),
                "meter odo rejected, src=" + (t11 == null ? "null" : t11.distanceSource));
        if (t11 != null) near(t11.distanceKm, 0.46667, 0.02, "meter odo keeps integral");

        // (d) ODO 与积分严重不符（+50km / 0.47km）：回退积分
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 30_000; t += 2000) {
            e.onSample(so(t, 60, 80, 12345.0 + 5000.0 * Math.max(0, t - 2000) / 28_000.0));
        }
        t11 = e.forceEnd(32_000, 1_032_000);
        ok(t11 != null && "integral".equals(t11.distanceSource), "bad odo falls back to integral");
        if (t11 != null) near(t11.distanceKm, 0.46667, 0.01, "integral kept");

        // (e) 无 ODO：source=integral
        e = new TripEngine(); e.setCapacityKwh(40);
        for (long t = 0; t <= 30_000; t += 2000) e.onSample(s(t, 60, 80, 4, 2));
        t11 = e.forceEnd(32_000, 1_032_000);
        ok(t11 != null && "integral".equals(t11.distanceSource), "no odo keeps integral");

        // [12] v3.136 车机直读：剩余电量差电耗 + 车机油耗属性/油量差
        System.out.println("[12] 车机电量/油耗来源");
        e = new TripEngine(); e.setCapacityKwh(40); e.setFuelTankL(50);
        double[] en = {50.0, 49.8, 49.6, 49.4, 49.0, 48.0};
        double[] fu = {60.0, 59.9, 59.8, 59.7, 59.6, 59.5};
        int idx = 0;
        for (long t = 0; t <= 60_000; t += 2000) {
            double ev2 = en[Math.min(en.length - 1, idx / 5)];
            double fv = fu[Math.min(fu.length - 1, idx / 5)];
            TripEngine.Sample x = so(t, 60, 80, Double.NaN);
            x.energyKwh = ev2; x.fuelLevel = fv; x.fuelConsumeThis = 5.5;
            e.onSample(x);
            idx++;
        }
        TripEngine.Trip t12 = e.forceEnd(62_000, 1_062_000);
        ok(t12 != null, "trip12 created");
        if (t12 != null) {
            ok("bms".equals(t12.energySource), "energySource=bms got=" + t12.energySource);
            near(t12.energyKwh, 2.0, 0.01, "bms energy start-end=2.0");
            ok(!Double.isNaN(t12.kwhPer100km), "kwhPer100km computed");
            ok("car".equals(t12.fuelSource), "fuelSource=car got=" + t12.fuelSource);
            near(t12.fuelLPer100km, 5.5, 0.001, "car fuel=5.5");
        }

        // 无车机本次油耗时用油量差×油箱容量：60%→58% / 50L = 1L，跑 100km 左右
        TripEngine.Trip tf = new TripEngine.Trip();
        tf.distanceKm = 100.0; tf.fuelLevelStart = 60.0; tf.fuelLevelEnd = 58.0;
        tf.fuelTankL = 50.0; tf.fuelConsumeThis = Double.NaN;
        tf.finalizeDerived();
        ok("level".equals(tf.fuelSource), "fuelSource=level");
        near(tf.fuelLPer100km, 1.0, 0.01, "level fuel 1.0 L/100km");

        // 无车机电量时回退 SOC×容量
        TripEngine.Trip ts = new TripEngine.Trip();
        ts.distanceKm = 10.0; ts.socStart = 80; ts.socEnd = 70; ts.capacityKwh = 40;
        ts.finalizeDerived();
        ok("soc".equals(ts.energySource), "energySource=soc fallback");
        near(ts.energyKwh, 4.0, 0.001, "soc energy 4.0kWh");

        // [13] v3.139 ODO 采信判定：单位固定 km，只做正向/量级/合理性三重校验
        System.out.println("[13] ODO 采信判定（单位固定 km）");
        // 读数非 km（0.1km 精度：总里程 50000.0，跑 10km → raw=100）→ 与积分偏差过大，不采信
        TripEngine.Trip o1 = new TripEngine.Trip();
        o1.odoStart = 50000.0; o1.odoEnd = 50100.0; o1.distanceKm = 10.0;
        TripEngine.resolveOdo(o1);
        ok("integral".equals(o1.distanceSource), "non-km reading rejected, src=" + o1.distanceSource);
        near(o1.distanceKm, 10.0, 0.01, "kept integral 10.0km");

        // 真实单位 km：总里程 5000km，跑 10km → raw=10
        TripEngine.Trip o2 = new TripEngine.Trip();
        o2.odoStart = 5000.0; o2.odoEnd = 5010.0; o2.distanceKm = 10.0;
        TripEngine.resolveOdo(o2);
        ok("odo".equals(o2.distanceSource), "km unit resolved");
        near(o2.distanceKm, 10.0, 0.01, "odo 10.0km");

        // 积分严重偏低（真实 10km，积分只有 0.5km）：旧算法会误判单位，新算法应保守回退
        TripEngine.Trip o3 = new TripEngine.Trip();
        o3.odoStart = 5000.0; o3.odoEnd = 5010.0; o3.distanceKm = 0.5;
        TripEngine.resolveOdo(o3);
        ok("integral".equals(o3.distanceSource), "fallback when integral wildly off, src=" + o3.distanceSource);
        near(o3.distanceKm, 0.5, 0.001, "kept integral");

        // ODO 被清零（raw<=0）：不可用
        TripEngine.Trip o4 = new TripEngine.Trip();
        o4.odoStart = 5000.0; o4.odoEnd = 3.0; o4.distanceKm = 10.0;
        TripEngine.resolveOdo(o4);
        ok("integral".equals(o4.distanceSource), "reset odo rejected");

        // 无 ODO：保持积分
        TripEngine.Trip o5 = new TripEngine.Trip();
        o5.distanceKm = 8.0;
        TripEngine.resolveOdo(o5);
        ok("integral".equals(o5.distanceSource), "no odo keeps integral");

        // [14] v3.137 电耗保留符号（净回充为负，不再压成 0）
        System.out.println("[14] 电耗保留符号");
        TripEngine.Trip r1 = new TripEngine.Trip();
        r1.distanceKm = 20.0; r1.socStart = 50.0; r1.socEnd = 55.0; r1.capacityKwh = 40.0;
        r1.finalizeDerived();
        ok(r1.energyKwh < 0, "net regen keeps negative, got=" + r1.energyKwh);
        near(r1.energyKwh, -2.0, 0.001, "regen -2.0kWh");

        // [15] v3.140 电池容量解析（修正量级猜测导致的错误大值/小值）
        System.out.println("[15] 电池容量解析");
        // (a) 标准 Wh：40000Wh → 40kWh（无交叉校验）
        near(TripEngine.parseCapacityKwh(40000.0, Double.NaN, Double.NaN), 40.0, 0.01, "40000Wh→40kWh");
        // (b) 真实容量 40.17：40170Wh → 40.17kWh
        near(TripEngine.parseCapacityKwh(40170.0, Double.NaN, Double.NaN), 40.17, 0.01, "40170Wh→40.17kWh");
        // (c) 旧版会误判的原值：401.7（0.1kWh单位）→ 无交叉校验时不猜，NaN
        ok(Double.isNaN(TripEngine.parseCapacityKwh(401.7, Double.NaN, Double.NaN)), "401.7 raw rejected (no cross)");
        // (d) Ah 值 110 → 无交叉校验时不猜，NaN（旧版会当 110kWh 再 clamp 成 110）
        ok(Double.isNaN(TripEngine.parseCapacityKwh(110.0, Double.NaN, Double.NaN)), "110(Ah) raw rejected");
        // (e) 超上限/过低 → NaN
        ok(Double.isNaN(TripEngine.parseCapacityKwh(999999.0, Double.NaN, Double.NaN)), "too large rejected");
        ok(Double.isNaN(TripEngine.parseCapacityKwh(30.0, Double.NaN, Double.NaN)), "too small rejected");
        // (f) 交叉校验：level=20000Wh, SOC=50% → 总 40000Wh；raw=40000 → 40kWh
        near(TripEngine.parseCapacityKwh(40000.0, 20000.0, 50.0), 40.0, 0.01, "cross Wh: 40000/20000/50%→40kWh");
        // (g) 交叉校验下 kWh 直给：raw=40, level=20000, SOC=50% → 40kWh
        near(TripEngine.parseCapacityKwh(40.0, 20000.0, 50.0), 40.0, 0.01, "cross kWh-direct: 40→40kWh");
        // (h) 交叉校验：raw 与真值矛盾（level=20000/50%=40000Wh, raw=401.7）→ 不采信
        ok(Double.isNaN(TripEngine.parseCapacityKwh(401.7, 20000.0, 50.0)), "cross mismatch 401.7 rejected");
        // (i) SOC=100 满电边界：此时 level 应=总容量，raw=40000/level=40000 → 40kWh
        near(TripEngine.parseCapacityKwh(40000.0, 40000.0, 100.0), 40.0, 0.01, "soc=100 full, 40000/40000→40kWh");
        ok(Double.isNaN(TripEngine.parseCapacityKwh(40000.0, 20000.0, 100.0)), "soc=100 but level mismatch rejected");
        // (j) level 读不到（增程车可能无 EV_BATTERY_LEVEL）→ 严格 Wh 路径仍可用
        near(TripEngine.parseCapacityKwh(40170.0, Double.NaN, 55.0), 40.17, 0.01, "no level, raw Wh ok");
        // (k) 区间边界：150000Wh→150kWh、10000Wh→10kWh；150001Wh→NaN
        near(TripEngine.parseCapacityKwh(150000.0, Double.NaN, Double.NaN), 150.0, 0.01, "150000Wh→150kWh");
        near(TripEngine.parseCapacityKwh(10000.0, Double.NaN, Double.NaN), 10.0, 0.01, "10000Wh→10kWh");
        ok(Double.isNaN(TripEngine.parseCapacityKwh(150001.0, Double.NaN, Double.NaN)), "150001Wh rejected");

        System.out.println("\n==== RESULT: pass=" + pass + " fail=" + fail + " ====");
        if (fail > 0) System.exit(1);
    }
}
