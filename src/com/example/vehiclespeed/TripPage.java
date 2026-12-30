package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v3.134 行车行程记录页（左侧导航：记录与监控 → 行程）。
 *
 * 纯展示层：数据来自 TripRecorder（进行中/历史缓存），操作经 TripRecorder 转发；
 * 不直接读写文件、不直接访问引擎桥。
 * 页面可见时 1s 刷新实时状态；不可见时停 ticker（省电）。
 */
public final class TripPage {

    private static MainActivity actRef;
    private static LinearLayout llRoot;
    private static LinearLayout llList;
    private static TextView tvStatus, tvLive, tvSummary;
    private static Button btnAuto, btnEnd, btnCap, btnClear;
    private static boolean visible;
    private static Runnable ticker;
    private static String lastListSig = "";

    private TripPage() {
    }

    // ---------------- 生命周期 ----------------

    static void init(MainActivity act) {
        actRef = act;
        llRoot = (LinearLayout) act.findViewById(R.id.llTrip);
        if (llRoot == null) {
            return;
        }
        llRoot.removeAllViews();
        int pad = dp(act, 16);
        llRoot.setPadding(pad, pad, pad, dp(act, 24));

        // ---- 标题 ----
        TextView title = text(act, "行车行程", 20f, R.color.text_primary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        llRoot.addView(title);
        TextView sub = text(act,
                "自动记录每次行驶的里程、时长、速度与电耗 · 数据仅存本机，不上传",
                12f, R.color.text_quaternary);
        sub.setLayoutParams(lpTop(4, act));
        llRoot.addView(sub);

        // ---- 状态卡 ----
        LinearLayout c1 = card(act);
        tvStatus = text(act, "状态：未在行驶", 16f, R.color.text_primary);
        tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
        c1.addView(tvStatus);
        tvLive = text(act, "—", 13f, R.color.text_secondary);
        tvLive.setLayoutParams(lpTop(4, act));
        c1.addView(tvLive);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(lpTop(10, act));
        btnAuto = button(act, "自动记录：开");
        btnAuto.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnAuto);
        btnEnd = button(act, "结束当前行程");
        LinearLayout.LayoutParams lpEnd = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpEnd.leftMargin = dp(act, 8);
        btnEnd.setLayoutParams(lpEnd);
        row.addView(btnEnd);
        c1.addView(row);

        btnCap = button(act, "电池容量");
        btnCap.setLayoutParams(lpTop(6, act));
        c1.addView(btnCap);

        TextView hint = text(act,
                "数据来源：车速/SOC/档位/电源通过车辆属性接口（getRawProp）从车机读取（已验证）；"
                        + "里程(ODO)单位已确认为 km；剩余电量/油量/油耗/电池容量为车机属性，"
                        + "但单位与枚举语义仍无依据，页面显示原始值供核对，未验证前以估算兜底；"
                        + "平均车速 = 里程 ÷ 时长；轨迹不采集（车辆属性无经纬度）。",
                11f, R.color.text_quaternary);
        hint.setLayoutParams(lpTop(8, act));
        c1.addView(hint);
        llRoot.addView(c1);

        // ---- 累计卡 ----
        LinearLayout c2 = card(act);
        LinearLayout row2 = new LinearLayout(act);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        tvSummary = text(act, "累计：暂无行程记录", 13f, R.color.text_secondary);
        tvSummary.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(tvSummary);
        btnClear = button(act, "清空历史");
        row2.addView(btnClear);
        c2.addView(row2);
        llRoot.addView(c2);

        // ---- 历史列表 ----
        TextView listTitle = text(act, "历史行程", 15f, R.color.text_primary);
        listTitle.setTypeface(Typeface.DEFAULT_BOLD);
        listTitle.setLayoutParams(lpTop(16, act));
        llRoot.addView(listTitle);

        llList = new LinearLayout(act);
        llList.setOrientation(LinearLayout.VERTICAL);
        llList.setLayoutParams(lpTop(6, act));
        llRoot.addView(llList);

        // ---- 事件 ----
        btnAuto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (actRef == null) {
                    return;
                }
                boolean next = !TripStore.autoEnabled(actRef);
                TripRecorder.setAutoEnabled(actRef, next);
                refreshControls();
                updateLive();
            }
        });
        btnEnd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (actRef == null) {
                    return;
                }
                if (!TripRecorder.isRunning()) {
                    toast(actRef, "当前没有进行中的行程");
                    return;
                }
                TripRecorder.forceEnd(actRef);
                toast(actRef, "已结束当前行程");
                AppCore.ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateLive();
                        lastListSig = "";
                        renderListIfChanged();
                    }
                }, 300L);
            }
        });
        btnCap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (actRef != null) {
                    showCapacityDialog(actRef);
                }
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

        refreshControls();
        updateLive();
        lastListSig = "";
        renderListIfChanged();
    }

    /** showPage 切页时调用：可见则刷新并启动 1s ticker，不可见停 ticker。 */
    static void setVisible(MainActivity act, boolean vis) {
        visible = vis;
        if (act != null) {
            actRef = act;
        }
        if (llRoot == null) {
            return;
        }
        if (vis) {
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

    // ---------------- 状态区刷新 ----------------

    private static void refreshControls() {
        if (actRef == null || btnAuto == null) {
            return;
        }
        boolean auto = TripStore.autoEnabled(actRef);
        btnAuto.setText("自动记录：" + (auto ? "开" : "关"));
        btnEnd.setVisibility(TripRecorder.isRunning() ? View.VISIBLE : View.GONE);
        String src = TripStore.capacitySource(actRef);
        String srcLabel = "manual".equals(src) ? "手动覆盖"
                : ("vehicle".equals(src) ? "车机读取" : "内置默认");
        btnCap.setText(String.format(Locale.US,
                "电池容量：%.1f kWh（%s）", TripStore.effectiveCapacityKwh(actRef), srcLabel));
    }

    private static void updateLive() {
        if (actRef == null || tvStatus == null) {
            return;
        }
        boolean running = TripRecorder.isRunning();
        TripEngine.Trip cur = TripRecorder.currentTrip();
        boolean bridge = AppCore.bridge != null;
        if (running && cur != null) {
            tvStatus.setText("状态：记录中");
            tvStatus.setTextColor(actRef.getResources().getColor(
                    R.color.c_success, actRef.getTheme()));
            String soc = Double.isNaN(cur.socStart) ? "SOC —"
                    : String.format(Locale.US, "SOC %.0f%% → %.0f%%", cur.socStart, cur.socEnd);
            tvLive.setText(String.format(Locale.US,
                    "已行驶 %.2f km · 时长 %s · 均速 %.1f km/h · 最高 %.0f km/h\n%s · 电耗 %s kWh",
                    cur.distanceKm, dur(cur.durationMs), cur.avgSpeedKmh, cur.maxSpeedKmh,
                    soc, Double.isNaN(cur.energyKwh) ? "—" : String.format(Locale.US, "%.2f", cur.energyKwh)));
        } else {
            tvStatus.setText("状态：未在行驶"
                    + (bridge ? "（等待车辆起步）" : "（引擎未连接，无法读取车速）"));
            tvStatus.setTextColor(actRef.getResources().getColor(
                    R.color.text_primary, actRef.getTheme()));
            tvLive.setText(bridge
                    ? "自动记录开启时，车速 ≥ 3 km/h 且非 P 档将自动开始记录。"
                    : "引擎未连接：连接引擎后才能读取车速 / SOC / 档位。");
        }
        if (btnEnd != null) {
            btnEnd.setVisibility(running ? View.VISIBLE : View.GONE);
        }
    }

    // ---------------- 历史列表 ----------------

    private static void renderListIfChanged() {
        List<TripEngine.Trip> trips = TripRecorder.tripsSnapshot();
        String sig = trips.size() + "|" + (trips.isEmpty() ? 0 : trips.get(0).startWall);
        if (sig.equals(lastListSig)) {
            return;
        }
        lastListSig = sig;
        renderList(trips);
    }

    private static void renderList(List<TripEngine.Trip> trips) {
        if (actRef == null || llList == null) {
            return;
        }
        llList.removeAllViews();
        double totalKm = 0;
        double totalEnergy = 0;
        boolean anyEnergy = false;
        for (TripEngine.Trip t : trips) {
            totalKm += t.distanceKm;
            if (!Double.isNaN(t.energyKwh)) {
                totalEnergy += t.energyKwh;
                anyEnergy = true;
            }
        }
        if (tvSummary != null) {
            if (trips.isEmpty()) {
                tvSummary.setText("累计：暂无行程记录");
            } else {
                tvSummary.setText(String.format(Locale.US, "共 %d 次 · 累计 %.1f km · 累计电耗 %s",
                        trips.size(), totalKm,
                        anyEnergy ? String.format(Locale.US, "%.2f kWh", totalEnergy) : "—"));
            }
        }
        if (btnClear != null) {
            btnClear.setEnabled(!trips.isEmpty());
        }
        if (trips.isEmpty()) {
            TextView empty = text(actRef,
                    "暂无行程记录。车辆行驶（车速 ≥ 3 km/h、非 P 档）后将自动生成。",
                    13f, R.color.text_quaternary);
            empty.setLayoutParams(lpTop(4, actRef));
            llList.addView(empty);
            return;
        }
        for (TripEngine.Trip t : trips) {
            addTripItem(actRef, t);
        }
    }

    private static void addTripItem(final MainActivity act, final TripEngine.Trip t) {
        LinearLayout c = card(act);
        int p = dp(act, 12);
        c.setPadding(p, dp(act, 10), p, dp(act, 10));
        c.setClickable(true);

        TextView l1 = text(act, fmtTime(t.startWall) + " → " + fmtTime(t.endWall)
                + " · " + dur(t.durationMs), 13f, R.color.text_primary);
        c.addView(l1);

        TextView l2 = text(act, String.format(Locale.US,
                "里程 %.2f km · 均速 %.1f km/h · 最高 %.0f km/h",
                t.distanceKm, t.avgSpeedKmh, t.maxSpeedKmh), 12f, R.color.text_secondary);
        l2.setLayoutParams(lpTop(3, act));
        c.addView(l2);

        String e3;
        if (Double.isNaN(t.energyKwh)) {
            e3 = "电耗 —（无 SOC 数据）";
        } else if (Double.isNaN(t.kwhPer100km)) {
            e3 = String.format(Locale.US, "电耗 %.2f kWh", t.energyKwh);
        } else {
            e3 = String.format(Locale.US, "电耗 %.2f kWh · %.1f kWh/100km",
                    t.energyKwh, t.kwhPer100km);
        }
        String soc = Double.isNaN(t.socStart) ? ""
                : String.format(Locale.US, " · SOC %.0f%%→%.0f%%", t.socStart, t.socEnd);
        TextView l3 = text(act, e3 + soc, 12f, R.color.text_tertiary);
        l3.setLayoutParams(lpTop(3, act));
        c.addView(l3);

        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDetail(act, t);
            }
        });
        c.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                confirmDelete(act, t);
                return true;
            }
        });
        llList.addView(c);
    }

    // ---------------- 弹窗 ----------------

    private static void showDetail(MainActivity act, TripEngine.Trip t) {
        String soc = Double.isNaN(t.socStart) ? "—"
                : String.format(Locale.US, "%.0f%% → %.0f%%", t.socStart, t.socEnd);
        String energy = Double.isNaN(t.energyKwh) ? "—"
                : String.format(Locale.US, "%.2f kWh（%s）", t.energyKwh,
                Double.isNaN(t.kwhPer100km) ? "—" : String.format(Locale.US, "%.1f kWh/100km", t.kwhPer100km));
        String energySrc = Double.isNaN(t.energyKwh) ? ""
                : ("bms".equals(t.energySource) ? " · 车机剩余电量差（单位待实车标定）" : " · SOC×容量估算");
        StringBuilder sb = new StringBuilder();
        sb.append("开始：").append(fmtFull(t.startWall)).append('\n');
        sb.append("结束：").append(fmtFull(t.endWall)).append('\n');
        sb.append("时长：").append(dur(t.durationMs))
                .append("（其中行驶 ").append(dur(t.movingMs)).append("）\n");
        sb.append("里程：").append(f2(t.distanceKm)).append(" km（")
                .append("odo".equals(t.distanceSource) ? "仪表 ODO 里程" : "车速积分估算")
                .append("）\n");
        if (!Double.isNaN(t.odoStart) && !Double.isNaN(t.odoEnd)) {
            sb.append("ODO 读数：").append(f2(t.odoStart)).append(" → ").append(f2(t.odoEnd))
                    .append(" km（HZ_ICU_ODOMETER）\n");
        }
        sb.append("速度：均速 ").append(f1(t.avgSpeedKmh))
                .append(" · 行驶均速 ").append(f1(t.movingAvgKmh))
                .append(" · 最高 ").append(f1(t.maxSpeedKmh)).append(" km/h\n");
        sb.append("SOC：").append(soc).append('\n');
        sb.append("电耗：").append(energy).append(energySrc);
        if ("soc".equals(t.energySource)) {
            sb.append("（容量 ").append(f1(t.capacityKwh)).append(" kWh）");
        }
        sb.append('\n');
        String fuel;
        if (!Double.isNaN(t.fuelLPer100km) && "car".equals(t.fuelSource)) {
            fuel = String.format(Locale.US, "原值 %.2f（HZ_FUEL_CONSUMPTION_THIS，单位待标定，暂按 L/100km）",
                    t.fuelLPer100km);
        } else if (!Double.isNaN(t.fuelLPer100km) && "level".equals(t.fuelSource)) {
            fuel = String.format(Locale.US, "%.1f L/100km（车机油量差 × 油箱 %.0f L 估算，油量单位待标定）",
                    t.fuelLPer100km, t.fuelTankL);
        } else if (!Double.isNaN(t.fuelLevelStart) && !Double.isNaN(t.fuelLevelEnd)) {
            fuel = String.format(Locale.US, "车机油量原值 %.1f → %.1f（HZ_FUEL_LEVEL，单位待标定）",
                    t.fuelLevelStart, t.fuelLevelEnd);
        } else {
            fuel = "—（车机未读到油量属性，纯电车型无油耗）";
        }
        sb.append("油耗：").append(fuel).append('\n');
        sb.append("轨迹：不采集（车辆属性无经纬度）\n");
        sb.append("结束原因：").append(
                t.endReason == null || t.endReason.isEmpty() ? "—" : t.endReason);
        new AlertDialog.Builder(act)
                .setTitle("行程详情")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .show();
    }

    private static void showCapacityDialog(final MainActivity act) {
        final EditText et = new EditText(act);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setSingleLine(true);
        et.setText(String.valueOf(TripStore.effectiveCapacityKwh(act)));
        int p = dp(act, 16);
        et.setPadding(p, p, p, p);
        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle("电池容量（kWh）")
                .setMessage("优先使用车机读取的容量（INFO_EV_BATTERY_CAPACITY，按 Wh 解析，"
                        + "并用剩余电量/SOC 交叉校验）；手动填写将覆盖车机值，"
                        + "用于按 SOC 变化估算电耗（范围 10–150）。")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        double v = Double.parseDouble(et.getText().toString().trim());
                        if (v < TripStore.MIN_CAP_KWH || v > TripStore.MAX_CAP_KWH) {
                            toast(act, "请输入 10–150 之间的数值");
                            return;
                        }
                        TripRecorder.setCapacityKwh(act, v);
                        refreshControls();
                        toast(act, "电池容量已设为 " + v + " kWh（手动）");
                    } catch (Throwable t) {
                        toast(act, "输入无效");
                    }
                })
                .setNegativeButton("取消", null);
        if (TripStore.hasManualCap(act)) {
            b.setNeutralButton("跟随车机", (d, w) -> {
                TripRecorder.clearManualCapacity(act);
                refreshControls();
                toast(act, "已恢复自动容量");
            });
        }
        b.show();
    }

    private static void confirmDelete(final MainActivity act, final TripEngine.Trip t) {
        new AlertDialog.Builder(act)
                .setTitle("删除行程")
                .setMessage(fmtTime(t.startWall) + " · " + String.format(Locale.US, "%.2f km", t.distanceKm)
                        + "\n确定删除这条记录？")
                .setPositiveButton("删除", (d, w) -> {
                    TripRecorder.deleteTrip(act, t.startWall);
                    lastListSig = "";
                    renderListIfChanged();
                    toast(act, "已删除");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void confirmClear(final MainActivity act) {
        if (TripRecorder.tripsSnapshot().isEmpty()) {
            toast(act, "暂无历史行程");
            return;
        }
        new AlertDialog.Builder(act)
                .setTitle("清空历史行程")
                .setMessage("将删除全部历史行程记录（不影响进行中的行程），确定？")
                .setPositiveButton("清空", (d, w) -> {
                    TripRecorder.clearTrips(act);
                    lastListSig = "";
                    renderListIfChanged();
                    toast(act, "历史行程已清空");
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

    private static String dur(long ms) {
        long sec = Math.max(0L, ms / 1000);
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static String f1(double v) {
        return Double.isNaN(v) ? "—" : String.format(Locale.US, "%.1f", v);
    }

    private static String f2(double v) {
        return Double.isNaN(v) ? "—" : String.format(Locale.US, "%.2f", v);
    }

    private static String fmtTime(long ms) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
        } catch (Throwable t) {
            return "—";
        }
    }

    private static String fmtFull(long ms) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(ms));
        } catch (Throwable t) {
            return "—";
        }
    }
}
