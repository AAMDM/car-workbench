package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v3.135 能量监测页（左侧导航：记录与监控 → 能量）。
 * 纯展示层：数据来自 EnergyMonitor（SOC / 充电态 / 事件缓存），操作经 EnergyMonitor 转发。
 */
public final class EnergyPage {

    private static MainActivity actRef;
    private static LinearLayout llRoot, llList;
    private static TextView tvStatus, tvLive, tvSummary;
    private static Button btnToggle, btnClear, btnFullRange;
    private static Button[] btnGears;
    private static boolean visible;
    private static Runnable ticker;
    private static String lastListSig = "";

    private EnergyPage() {
    }

    static void init(MainActivity act) {
        actRef = act;
        llRoot = (LinearLayout) act.findViewById(R.id.llEnergy);
        if (llRoot == null) {
            return;
        }
        llRoot.removeAllViews();
        int pad = dp(act, 16);
        llRoot.setPadding(pad, pad, pad, dp(act, 24));

        TextView title = text(act, "能量监测", 20f, R.color.text_primary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        llRoot.addView(title);
        TextView sub = text(act,
                "数据均来自车机属性：SOC(HZ_STATE_CHARGE)、车速(HZ_SPEED_STATUS)、充电状态(HZ_CHARGE_STATE)；"
                        + "按条件启动监测并告警 · 记录仅存本机",
                12f, R.color.text_quaternary);
        sub.setLayoutParams(lpTop(4, act));
        llRoot.addView(sub);

        // ---- 状态卡 ----
        LinearLayout c1 = card(act);
        tvStatus = text(act, "状态：—", 16f, R.color.text_primary);
        tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
        c1.addView(tvStatus);
        tvLive = text(act, "—", 13f, R.color.text_secondary);
        tvLive.setLayoutParams(lpTop(4, act));
        c1.addView(tvLive);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(lpTop(10, act));
        btnToggle = button(act, "监测：开");
        btnToggle.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnToggle);
        btnClear = button(act, "清空记录");
        LinearLayout.LayoutParams lpClear = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpClear.leftMargin = dp(act, 8);
        btnClear.setLayoutParams(lpClear);
        row.addView(btnClear);
        c1.addView(row);

        // ---- v3.138 监测窗口配置：放电阈值三档 + 全区间开关 ----
        TextView winTitle = text(act, "放电监测阈值（SOC ≤ 阈值时启动放电跳电监测）",
                12f, R.color.text_secondary);
        winTitle.setLayoutParams(lpTop(12, act));
        c1.addView(winTitle);

        LinearLayout gearRow = new LinearLayout(act);
        gearRow.setOrientation(LinearLayout.HORIZONTAL);
        gearRow.setLayoutParams(lpTop(6, act));
        btnGears = new Button[EnergyGuard.DISCHARGE_WINDOW_GEARS.length];
        for (int i = 0; i < EnergyGuard.DISCHARGE_WINDOW_GEARS.length; i++) {
            final double gear = EnergyGuard.DISCHARGE_WINDOW_GEARS[i];
            Button b = button(act, String.format(Locale.US, "%.0f%%", gear));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                lp.leftMargin = dp(act, 8);
            }
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (actRef == null) {
                        return;
                    }
                    EnergyMonitor.setDischargeSoc(actRef, gear);
                    refreshControls();
                    updateLive();
                }
            });
            btnGears[i] = b;
            gearRow.addView(b);
        }
        c1.addView(gearRow);

        btnFullRange = button(act, "全区间监测：关");
        btnFullRange.setLayoutParams(lpTop(8, act));
        c1.addView(btnFullRange);

        TextView hint = text(act,
                "启动条件：①充电时且 SOC ≥ "
                        + String.format(Locale.US, "%.0f", EnergyGuard.CHARGE_WINDOW_MIN_SOC)
                        + "% 启动充电跳电监测；②放电时且 SOC ≤ 所选阈值启动放电跳电监测。"
                        + "窗口外只跟踪充放电状态、不判定不告警（5 秒采样）；窗口内 2 秒采样。"
                        + "判定规则：相邻采样 SOC 变化 ≥ "
                        + String.format(Locale.US, "%.0f", EnergyGuard.MIN_JUMP_PCT)
                        + " 个点且速率 ≥ "
                        + String.format(Locale.US, "%.2f", EnergyGuard.RATE_LIMIT_PCT_S)
                        + "%/s 视为异常跳电；间隔超过 8 秒（进程挂起/断流）不做判定；"
                        + "同类事件 60 秒内不重复告警。仅监测「瞬间跳变」，缓慢衰减不在本模块范围。",
                11f, R.color.text_quaternary);
        hint.setLayoutParams(lpTop(8, act));
        c1.addView(hint);
        llRoot.addView(c1);

        // ---- 汇总卡 ----
        LinearLayout c2 = card(act);
        tvSummary = text(act, "累计异常：0 次", 13f, R.color.text_secondary);
        c2.addView(tvSummary);
        llRoot.addView(c2);

        // ---- 事件列表 ----
        TextView listTitle = text(act, "异常记录", 15f, R.color.text_primary);
        listTitle.setTypeface(Typeface.DEFAULT_BOLD);
        listTitle.setLayoutParams(lpTop(16, act));
        llRoot.addView(listTitle);

        llList = new LinearLayout(act);
        llList.setOrientation(LinearLayout.VERTICAL);
        llList.setLayoutParams(lpTop(6, act));
        llRoot.addView(llList);

        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (actRef == null) {
                    return;
                }
                boolean next = !EnergyStore.enabled(actRef);
                EnergyMonitor.setEnabled(actRef, next);
                refreshControls();
                updateLive();
            }
        });
        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (actRef != null) {
                    confirmClear(actRef);
                }
            }
        });
        btnFullRange.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (actRef == null) {
                    return;
                }
                EnergyMonitor.setFullRange(actRef, !EnergyMonitor.fullRange(actRef));
                refreshControls();
                updateLive();
            }
        });

        refreshControls();
        updateLive();
        lastListSig = "";
        renderListIfChanged();
    }

    static void setVisible(MainActivity act, boolean vis) {
        visible = vis;
        if (act != null) {
            actRef = act;
        }
        if (llRoot == null) {
            return;
        }
        if (vis) {
            EnergyMonitor.dismissNotification(actRef);
            refreshControls();
            updateLive();
            lastListSig = "";
            renderListIfChanged();
            startTick();
        } else {
            stopTick();
        }
    }

    private static void startTick() {
        stopTick();
        ticker = new Runnable() {
            @Override
            public void run() {
                if (!visible || actRef == null) {
                    return;
                }
                updateLive();
                renderListIfChanged();
                AppCore.ui.postDelayed(this, 1000L);
            }
        };
        AppCore.ui.post(ticker);
    }

    private static void stopTick() {
        if (ticker != null) {
            AppCore.ui.removeCallbacks(ticker);
            ticker = null;
        }
    }

    private static void refreshControls() {
        if (actRef == null || btnToggle == null) {
            return;
        }
        btnToggle.setText("监测：" + (EnergyStore.enabled(actRef) ? "开" : "关"));
        // v3.138：放电阈值三档高亮当前档 + 全区间开关文案
        if (btnGears != null) {
            double cur = EnergyMonitor.dischargeSoc(actRef);
            for (int i = 0; i < btnGears.length; i++) {
                double gear = EnergyGuard.DISCHARGE_WINDOW_GEARS[i];
                boolean on = Math.abs(gear - cur) < 1e-3;
                btnGears[i].setText(String.format(Locale.US, "%s%.0f%%", on ? "✓ " : "", gear));
                btnGears[i].setEnabled(!on);
            }
        }
        if (btnFullRange != null) {
            btnFullRange.setText("全区间监测："
                    + (EnergyMonitor.fullRange(actRef) ? "开（不限 SOC 窗口）" : "关（仅按窗口条件）"));
        }
    }

    private static void updateLive() {
        if (actRef == null || tvStatus == null) {
            return;
        }
        boolean on = EnergyStore.enabled(actRef);
        boolean bridge = AppCore.bridge != null;
        double soc = EnergyMonitor.currentSoc();
        boolean charging = EnergyMonitor.isCharging();
        int win = EnergyMonitor.currentWindow();
        boolean inWindow = win != EnergyGuard.WIN_NONE;
        tvStatus.setText("状态："
                + (!on ? "监测已关闭"
                : inWindow ? "监测中（" + EnergyGuard.windowLabel(win) + " · 2 秒采样）"
                : "待机（窗口外 · 5 秒采样）"));
        tvStatus.setTextColor(actRef.getResources().getColor(
                on ? R.color.c_success : R.color.text_primary, actRef.getTheme()));
        StringBuilder sb = new StringBuilder();
        sb.append("当前 SOC：").append(Double.isNaN(soc)
                ? "—" : String.format(Locale.US, "%.1f%%", soc));
        sb.append(" · SOC 趋势：").append(charging ? "上升（充电态）" : "未上升");
        int cs = EnergyMonitor.lastChargeState();
        sb.append(" · 车机 HZ_CHARGE_STATE 原值：").append(chargeStateLabel(cs));
        long t = EnergyMonitor.lastSampleWall();
        if (t > 0) {
            sb.append(" · 最近采样 ").append(fmtHms(t));
        }
        sb.append('\n');
        sb.append("充电监测：").append(win == EnergyGuard.WIN_CHARGE || win == EnergyGuard.WIN_FULL
                ? "已启动" : "未启动（需充电且 SOC ≥ "
                + String.format(Locale.US, "%.0f", EnergyGuard.CHARGE_WINDOW_MIN_SOC) + "%）");
        sb.append(" · 放电监测：").append(win == EnergyGuard.WIN_DISCHARGE || win == EnergyGuard.WIN_FULL
                ? "已启动" : "未启动（需放电且 SOC ≤ "
                + String.format(Locale.US, "%.0f", EnergyMonitor.dischargeSoc(actRef)) + "%）");
        sb.append('\n');
        if (!bridge) {
            sb.append("引擎未连接：连接引擎后才能读取 SOC / 车速。");
        } else if (!on) {
            sb.append("已关闭监测（不采样、不告警），点击「监测：关」重新开启。");
        } else {
            sb.append("命中窗口的异常跳变会立即写入记录并弹出系统通知（同类 60 秒内不重复告警）；")
                    .append("窗口外的跳变只跟踪不告警（累计 ")
                    .append(EnergyMonitor.outsideSkipped())
                    .append(" 次）。");
        }
        tvLive.setText(sb.toString());
    }

    private static void renderListIfChanged() {
        List<EnergyGuard.Event> evs = EnergyMonitor.eventsSnapshot();
        String sig = evs.size() + "|" + (evs.isEmpty() ? 0 : evs.get(0).wall);
        if (sig.equals(lastListSig)) {
            return;
        }
        lastListSig = sig;
        renderList(evs);
    }

    private static void renderList(List<EnergyGuard.Event> evs) {
        if (actRef == null || llList == null) {
            return;
        }
        llList.removeAllViews();
        if (tvSummary != null) {
            tvSummary.setText(evs.isEmpty()
                    ? "累计异常：0 次"
                    : String.format(Locale.US, "累计异常：%d 次（保留最近 %d 条）",
                    evs.size(), EnergyStore.MAX_EVENTS));
        }
        if (btnClear != null) {
            btnClear.setEnabled(!evs.isEmpty());
        }
        if (evs.isEmpty()) {
            TextView empty = text(actRef,
                    "暂无异常记录。当命中监测窗口的 SOC 出现瞬间跳变"
                            + "（如充电中 98%→100%、放电中 15%→10%）时自动记录并告警。",
                    13f, R.color.text_quaternary);
            empty.setLayoutParams(lpTop(4, actRef));
            llList.addView(empty);
            return;
        }
        for (EnergyGuard.Event e : evs) {
            addEventItem(actRef, e);
        }
    }

    private static void addEventItem(final MainActivity act, final EnergyGuard.Event e) {
        LinearLayout c = card(act);
        int p = dp(act, 12);
        c.setPadding(p, dp(act, 10), p, dp(act, 10));

        TextView l1 = text(act, fmtTime(e.wall) + " · " + e.label, 13f, R.color.text_primary);
        c.addView(l1);

        TextView l2 = text(act, String.format(Locale.US,
                "SOC %.0f%% → %.0f%%（%+.1f%% / %.1fs，%.2f%%/s）",
                e.socFrom, e.socTo, e.deltaPct, e.windowMs / 1000.0, e.ratePctPerSec),
                12f, R.color.text_secondary);
        l2.setLayoutParams(lpTop(3, act));
        c.addView(l2);

        StringBuilder ctx = new StringBuilder("场景：")
                .append(e.context == null || e.context.isEmpty() ? "—" : e.context)
                .append(" · ").append(EnergyGuard.windowLabel(e.window))
                .append(" · 速率阈 ").append(fmtThreshold());
        if (e.chargeStateRaw >= 0) {
            ctx.append(" · 车机充电状态原值 ").append(e.chargeStateRaw);
            if (e.chargeStateConflict) {
                ctx.append("（与趋势推断分歧）");
            }
        }
        if (e.suppressedBefore > 0) {
            ctx.append(" · 此前冷却期内抑制 ").append(e.suppressedBefore).append(" 次");
        }
        TextView l3 = text(act, ctx.toString(), 12f, R.color.text_tertiary);
        l3.setLayoutParams(lpTop(3, act));
        c.addView(l3);

        llList.addView(c);
    }

    /**
     * v3.137：仅显示原值与"未验证"提示，不再断言枚举含义。
     * v3.139：该属性已确认存在于真机 VHAL（0x21400618，READ_WRITE/ON_CHANGE），
     * 但外部资料同样未给出枚举语义，故继续只显示原值、仅作佐证。
     */
    private static String chargeStateLabel(int raw) {
        if (raw < 0) {
            return "—（车机未提供）";
        }
        return raw + "（属性存在，枚举语义未验证，仅作佐证）";
    }

    private static String fmtThreshold() {
        return String.format(Locale.US, "%.2f%%/s", EnergyGuard.RATE_LIMIT_PCT_S);
    }

    private static void confirmClear(final MainActivity act) {
        if (EnergyMonitor.eventsSnapshot().isEmpty()) {
            toast(act, "暂无异常记录");
            return;
        }
        new AlertDialog.Builder(act)
                .setTitle("清空异常记录")
                .setMessage("将删除全部能量异常历史记录，确定？")
                .setPositiveButton("清空", (d, w) -> {
                    EnergyMonitor.clearEvents(act);
                    lastListSig = "";
                    renderListIfChanged();
                    toast(act, "异常记录已清空");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 小工具 ----------------

    private static int dp(Context c, int v) {
        return (int) (c.getResources().getDisplayMetrics().density * v + 0.5f);
    }

    private static TextView text(Context c, String s, float sp, int colorRes) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(c.getResources().getColor(colorRes, c.getTheme()));
        return t;
    }

    private static Button button(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }

    private static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundResource(R.drawable.shape_card);
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        l.setLayoutParams(lpTop(12, c));
        return l;
    }

    private static LinearLayout.LayoutParams lpTop(int topDp, Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    private static void toast(Context c, String msg) {
        try {
            Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignore) {
        }
    }

    private static String fmtTime(long ms) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(ms));
        } catch (Throwable t) {
            return "—";
        }
    }

    private static String fmtHms(long ms) {
        try {
            return new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ms));
        } catch (Throwable t) {
            return "—";
        }
    }
}
