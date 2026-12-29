package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * C3 + C4 + C6：数据与配置工具页（左侧导航「数据工具」）。
 *
 * 账本 CSV 导出、配置快照/差异预览/安全回滚、属性标定录制（默认关闭）。
 * 所有操作本地完成；导出与快照路径均做 canonical path 边界校验；
 * 回滚前强制自动备份当前配置，不触碰车机属性写入与 root 命令。
 */
public final class LedgerToolsPage {

    private static MainActivity actRef;
    private static LinearLayout llRoot;
    private static TextView tvExport, tvSnapshot, tvCapture;

    private LedgerToolsPage() {
    }

    static void init(MainActivity act) {
        actRef = act;
        llRoot = (LinearLayout) act.findViewById(R.id.llDataTools);
        if (llRoot == null) {
            return;
        }
        llRoot.removeAllViews();
        int pad = dp(act, 16);
        llRoot.setPadding(pad, pad, pad, dp(act, 24));

        TextView title = text(act, "数据与配置工具", 20f, R.color.text_primary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        llRoot.addView(title);
        llRoot.addView(text(act, "账本导出 / 配置快照 / 属性标定录制 · 全部本地操作，不联网",
                12f, R.color.text_quaternary, 4));

        // ---- C4：账本导出 ----
        LinearLayout c1 = card(act);
        c1.addView(text(act, "账本 CSV 导出（C4）", 15f, R.color.text_primary));
        LinearLayout r1 = row(act);
        Button bTrip = button(act, "导出行程 CSV");
        bTrip.setOnClickListener(v -> export(false));
        bTrip.setLayoutParams(cell(act, 0));
        r1.addView(bTrip);
        Button bEnergy = button(act, "导出能量 CSV");
        bEnergy.setOnClickListener(v -> export(true));
        bEnergy.setLayoutParams(cell(act, 8));
        r1.addView(bEnergy);
        c1.addView(r1);
        tvExport = text(act, "导出到应用外部文件目录，可在「互传」中下载", 12f,
                R.color.text_secondary, 8);
        c1.addView(tvExport);
        llRoot.addView(c1);

        // ---- C3：配置快照 ----
        LinearLayout c2 = card(act);
        c2.addView(text(act, "配置快照与回滚（C3）", 15f, R.color.text_primary));
        LinearLayout r2 = row(act);
        Button bSave = button(act, "保存当前");
        bSave.setOnClickListener(v -> saveSnapshot());
        bSave.setLayoutParams(cell(act, 0));
        r2.addView(bSave);
        Button bRestore = button(act, "对比并回滚");
        bRestore.setOnClickListener(v -> pickSnapshot());
        bRestore.setLayoutParams(cell(act, 8));
        r2.addView(bRestore);
        c2.addView(r2);
        tvSnapshot = text(act, "—", 12f, R.color.text_secondary, 8);
        c2.addView(tvSnapshot);
        c2.addView(text(act, "仅含明确白名单的非敏感配置；工作流规则请用工作流页自带导入导出。",
                11f, R.color.text_quaternary, 6));
        llRoot.addView(c2);

        // ---- C6：属性标定录制 ----
        LinearLayout c3 = card(act);
        c3.addView(text(act, "属性标定录制（C6）", 15f, R.color.text_primary));
        LinearLayout r3 = row(act);
        Button bStart = button(act, "开始新录制");
        bStart.setOnClickListener(v -> confirmStartCapture());
        bStart.setLayoutParams(cell(act, 0));
        r3.addView(bStart);
        Button bStop = button(act, "关闭录制");
        bStop.setOnClickListener(v -> {
            PropCapture.setEnabled(act, false);
            refresh();
            toast(act, "已关闭录制并释放订阅");
        });
        bStop.setLayoutParams(cell(act, 8));
        r3.addView(bStop);
        c3.addView(r3);
        tvCapture = text(act, "—", 12f, R.color.text_secondary, 8);
        c3.addView(tvCapture);
        c3.addView(text(act, "默认关闭；仅白名单只读属性 ≥1s 限频落盘，单文件上限 "
                + PropRecorderCore.MAX_LINES + " 行 / 512KB。白名单："
                + PropRecorderCore.whitelistText(), 11f, R.color.text_quaternary, 6));
        llRoot.addView(c3);
    }

    static void refresh() {
        if (actRef == null || tvCapture == null) {
            return;
        }
        final Context c = actRef;
        actRef.executor.execute(() -> {
            List<File> list = ConfigSnapshotStore.list(c);
            final String snap = list.isEmpty()
                    ? "尚无快照" : ("已保存 " + list.size() + " 份，最新：" + list.get(0).getName());
            final String cap = PropCapture.status(c);
            actRef.ui.post(() -> {
                if (tvSnapshot != null) tvSnapshot.setText(snap);
                if (tvCapture != null) tvCapture.setText(cap);
            });
        });
    }

    private static void export(boolean energy) {
        final Context c = actRef;
        actRef.executor.execute(() -> {
            try {
                String path = energy
                        ? LedgerExport.exportEnergyCsv(c) : LedgerExport.exportTripsCsv(c);
                actRef.ui.post(() -> {
                    if (tvExport != null) tvExport.setText("已导出：" + path);
                    toast(c, "导出成功");
                });
            } catch (Throwable t) {
                actRef.ui.post(() -> {
                    if (tvExport != null) tvExport.setText("导出失败：" + t.getMessage());
                    toast(c, "导出失败：" + t.getMessage());
                });
            }
        });
    }

    private static void saveSnapshot() {
        final Context c = actRef;
        actRef.executor.execute(() -> {
            try {
                String path = ConfigSnapshotStore.saveNow(c);
                actRef.ui.post(() -> {
                    toast(c, "快照已保存");
                    refresh();
                });
            } catch (Throwable t) {
                actRef.ui.post(() -> toast(c, "保存失败：" + t.getMessage()));
            }
        });
    }

    private static void pickSnapshot() {
        final Context c = actRef;
        final List<File> list = ConfigSnapshotStore.list(c);
        if (list.isEmpty()) {
            toast(c, "请先保存一份配置快照");
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            names[i] = list.get(i).getName();
        }
        new AlertDialog.Builder(c)
                .setTitle("选择要回滚的快照")
                .setItems(names, (d, which) -> previewAndRestore(c, list.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private static void previewAndRestore(Context c, File file) {
        actRef.executor.execute(() -> {
            try {
                String text;
                try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = fis.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                }
                ConfigSnapshot.Snapshot target = ConfigSnapshot.parse(text);
                ConfigSnapshot.Snapshot current = ConfigSnapshotStore.collect(c);
                ConfigSnapshot.Diff diff = ConfigSnapshot.diff(current, target);
                StringBuilder msg = new StringBuilder();
                msg.append("回滚前将自动备份当前配置。\n差异：").append(diff.brief());
                int show = Math.min(6, diff.changed.size());
                for (int i = 0; i < show; i++) {
                    String[] row = diff.changed.get(i);
                    msg.append('\n').append(row[0]).append("：").append(row[1])
                            .append(" → ").append(row[2]);
                }
                if (diff.isEmpty()) {
                    msg.append("\n当前配置与该快照一致，无需回滚。");
                }
                actRef.ui.post(() -> {
                    if (diff.isEmpty()) {
                        toast(c, "配置无差异");
                        return;
                    }
                    new AlertDialog.Builder(c)
                            .setTitle("确认回滚配置")
                            .setMessage(msg.toString())
                            .setPositiveButton("确认回滚", (dd, w) -> actRef.executor.execute(() -> {
                                try {
                                    ConfigSnapshotStore.restore(c, target);
                                    actRef.ui.post(() -> {
                                        toast(c, "已回滚（当前配置已自动备份）");
                                        refresh();
                                    });
                                } catch (Throwable e) {
                                    actRef.ui.post(() -> toast(c, "回滚失败：" + e.getMessage()));
                                }
                            }))
                            .setNegativeButton("取消", null)
                            .show();
                });
            } catch (Throwable t) {
                actRef.ui.post(() -> toast(c, "快照读取/校验失败：" + t.getMessage()));
            }
        });
    }

    private static void confirmStartCapture() {
        final Context c = actRef;
        new AlertDialog.Builder(c)
                .setTitle("开启属性标定录制")
                .setMessage("只读记录白名单中待标定属性的真机变化，不写车机、不联网。"
                        + "默认 ≥1s 限频，单文件上限 " + PropRecorderCore.MAX_LINES + " 行；"
                        + "录制文件可在「互传」中取走用于单位/枚举标定。")
                .setPositiveButton("开始", (d, w) -> {
                    PropCapture.startNew(c);
                    refresh();
                    toast(c, "录制已开启");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 控件辅助 ----------------

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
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
                0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(c, leftDp);
        return lp;
    }

    private static LinearLayout.LayoutParams lpTop(Context c, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    private static Button button(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }

    private static void toast(Context c, String msg) {
        try {
            Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignore) {
        }
    }
}
