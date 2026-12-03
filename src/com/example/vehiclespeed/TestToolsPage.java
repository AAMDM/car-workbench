package com.example.vehiclespeed;

import android.widget.Button;
import android.widget.TextView;

/** v3.57 工具页测试卡：KTV 模式（settings 读写）+ AVAS 限速解除（引擎循环）。
 *
 * 纯测试功能，刻意保持最简：
 * - KTV：开/关写 settings global android.car.HOZON_KTV_MODE，另有「读取状态」手动查询
 *   （按用户要求：不进页自动读）
 * - AVAS：解除/恢复走引擎 avasLimiterStart/Stop（rawCall 测试直调口），
 *   不持久——引擎/车机重启后回到未解除态
 */
public final class TestToolsPage {

    private TestToolsPage() {
    }

    static TextView tvKtvStatus, tvAvasStatus;

    static void init(MainActivity act) {
        tvKtvStatus = (TextView) act.findViewById(R.id.tvKtvStatus);
        tvAvasStatus = (TextView) act.findViewById(R.id.tvAvasStatus);
        ((Button) act.findViewById(R.id.btnKtvOn)).setOnClickListener(v -> ktvSet("1"));
        ((Button) act.findViewById(R.id.btnKtvOff)).setOnClickListener(v -> ktvSet("0"));
        ((Button) act.findViewById(R.id.btnKtvGet)).setOnClickListener(v -> ktvGet());
        ((Button) act.findViewById(R.id.btnAvasRelease)).setOnClickListener(v -> avas("avasLimiterStart"));
        ((Button) act.findViewById(R.id.btnAvasRestore)).setOnClickListener(v -> avas("avasLimiterStop"));
        tvKtvStatus.setText("KTV 模式：点「读取状态」查询");
        tvAvasStatus.setText("限速：未解除（手动功能，重启后失效）");
    }

    // ---------------- KTV 模式（走 AIDL shell，Shizuku/ADB 通道都支持） ----------------

    private static void ktvSet(String val) {
        shellCmd("settings put global android.car.HOZON_KTV_MODE " + val,
                r -> AppCore.log("[KTV] 写入 " + val + " 完成"
                        + (r.optInt("exit", -1) == 0 ? "" : "（exit=" + r.optInt("exit") + "，可能被拒绝）")));
    }

    private static void ktvGet() {
        shellCmd("settings get global android.car.HOZON_KTV_MODE", r -> {
            String out = r.optString("out", "").trim();
            String label;
            if ("1".equals(out)) {
                label = "开";
            } else if ("0".equals(out)) {
                label = "关";
            } else if (out.isEmpty() || "null".equals(out)) {
                label = "未设置";
            } else {
                label = out;
            }
            tvKtvStatus.setText("KTV 模式：" + label);
            AppCore.log("[KTV] 当前值 = " + (out.isEmpty() ? "（空）" : out));
        });
    }

    /** shell 通用执行（后台线程；res={"ok","exit","out"} 或 {"error"}） */
    private interface JsonFn {
        void run(org.json.JSONObject r);
    }

    private static void shellCmd(String cmd, JsonFn fn) {
        if (!ensureBridge()) {
            return;
        }
        AppCore.exe.execute(() -> {
            try {
                org.json.JSONObject r = new org.json.JSONObject(AppCore.bridge.shell(cmd));
                if (r.has("error")) {
                    AppCore.log("✗ shell 失败: " + r.optString("error"));
                    return;
                }
                AppCore.ui.post(() -> fn.run(r));
            } catch (Throwable t) {
                AppCore.log("✗ shell 异常: " + t.getMessage());
            }
        });
    }

    // ---------------- AVAS 限速解除（rawCall 测试直调口，仅 ADB 引擎通道） ----------------

    private static void avas(String method) {
        if (!(AppCore.bridge instanceof SocketBridge)) {
            AppCore.log("✗ AVAS 功能需要 ADB 引擎通道（当前连接不支持）");
            return;
        }
        if (!ensureBridge()) {
            return;
        }
        AppCore.exe.execute(() -> {
            try {
                org.json.JSONObject r = new org.json.JSONObject(
                        ((SocketBridge) AppCore.bridge).rawCall(method));
                AppCore.ui.post(() -> applyAvasResult(method, r));
            } catch (Throwable t) {
                AppCore.log("✗ AVAS 调用失败: " + t.getMessage());
            }
        });
    }

    private static void applyAvasResult(String method, org.json.JSONObject r) {
        if (r.has("error")) {
            AppCore.log("✗ [AVAS] " + r.optString("error")
                    + "（tinymix 控件名/语法不符时在此排查）");
            return;
        }
        if ("avasLimiterStart".equals(method)) {
            if (r.optBoolean("already")) {
                tvAvasStatus.setText("限速：解除中（已持续 " + r.optLong("minutes", 0) + " 分钟）");
            } else {
                String s = r.optString("origSpeed", "");
                String g = r.optString("origGear", "");
                tvAvasStatus.setText("限速：解除中（原值 Speed="
                        + (s.isEmpty() ? "?" : s) + " Gear=" + (g.isEmpty() ? "?" : g) + "）");
                AppCore.log("[AVAS] 循环已启动，每秒重写 Avas_Speed 0 / Avas_Gear 1000（原值 "
                        + (s.isEmpty() ? "未读到" : s) + " / " + (g.isEmpty() ? "未读到" : g) + "）");
            }
        } else if ("avasLimiterStop".equals(method)) {
            if (r.optBoolean("idle")) {
                tvAvasStatus.setText("限速：未解除（本就未在解除中）");
            } else {
                tvAvasStatus.setText("限速：未解除（已恢复原值）");
                AppCore.log("[AVAS] 循环已停止"
                        + (r.optBoolean("restored") ? "，原值已写回" : "（无原值记录，仅停止循环）"));
            }
        }
    }

    private static boolean ensureBridge() {
        if (!AppCore.bound || AppCore.bridge == null) {
            AppCore.log("引擎未连接，请先连接引擎");
            return false;
        }
        return true;
    }
}
