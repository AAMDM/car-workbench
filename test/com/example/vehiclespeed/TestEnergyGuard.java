package com.example.vehiclespeed;

public class TestEnergyGuard {
    static int pass = 0, fail = 0;

    static void ok(boolean cond, String msg) {
        if (cond) { pass++; System.out.println("  PASS " + msg); }
        else { fail++; System.out.println("  FAIL " + msg); }
    }

    static EnergyGuard.Sample s(long t, double soc, double speed) {
        EnergyGuard.Sample x = new EnergyGuard.Sample();
        x.mono = t; x.wall = 1_000_000L + t;
        x.soc = soc; x.speedKmh = speed;
        return x;
    }

    /** 带车机 HZ_CHARGE_STATE 原值的样本 */
    static EnergyGuard.Sample sc(long t, double soc, double speed, int cs) {
        EnergyGuard.Sample x = s(t, soc, speed);
        x.chargeState = cs;
        return x;
    }

    public static void main(String[] a) {
        // [1] 正常慢充：3s 一涨 0.02 个点（≈0.4%/min）→ 不告警，且推断为充电中
        System.out.println("[1] 正常慢充不误报");
        EnergyGuard g = new EnergyGuard();
        EnergyGuard.Event ev = null;
        for (int i = 0; i <= 40; i++) {
            EnergyGuard.Event e = g.onSample(s(i * 3000L, 80.0 + i * 0.02, 0));
            if (e != null) ev = e;
        }
        ok(ev == null, "slow charge no event");
        ok(g.charging(), "inferred charging=true");

        // [2] 正常行驶放电：3s 掉 0.03 个点 → 不告警，且 charging=false
        System.out.println("[2] 正常行驶放电不误报");
        g = new EnergyGuard(); ev = null;
        for (int i = 0; i <= 40; i++) {
            EnergyGuard.Event e = g.onSample(s(i * 3000L, 80.0 - i * 0.03, 40));
            if (e != null) ev = e;
        }
        ok(ev == null, "normal discharge no event");
        ok(!g.charging(), "charging=false while driving");

        // [3] v3.138：充电末段 97.5→100 属充电窗口（SOC≥90%），必须告警（v3.137 白名单已移除）
        System.out.println("[3] 充电末段 98→100 命中充电窗口应告警");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 97.0 + i * 0.1, 0));
        ok(g.charging(), "charging inferred by trend");
        ev = g.onSample(s(18_000L, 100.0, 0));
        ok(ev != null, "tail jump alerts, got=" + (ev == null ? "null" : ev.type));
        if (ev != null) {
            ok(EnergyGuard.T_CHARGE_UP.equals(ev.type), "type=" + ev.type);
            ok(ev.window == EnergyGuard.WIN_CHARGE, "window=WIN_CHARGE, got=" + ev.window);
        }

        // [3b] v3.138：充电中段（SOC<90%）不在充电窗口 → 不判定、不告警
        System.out.println("[3b] 充电中段 60→63 在窗口外不告警");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 59.0 + i * 0.1, 0));
        ok(g.charging(), "charging inferred");
        ev = g.onSample(s(18_000L, 63.0, 0));
        ok(ev == null, "mid-charge jump outside window, got=" + (ev == null ? "null" : ev.type));
        ok(g.outsideSkipped() == 1, "outsideSkipped=1, got=" + g.outsideSkipped());

        // [3c] v3.138：跨窗口边界 89→92（充电态）应告警（用两端最不利值判定）
        System.out.println("[3c] 充电跨边界 89→92 应告警");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 88.5 + i * 0.1, 0));
        ok(g.charging(), "charging inferred");
        ev = g.onSample(s(18_000L, 92.0, 0));
        ok(ev != null && EnergyGuard.T_CHARGE_UP.equals(ev.type),
                "boundary jump alerts, got=" + (ev == null ? "null" : ev.type));

        // [4] 行驶中跳水 15→10（3s）→ 命中放电窗口 → drive_down
        System.out.println("[4] 行驶跳水 15→10");
        g = new EnergyGuard();
        for (int i = 0; i < 5; i++) g.onSample(s(i * 3000L, 15.3 - i * 0.05, 50));
        ev = g.onSample(s(15_000L, 10.0, 50));
        ok(ev != null && EnergyGuard.T_DRIVE_DOWN.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));
        if (ev != null) {
            ok(Math.abs(ev.deltaPct + 5.1) < 1e-9, "delta=" + ev.deltaPct);
            ok("行驶中".equals(ev.context), "context=" + ev.context);
            ok("行驶跳水".equals(ev.label), "label=" + ev.label);
            ok(ev.window == EnergyGuard.WIN_DISCHARGE, "window=WIN_DISCHARGE, got=" + ev.window);
        }

        // [5] 驻车掉电 20→17（3s）→ 命中放电窗口 → park_down
        System.out.println("[5] 驻车掉电 20→17");
        g = new EnergyGuard();
        g.onSample(s(0, 20.0, 0));
        ev = g.onSample(s(3000, 17.0, 0));
        ok(ev != null && EnergyGuard.T_PARK_DOWN.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));
        if (ev != null) ok("驻车".equals(ev.context), "context=" + ev.context);

        // [5b] v3.138：放电窗口阈值档位 25% / 30%
        System.out.println("[5b] 放电阈值三档");
        g = new EnergyGuard();
        ok(g.dischargeMaxSoc() == 20.0, "default threshold=20");
        ok(g.setDischargeMaxSoc(25.0) == 25.0, "set 25 accepted");
        ok(g.setDischargeMaxSoc(30.0) == 30.0, "set 30 accepted");
        ok(g.setDischargeMaxSoc(22.0) == 30.0, "illegal 22 ignored, stays 30");
        g = new EnergyGuard();
        g.setDischargeMaxSoc(25.0);
        g.onSample(s(0, 23.0, 0));
        ev = g.onSample(s(3000, 26.0, 0));   // 跳升，min=23 ≤ 25 → 放电窗口内
        ok(ev != null && EnergyGuard.T_PARK_UP.equals(ev.type),
                "threshold 25 catches 23→26, got=" + (ev == null ? "null" : ev.type));
        g = new EnergyGuard();               // 默认 20：同样跳变在窗口外
        g.onSample(s(0, 23.0, 0));
        ev = g.onSample(s(3000, 26.0, 0));
        ok(ev == null, "threshold 20 ignores 23→26");

        // [6] 1 个点跳变（98→99）→ 不告警（低于 2 点门槛，防整数舍入噪声）
        System.out.println("[6] 1 点变化不报");
        g = new EnergyGuard();
        g.onSample(s(0, 98.0, 0));
        ev = g.onSample(s(3000, 99.0, 0));
        ok(ev == null, "1% jump ignored");

        // [7] 缓慢漂移 60→50 / 300s（3s 步进 -0.1）→ 不告警
        System.out.println("[7] 缓慢漂移不报");
        g = new EnergyGuard(); ev = null;
        for (int i = 0; i <= 100; i++) {
            EnergyGuard.Event e = g.onSample(s(i * 3000L, 60.0 - i * 0.1, 0));
            if (e != null) ev = e;
        }
        ok(ev == null, "slow drift no event");

        // [8] 断流：间隔 100s 后 80→70 → 不判定（只更新基线）
        System.out.println("[8] 长间隔不判瞬间");
        g = new EnergyGuard();
        g.onSample(s(0, 80.0, 0));
        ev = g.onSample(s(100_000, 70.0, 0));
        ok(ev == null, "gap window ignored");
        // 基线已更新为 70：随后 3s 内 70→69 不应因旧基线误报
        ev = g.onSample(s(103_000, 69.0, 0));
        ok(ev == null, "baseline updated after gap");

        // [9] v3.138：驻车上跳 40→43（SOC>放电阈值且非充电）→ 窗口外不告警
        System.out.println("[9] 驻车跳升 40→43 在窗口外不告警");
        g = new EnergyGuard();
        g.onSample(s(0, 40.0, 0));
        ev = g.onSample(s(3000, 43.0, 0));
        ok(ev == null, "mid-SOC park jump outside window, got=" + (ev == null ? "null" : ev.type));
        ok(g.outsideSkipped() == 1, "outsideSkipped=1");

        // [10] v3.138：充电中掉电 75→70（SOC<90%）→ 窗口外不告警
        System.out.println("[10] 充电中段掉电 75→70 在窗口外不告警");
        g = new EnergyGuard();
        for (int i = 0; i < 5; i++) g.onSample(s(i * 3000L, 74.0 + i * 0.05, 0));
        ev = g.onSample(s(15_000L, 70.0, 0));
        ok(ev == null, "mid-charge drop outside window, got=" + (ev == null ? "null" : ev.type));

        // [11] 满电平台 200s 后掉电 → 视为已停充；100→97 既非充电窗口也非放电窗口
        System.out.println("[11] 平台超时后停充判定");
        g = new EnergyGuard();
        for (int i = 0; i < 5; i++) g.onSample(s(i * 3000L, 98.0 + i * 0.05, 0)); // charging
        for (int i = 1; i <= 70; i++) g.onSample(s((5 + i) * 3000L, 100.0, 0)); // 210s 平台
        ok(!g.charging(), "charging off after flat > 180s");
        ev = g.onSample(s(76 * 3000L, 97.0, 0));
        ok(ev == null, "post-flat drop outside both windows, got=" + (ev == null ? "null" : ev.type));

        // [12] 无效值：NaN / 120% 忽略且不破坏基线
        System.out.println("[12] 无效值忽略");
        g = new EnergyGuard();
        g.setFullRange(true); // 全区间：便于验证基线保持
        g.onSample(s(0, 80.0, 0));
        ok(g.onSample(s(2000, Double.NaN, 0)) == null, "NaN ignored");
        ok(g.onSample(s(4000, 120.0, 0)) == null, "120% ignored");
        ev = g.onSample(s(6000, 78.0, 0)); // 6s 内 80→78 = 2 点，0.333%/s → 事件
        ok(ev != null && Math.abs(ev.deltaPct + 2.0) < 1e-9, "baseline kept after invalid, delta=-2");

        // [13] 跳变后基线更新，后续正常样本不重复告警
        System.out.println("[13] 不重复告警");
        g = new EnergyGuard();
        g.setFullRange(true);
        g.onSample(s(0, 90.0, 0));
        ev = g.onSample(s(3000, 86.0, 0));
        ok(ev != null, "first jump event");
        ev = g.onSample(s(6000, 85.95, 0));
        ok(ev == null, "no repeat");
        ev = g.onSample(s(9000, 85.9, 0));
        ok(ev == null, "no repeat 2");

        // [14] reset 后重新建立基线
        System.out.println("[14] reset");
        g.reset();
        ok(g.onSample(s(0, 50.0, 0)) == null, "after reset first sample is baseline");
        ok(!Double.isNaN(g.lastSoc()) && g.lastSoc() == 50.0, "lastSoc=50");
        ok(g.outsideSkipped() == 0, "outsideSkipped cleared by reset");

        // [15] v3.138：车机提示充电（枚举未验证）可激活充电窗口（趋势 OR 车机）
        System.out.println("[15] 车机提示充电可激活充电窗口");
        g = new EnergyGuard();
        g.onSample(sc(0, 95.0, 0, 1));
        ok(!g.charging(), "trend alone not charging yet");
        ok(g.chargeActive(1), "chargeActive by vehicle hint");
        ev = g.onSample(sc(3000, 98.0, 0, 1));
        ok(ev != null && EnergyGuard.T_CHARGE_UP.equals(ev.type),
                "95→98 with vehicle hint alerts, got=" + (ev == null ? "null" : ev.type));
        if (ev != null) ok(ev.window == EnergyGuard.WIN_CHARGE, "window=WIN_CHARGE");

        // [15b] 同样跳变但无趋势、无车机提示 → 窗口外不告警（证明并集缺一不可）
        System.out.println("[15b] 无趋势无车机提示时 95→98 在窗口外");
        g = new EnergyGuard();
        g.onSample(s(0, 95.0, 0));
        ev = g.onSample(s(3000, 98.0, 0));
        ok(ev == null, "no hint + no trend → outside window, got=" + (ev == null ? "null" : ev.type));

        // [16] v3.137 保留：车机状态不覆盖趋势推断，分歧被标注
        System.out.println("[16] 车机状态=3 不压制趋势推断");
        g = new EnergyGuard();
        for (int i = 0; i <= 5; i++) {
            g.onSample(sc(i * 3000L, 90.0 + i * 0.02, 0, 3));
        }
        ok(g.charging(), "trend wins over unverified vehicle enum");
        ok(g.chargeStateConflict(3), "conflict flagged for vehicle=3 vs trend=charging");
        EnergyGuard.Sample b6 = sc(20_000, 95.0, 0, 3);
        ev = g.onSample(b6);
        ok(ev != null && EnergyGuard.T_CHARGE_UP.equals(ev.type), "charge_up by trend");
        if (ev != null) {
            ok("充电中".equals(ev.context), "context=充电中");
            ok(ev.chargeStateRaw == 3, "raw recorded");
            ok(ev.chargeStateConflict, "conflict recorded in event");
        }

        // [16b] 冷却：同类（驻车掉电）60s 内不重复
        System.out.println("[16b] 同类事件冷却");
        g = new EnergyGuard();
        g.onSample(s(0, 18.0, 0));
        ev = g.onSample(s(3000, 15.0, 0));   // 首次驻车掉电（放电窗口内）→ 告警
        ok(ev != null && EnergyGuard.T_PARK_DOWN.equals(ev.type),
                "first jump alerts, got=" + (ev == null ? "null" : ev.type));
        g.onSample(s(6000, 14.9, 0));
        ev = g.onSample(s(9000, 11.0, 0));   // 冷却期内同类型跳变 → 抑制
        ok(ev == null, "second same-type jump suppressed, got=" + (ev == null ? "null" : ev.type));
        // 冷却期（60s）过后再跳应恢复告警，并带上被抑制次数
        for (int i = 1; i <= 17; i++) {
            g.onSample(s(12_000L + i * 3000L, 10.9 - i * 0.02, 0)); // 慢漂移到 t=63000
        }
        ev = g.onSample(s(66_000L, 7.0, 0));
        ok(ev != null, "alert resumes after cooldown, got=" + (ev == null ? "null" : ev.type));
        if (ev != null) {
            ok(ev.suppressedBefore >= 1, "suppressedBefore recorded, got=" + ev.suppressedBefore);
        }

        // [17] 充电状态=1 但车辆在行驶 → 行驶场景优先，且不进充电窗口
        System.out.println("[17] 行驶优先于充电状态");
        g = new EnergyGuard();
        g.onSample(sc(0, 15.0, 40, 1));
        ev = g.onSample(sc(3000, 11.0, 40, 1));
        ok(ev != null && EnergyGuard.T_DRIVE_DOWN.equals(ev.type), "drive_down priority");
        if (ev != null) ok(ev.window == EnergyGuard.WIN_DISCHARGE, "window=WIN_DISCHARGE");

        // [18] chargeState 未知(-1) → 回退趋势推断
        System.out.println("[18] chargeState 未知回退趋势");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 90.0 + i * 0.02, 0));
        ok(g.charging(), "fallback trend inference still works");

        // [19] v3.138：全区间监测开关恢复 v3.137 行为
        System.out.println("[19] 全区间监测恢复 v3.137 行为");
        g = new EnergyGuard();
        g.setFullRange(true);
        ok(g.currentWindow() == EnergyGuard.WIN_FULL, "currentWindow=WIN_FULL");
        g.onSample(s(0, 40.0, 0));
        ev = g.onSample(s(3000, 43.0, 0));
        ok(ev != null && EnergyGuard.T_PARK_UP.equals(ev.type),
                "mid-SOC jump alerts under fullRange, got=" + (ev == null ? "null" : ev.type));
        if (ev != null) ok(ev.window == EnergyGuard.WIN_FULL, "window=WIN_FULL");

        // [20] 窗口标签与 currentWindow
        System.out.println("[20] 窗口标签");
        ok("窗口外".equals(EnergyGuard.windowLabel(EnergyGuard.WIN_NONE)), "label none");
        ok(EnergyGuard.windowLabel(EnergyGuard.WIN_CHARGE).contains("90%"), "label charge has 90%");
        ok("放电窗口".equals(EnergyGuard.windowLabel(EnergyGuard.WIN_DISCHARGE)), "label discharge");
        ok("全区间".equals(EnergyGuard.windowLabel(EnergyGuard.WIN_FULL)), "label full");
        g = new EnergyGuard();
        ok(g.currentWindow() == EnergyGuard.WIN_NONE, "no baseline → WIN_NONE");
        g.onSample(s(0, 15.0, 0));
        ok(g.currentWindow() == EnergyGuard.WIN_DISCHARGE, "SOC 15 parked → WIN_DISCHARGE");
        g.onSample(s(3000, 50.0, 0));
        ok(g.currentWindow() == EnergyGuard.WIN_NONE, "SOC 50 parked → WIN_NONE");
        g = new EnergyGuard();
        g.onSample(s(0, 88.0, 0));
        ok(g.currentWindow() == EnergyGuard.WIN_NONE, "SOC 88 parked not charging → WIN_NONE");
        for (int i = 1; i <= 6; i++) g.onSample(s(i * 3000L, 88.0 + i * 0.05, 0));
        ok(g.charging(), "charging by trend at 88%");
        ok(g.currentWindow() == EnergyGuard.WIN_NONE, "charging below 90% → WIN_NONE");
        for (int i = 7; i <= 60; i++) g.onSample(s(i * 3000L, 88.0 + i * 0.05, 0)); // 爬到 91.0
        ok(g.lastSoc() >= 90.0, "soc reached 90+, got=" + g.lastSoc());
        ok(g.currentWindow() == EnergyGuard.WIN_CHARGE, "charging ≥90% → WIN_CHARGE");

        System.out.println("\n==== RESULT: pass=" + pass + " fail=" + fail + " ====");
        if (fail > 0) System.exit(1);
    }
}
