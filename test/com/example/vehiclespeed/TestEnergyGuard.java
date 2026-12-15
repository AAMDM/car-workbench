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

        // [3] v3.137 修正：充电末端 97.5→100 属 BMS 末段校准，末段白名单应抑制告警
        System.out.println("[3] 充电末段 98→100 应被白名单抑制");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 97.0 + i * 0.1, 0));
        ok(g.charging(), "charging inferred by trend");
        ev = g.onSample(s(18_000L, 100.0, 0));
        ok(ev == null, "tail calibration suppressed, got=" + (ev == null ? "null" : ev.type));

        // [3b] 充电中段跳升（如 60→63）仍应告警，确认白名单不误伤
        System.out.println("[3b] 充电中段 60→63 仍告警");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 59.0 + i * 0.1, 0));
        ok(g.charging(), "charging inferred");
        ev = g.onSample(s(18_000L, 63.0, 0));
        ok(ev != null, "mid-charge jump still alerts");
        if (ev != null) {
            ok(EnergyGuard.T_CHARGE_UP.equals(ev.type), "type=" + ev.type);
            ok("充电中".equals(ev.context), "context=" + ev.context);
            ok(ev.windowMs == 3000L, "window=3000");
        }

        // [4] 行驶中跳水 15→10（3s）→ drive_down
        System.out.println("[4] 行驶跳水 15→10");
        g = new EnergyGuard();
        for (int i = 0; i < 5; i++) g.onSample(s(i * 3000L, 15.3 - i * 0.05, 50));
        ev = g.onSample(s(15_000L, 10.0, 50));
        ok(ev != null && EnergyGuard.T_DRIVE_DOWN.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));
        if (ev != null) {
            ok(Math.abs(ev.deltaPct + 5.1) < 1e-9, "delta=" + ev.deltaPct);
            ok("行驶中".equals(ev.context), "context=" + ev.context);
            ok("行驶跳水".equals(ev.label), "label=" + ev.label);
        }

        // [5] 驻车掉电 20→17（3s）→ park_down
        System.out.println("[5] 驻车掉电 20→17");
        g = new EnergyGuard();
        g.onSample(s(0, 20.0, 0));
        ev = g.onSample(s(3000, 17.0, 0));
        ok(ev != null && EnergyGuard.T_PARK_DOWN.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));
        if (ev != null) ok("驻车".equals(ev.context), "context=" + ev.context);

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

        // [9] 驻车上跳 40→43（非充电）→ park_up
        System.out.println("[9] 驻车跳升 40→43");
        g = new EnergyGuard();
        g.onSample(s(0, 40.0, 0));
        ev = g.onSample(s(3000, 43.0, 0));
        ok(ev != null && EnergyGuard.T_PARK_UP.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));
        if (ev != null) ok("驻车跳升".equals(ev.label), "label=" + ev.label);

        // [10] 充电中掉电 75→70（充电趋势成立后）→ charge_down
        System.out.println("[10] 充电中掉电 75→70");
        g = new EnergyGuard();
        for (int i = 0; i < 5; i++) g.onSample(s(i * 3000L, 74.0 + i * 0.05, 0));
        ev = g.onSample(s(15_000L, 70.0, 0));
        ok(ev != null && EnergyGuard.T_CHARGE_DOWN.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));
        if (ev != null) ok("充电掉电".equals(ev.label), "label=" + ev.label);

        // [11] 满电平台 200s 后掉电 → 视为已停充，归为 park_down
        System.out.println("[11] 平台超时后停充判定");
        g = new EnergyGuard();
        for (int i = 0; i < 5; i++) g.onSample(s(i * 3000L, 98.0 + i * 0.05, 0)); // charging
        for (int i = 1; i <= 70; i++) g.onSample(s((5 + i) * 3000L, 100.0, 0)); // 210s 平台
        ok(!g.charging(), "charging off after flat > 180s");
        ev = g.onSample(s(76 * 3000L, 97.0, 0));
        ok(ev != null && EnergyGuard.T_PARK_DOWN.equals(ev.type), "type=" + (ev == null ? "null" : ev.type));

        // [12] 无效值：NaN / 120% 忽略且不破坏基线
        System.out.println("[12] 无效值忽略");
        g = new EnergyGuard();
        g.onSample(s(0, 80.0, 0));
        ok(g.onSample(s(2000, Double.NaN, 0)) == null, "NaN ignored");
        ok(g.onSample(s(4000, 120.0, 0)) == null, "120% ignored");
        ev = g.onSample(s(6000, 78.0, 0)); // 6s 内 80→78 = 2 点，0.333%/s → 事件
        ok(ev != null && Math.abs(ev.deltaPct + 2.0) < 1e-9, "baseline kept after invalid, delta=-2");

        // [13] 跳变后基线更新，后续正常样本不重复告警
        System.out.println("[13] 不重复告警");
        g = new EnergyGuard();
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
        ok(Double.isNaN(g.lastSoc()) == false && g.lastSoc() == 50.0, "lastSoc=50");


        // [15] v3.137：车机 HZ_CHARGE_STATE 不再覆盖趋势推断（枚举语义无文档依据）
        System.out.println("[15] 车机状态=1 不足以单独判定充电中");
        g = new EnergyGuard();
        EnergyGuard.Sample a1 = s(0, 50.0, 0); a1.chargeState = 1;
        g.onSample(a1);
        ok(!g.charging(), "vehicle hint alone does not set charging");
        // SOC 无上升趋势时，即使车机说"充电中"也不采信
        for (int i = 1; i <= 4; i++) {
            EnergyGuard.Sample ax = s(i * 3000L, 50.0, 0); ax.chargeState = 1;
            g.onSample(ax);
        }
        ok(!g.charging(), "still not charging without rising trend");
        ok(g.chargeStateConflict(1), "conflict flagged for vehicle=1 vs trend=not charging");

        // [16] v3.137：车机状态=3 也不能压制已成立的充电趋势
        System.out.println("[16] 车机状态=3 不压制趋势推断");
        g = new EnergyGuard();
        for (int i = 0; i <= 5; i++) {
            EnergyGuard.Sample b = s(i * 3000L, 20.0 + i * 0.02, 0); b.chargeState = 3;
            g.onSample(b);
        }
        ok(g.charging(), "trend wins over unverified vehicle enum");
        ok(g.chargeStateConflict(3), "conflict flagged for vehicle=3 vs trend=charging");
        EnergyGuard.Sample b6 = s(20_000, 25.0, 0); b6.chargeState = 3;
        ev = g.onSample(b6);
        ok(ev != null && EnergyGuard.T_CHARGE_UP.equals(ev.type), "charge_up by trend");
        if (ev != null) {
            ok("充电中".equals(ev.context), "context=充电中");
            ok(ev.chargeStateRaw == 3, "raw recorded");
            ok(ev.chargeStateConflict, "conflict recorded in event");
        }

        // [16b] v3.137 冷却：同类（充电跳升）60s 内不重复
        System.out.println("[16b] 同类事件冷却");
        g = new EnergyGuard();
        for (int i = 0; i <= 5; i++) g.onSample(s(i * 3000L, 50.0 + i * 0.02, 0));
        ok(g.charging(), "charging by trend");
        ev = g.onSample(s(18_000L, 55.0, 0));   // 首次充电跳升 → 告警
        ok(ev != null, "first jump alerts");
        // 冷却期内再来一次同类型跳升（仍需保持充电态）
        for (int i = 1; i <= 4; i++) g.onSample(s(18_000L + i * 3000L, 55.0 + i * 0.02, 0));
        ev = g.onSample(s(33_000L, 60.0, 0));   // 第二次充电跳升，应被冷却抑制
        ok(ev == null, "second same-type jump suppressed, got=" + (ev == null ? "null" : ev.type));
        // 冷却期（60s）过后再跳应恢复告警，并带上被抑制次数
        for (int i = 1; i <= 5; i++) g.onSample(s(33_000L + i * 9000L, 60.0 + i * 0.02, 0));
        ev = g.onSample(s(80_000L, 65.0, 0));
        ok(ev != null, "alert resumes after cooldown");
        if (ev != null) {
            ok(ev.suppressedBefore >= 1, "suppressedBefore recorded, got=" + ev.suppressedBefore);
        }

        // [17] 充电状态=1 但车辆在行驶 → 行驶场景优先
        System.out.println("[17] 行驶优先于充电状态");
        g = new EnergyGuard();
        EnergyGuard.Sample c1 = s(0, 50.0, 40); c1.chargeState = 1;
        EnergyGuard.Sample c2 = s(3000, 46.0, 40); c2.chargeState = 1;
        g.onSample(c1);
        ev = g.onSample(c2);
        ok(ev != null && EnergyGuard.T_DRIVE_DOWN.equals(ev.type), "drive_down priority");

        // [18] chargeState 未知(-1) → 回退旧趋势推断
        System.out.println("[18] chargeState 未知回退趋势");
        g = new EnergyGuard();
        for (int i = 0; i < 6; i++) g.onSample(s(i * 3000L, 90.0 + i * 0.02, 0));
        ok(g.charging(), "fallback trend inference still works");
        System.out.println("\n==== RESULT: pass=" + pass + " fail=" + fail + " ====");
        if (fail > 0) System.exit(1);
    }
}
