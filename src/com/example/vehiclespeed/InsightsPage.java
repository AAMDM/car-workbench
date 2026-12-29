package com.example.vehiclespeed;

import android.content.Context;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * C1 + C2 + C5：用车洞察页（左侧导航「洞察」）。
 *
 * 只读展示：行程周/月能耗聚合、等效满充循环账本、统一事件时间线。
 * 全部来自已落盘数据，零新采样、零网络、零常驻线程；页面可见时才刷新。
 */
public final class InsightsPage {

    private static MainActivity actRef;
    private static LinearLayout llRoot;
    private static TextView tvStats, tvCycles, tvTimeline;
    private static boolean visible;
    private static boolean byWeek = true;
    private static String timelineType = "";
    private static int timelineOffset;
    private static int cycleOffset;

    private InsightsPage() {
    }

    static void init(MainActivity act) {
        actRef = act;
        llRoot = (LinearLayout) act.findViewById(R.id.llInsight);
        if (llRoot == null) {
            return;
        }
        llRoot.removeAllViews();
        int pad = dp(act, 16);
        llRoot.setPadding(pad, pad, pad, dp(act, 24));

        TextView title = text(act, "用车洞察", 20f, R.color.text_primary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        llRoot.addView(title);
        llRoot.addView(text(act, "基于本地已有行程/能量记录聚合分析 · 不采集新数据、不联网",
                12f, R.color.text_quaternary, 4));

        // ---- C1：能耗聚合 ----
        LinearLayout c1 = card(act);
        c1.addView(text(act, "行程能耗聚合（C1）", 15f, R.color.text_primary));
        LinearLayout row1 = row(act);
        Button btnWeek = button(act, "按周统计");
        btnWeek.setOnClickListener(v -> {
            byWeek = true;
            refresh();
        });
        btnWeek.setLayoutParams(cell(act, 0));
        row1.addView(btnWeek);
        Button btnMonth = button(act, "按月统计");
        btnMonth.setOnClickListener(v -> {
            byWeek = false;
            refresh();
        });
        btnMonth.setLayoutParams(cell(act, 8));
        row1.addView(btnMonth);
        c1.addView(row1);
        tvStats = text(act, "—", 12f, R.color.text_secondary, 8);
        c1.addView(tvStats);
        c1.addView(text(act, TripStats.disclaimer(), 11f, R.color.text_quaternary, 6));
        llRoot.addView(c1);

        // ---- C2：充电循环 ----
        LinearLayout c2 = card(act);
        c2.addView(text(act, "充电循环账本（C2）", 15f, R.color.text_primary));
        Button btnCycleMore = button(act, "更多充电段");
        btnCycleMore.setOnClickListener(v -> {
            cycleOffset += 8;
            refresh();
        });
        btnCycleMore.setLayoutParams(lpTop(act, 6));
        c2.addView(btnCycleMore);
        tvCycles = text(act, "—", 12f, R.color.text_secondary, 8);
        c2.addView(tvCycles);
        c2.addView(text(act, ChargeCycleLedger.disclaimer(), 11f, R.color.text_quaternary, 6));
        llRoot.addView(c2);

        // ---- C5：事件时间线 ----
        LinearLayout c3 = card(act);
        c3.addView(text(act, "用车事件时间线（C5）", 15f, R.color.text_primary));
        LinearLayout row3 = row(act);
        String[] labels = {"全部", "行程", "能量", "配置"};
        String[] types = {"", EventTimeline.TYPE_TRIP, EventTimeline.TYPE_ENERGY, EventTimeline.TYPE_CONFIG};
        for (int i = 0; i < labels.length; i++) {
            final String t = types[i];
            Button b = button(act, labels[i]);
            b.setOnClickListener(v -> {
                timelineType = t;
                timelineOffset = 0;
                refresh();
            });
            b.setLayoutParams(cell(act, i == 0 ? 0 : 4));
            row3.addView(b);
        }
        c3.addView(row3);
        Button btnMore = button(act, "加载更多");
        btnMore.setOnClickListener(v -> {
            timelineOffset += EventTimeline.PAGE_SIZE;
            refresh();
        });
        btnMore.setLayoutParams(lpTop(act, 6));
        c3.addView(btnMore);
        tvTimeline = text(act, "—", 12f, R.color.text_secondary, 8);
        c3.addView(tvTimeline);
        llRoot.addView(c3);
    }

    static void setVisible(MainActivity act, boolean on) {
        visible = on;
        if (on) {
            refresh();
        }
    }

    /** 页面数据变更（导出/回滚等）后主动刷新 */
    static void refresh() {
        if (!visible || actRef == null || tvStats == null) {
            return;
        }
        final Context c = actRef;
        actRef.executor.execute(() -> {
            List<TripEngine.Trip> trips = TripStore.loadTrips(c);
            List<EnergyGuard.Event> events = EnergyStore.load(c);

            // C1
            List<TripStats.Item> items = new ArrayList<>();
            for (TripEngine.Trip t : trips) {
                if (t == null) {
                    continue;
                }
                items.add(new TripStats.Item(t.startWall, t.distanceKm, t.durationMs,
                        t.energyKwh, t.kwhPer100km, t.maxSpeedKmh));
            }
            List<TripStats.Group> groups = byWeek
                    ? TripStats.byWeek(items) : TripStats.byMonth(items);
            StringBuilder sb = new StringBuilder();
            if (groups.isEmpty()) {
                sb.append("暂无行程记录");
            } else {
                int count = Math.min(groups.size(), 12);
                for (int i = groups.size() - count; i < groups.size(); i++) {
                    sb.append(groups.get(i).brief()).append('\n');
                }
            }

            // C2：行程起止 SOC + 能量事件 SOC 组装时间序点
            List<ChargeCycleLedger.Point> pts = new ArrayList<>();
            for (TripEngine.Trip t : trips) {
                if (t == null) {
                    continue;
                }
                if (t.startWall > 0 && !Double.isNaN(t.socStart)) {
                    pts.add(new ChargeCycleLedger.Point(t.startWall, t.socStart, "trip"));
                }
                if (t.endWall > 0 && !Double.isNaN(t.socEnd)) {
                    pts.add(new ChargeCycleLedger.Point(t.endWall, t.socEnd, "trip"));
                }
            }
            for (EnergyGuard.Event e : events) {
                if (e == null) {
                    continue;
                }
                if (!Double.isNaN(e.socFrom)) {
                    pts.add(new ChargeCycleLedger.Point(e.wall, e.socFrom, "event"));
                }
                if (!Double.isNaN(e.socTo)) {
                    pts.add(new ChargeCycleLedger.Point(e.wall, e.socTo, "event"));
                }
            }
            List<ChargeCycleLedger.ChargeEvent> charges = ChargeCycleLedger.detect(pts);
            ChargeCycleLedger.Summary sum = ChargeCycleLedger.summarize(charges);
            StringBuilder cb = new StringBuilder(sum.brief());
            int cFrom = Math.min(cycleOffset, charges.size());
            int cTo = Math.min(charges.size(), cFrom + 8);
            for (int i = charges.size() - cTo; i < charges.size() - cFrom; i++) {
                cb.append('\n').append(charges.get(i).brief());
            }
            if (cTo < charges.size()) {
                cb.append("\n（点「更多充电段」查看更早记录）");
            }

            // C5：统一时间线
            List<EventTimeline.Entry> entries = new ArrayList<>();
            for (TripEngine.Trip t : trips) {
                if (t == null) {
                    continue;
                }
                entries.add(new EventTimeline.Entry(t.startWall, EventTimeline.TYPE_TRIP,
                        "行程开始", fmt1(t.socStart) + "%"));
                entries.add(new EventTimeline.Entry(t.endWall, EventTimeline.TYPE_TRIP,
                        "行程结束", fmt1(t.distanceKm) + "km / "
                                + fmt1(t.energyKwh) + "kWh"));
            }
            for (EnergyGuard.Event e : events) {
                if (e == null) {
                    continue;
                }
                entries.add(new EventTimeline.Entry(e.wall, EventTimeline.TYPE_ENERGY,
                        e.label == null ? e.type : e.label,
                        e.brief() == null ? "" : e.brief()));
            }
            for (File f : ConfigSnapshotStore.list(c)) {
                entries.add(new EventTimeline.Entry(f.lastModified(), EventTimeline.TYPE_CONFIG,
                        "配置快照", f.getName()));
            }
            List<EventTimeline.Entry> filtered =
                    EventTimeline.filter(EventTimeline.merge(entries), timelineType, 0, 0);
            String tl = EventTimeline.render(EventTimeline.page(filtered, timelineOffset,
                    EventTimeline.PAGE_SIZE));
            if (timelineOffset > 0 && filtered.size() <= timelineOffset) {
                tl = "已到最早记录";
            }

            final String fStats = sb.toString();
            final String fCycles = cb.toString();
            final String fTl = tl;
            actRef.ui.post(() -> {
                if (tvStats != null) tvStats.setText(fStats);
                if (tvCycles != null) tvCycles.setText(fCycles);
                if (tvTimeline != null) tvTimeline.setText(fTl);
            });
        });
    }

    // ---------------- 控件辅助（与 TripPage 同风格） ----------------

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    private static String fmt1(double v) {
        return Double.isNaN(v) || Double.isInfinite(v)
                ? "—" : String.format(java.util.Locale.US, "%.1f", v);
    }

    private static TextView text(Context c, String s, float size, int color) {
        return text(c, s, size, color, 0);
    }

    private static TextView text(Context c, String s, float size, int color, int topDp) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(c.getResources().getColor(color));
        if (topDp > 0) {
            t.setLayoutParams(lpTop(c, topDp));
        }
        return t;
    }

    private static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundResource(R.drawable.shape_card);
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        l.setLayoutParams(lpTop(c, 12));
        return l;
    }

    private static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setLayoutParams(lpTop(c, 8));
        return l;
    }

    private static LinearLayout.LayoutParams cell(Context c, int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(c, leftDp);
        return lp;
    }

    private static LinearLayout.LayoutParams lpTop(Context c, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    private static Button button(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }
}
