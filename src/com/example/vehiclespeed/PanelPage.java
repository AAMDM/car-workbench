package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v2.93 面板快捷卡（自 MainActivity 机械迁出，逻辑零改动）。
 * 手动置顶规则的快捷执行卡（listRules/triggerRule 专用线程）。
 */
public final class PanelPage {

    private PanelPage() {
    }

    /** v1.37 快捷任务专用 IO 线程（listRules/triggerRule 跨进程调用不占主 executor） */
    static final ExecutorService EX_QUICK = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "quick-task");
        t.setDaemon(true);
        return t;
    });

static void loadQuickCards(MainActivity act) {
        IVehicleBridge b = act.bridge;
        if (b == null) {
            return; // 未连接：保留初始引导文案
        }
        EX_QUICK.execute(() -> {
            String json;
            try {
                json = b.listRules();
            } catch (Throwable t) {
                return; // 静默：卡片维持上次状态
            }
            if (json == null || json.contains("\"error\"")) {
                act.runOnUiThread(() -> act.tvQuickHint.setText("规则列表获取失败：引擎未就绪"));
                return;
            }
            ArrayList<RuleEngine.Rule> rules;
            try {
                rules = RuleEngine.parseRuleArray(json);
            } catch (Throwable t) {
                return;
            }
            ArrayList<RuleEngine.Rule> pinned = new ArrayList<>();
            for (RuleEngine.Rule r : rules) {
                if (r.manual && r.pinned) {
                    pinned.add(r);
                }
            }
            final ArrayList<RuleEngine.Rule> items = pinned;
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.llQuick == null) {
                    return;
                }
                act.llQuick.removeAllViews();
                act.tvQuickHint.setVisibility(items.isEmpty()
                        ? View.VISIBLE : View.GONE);
                // v3.29：8 列网格（一排 8 个，窄字截断；超过 8 个自动换行）
                android.widget.GridLayout grid = new android.widget.GridLayout(act);
                grid.setColumnCount(8);
                grid.setOrientation(android.widget.GridLayout.HORIZONTAL);
                float den = act.getResources().getDisplayMetrics().density;
                for (RuleEngine.Rule r : items) {
                    android.widget.Button btn = new android.widget.Button(act);
                    btn.setText(r.name + (r.enabled ? "" : "✕"));
                    btn.setTextSize(11);
                    btn.setAllCaps(false);
                    btn.setSingleLine(true);
                    btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    android.widget.GridLayout.LayoutParams glp =
                            new android.widget.GridLayout.LayoutParams();
                    glp.columnSpec = android.widget.GridLayout.spec(
                            android.widget.GridLayout.UNDEFINED, 1f);
                    glp.width = 0;
                    glp.height = (int) (34 * den);
                    glp.topMargin = (int) (4 * den);
                    glp.leftMargin = (int) (2 * den);
                    glp.rightMargin = (int) (2 * den);
                    btn.setOnClickListener(v -> confirmRunRule(act, r));
                    grid.addView(btn, glp);
                }
                act.llQuick.addView(grid);
            });
        });
    }

    /** v1.37 快捷任务执行：二次确认 -> triggerRule -> 按结果气泡提示 */
    static void confirmRunRule(MainActivity act, RuleEngine.Rule r) {
        IVehicleBridge b = act.bridge;
        if (b == null) {
            act.toast("服务未连接");
            return;
        }
        if (!r.enabled) {
            act.toast("规则已禁用，先在工作流列表启用");
            return;
        }
        new AlertDialog.Builder(act)
                .setTitle("执行快捷任务")
                .setMessage("确定执行「" + r.name + "」？")
                .setPositiveButton("执行", (d, w) -> EX_QUICK.execute(() -> {
                    String res;
                    try {
                        res = b.triggerRule(r.name);
                    } catch (Throwable t) {
                        act.runOnUiThread(() -> act.toast("✗ 执行失败: " + t.getMessage()));
                        return;
                    }
                    final boolean ok = res != null && res.contains("\"ok\":true");
                    final String msg;
                    if (res != null && res.contains("\"timeout\":true")) {
                        msg = "⏳ 已下发（含长延时，后台执行中）";
                    } else if (res != null && res.contains("\"fails\":0")) {
                        msg = "✓ 已执行「" + r.name + "」";
                    } else if (ok) {
                        msg = "⚠ 已执行，部分动作失败，详见引擎记录";
                    } else {
                        msg = "✗ " + (res == null ? "未知错误" : res.replaceAll("[{}\"]", " "));
                    }
                    act.runOnUiThread(() -> act.toast(msg));
                }))
                .setNegativeButton("取消", null)
                .show();
    }
}
