package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v2.85 应用管理页：只列个人安装应用（排除 FLAG_SYSTEM 与 FLAG_UPDATED_SYSTEM_APP）。
 *
 * 操作全部经 MainActivity.execAdbOrEngine 双通道（引擎 root shell 优先，adb 回退）：
 *   启动（PackageManager 启动 Intent，无 root）
 *   冻结     pm disable-user --user 0 <pkg>   → "new state"
 *   解冻     pm enable <pkg>                  → "new state"
 *   强制停止 am force-stop <pkg>; echo DONE   → "DONE"
 *   清除缓存 rm -rf <pkg>/cache code_cache; echo DONE
 *   清除数据 pm clear <pkg>                   → "Success"（二次确认：不可逆）
 *   卸载     pm uninstall --user 0 <pkg>      → "Success"（二次确认：不可逆）
 *
 * 冻结态读取：ApplicationInfo.enabled（PackageManager 普通 API 即可），
 * 行内「已冻结」徽标；冻结应用不提供启动项（系统会拒绝）。
 * 结果判定沿用项目规范：ok 标记为唯一权威，失败如实报错不硬撑。
 */
public final class AppsPage {

    private static final ExecutorService EX = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "apps-page");
        t.setDaemon(true);
        return t;
    });

    private AppsPage() {
    }

    static final class App {
        String label;
        String pkg;
        String version;
        Drawable icon;
        boolean frozen;
        boolean self;
        boolean sys; // v2.86：系统应用标记（显示系统应用开关打开时才入列）
    }

    /** 进页刷新：后台枚举应用 → 主线程重建列表（进入页面/点刷新/操作成功后调用） */
    static void load(MainActivity act) {
        final TextView sum = act.findViewById(R.id.tvAppsSummary);
        final LinearLayout ll = act.findViewById(R.id.llApps);
        // v2.86 显示系统应用开关（prefs 记忆；默认关=只列个人安装）
        final boolean showSys = act.getSharedPreferences("ui",
                android.content.Context.MODE_PRIVATE).getBoolean("apps_show_sys", false);
        final android.widget.Switch sw = act.findViewById(R.id.swShowSys);
        sw.setOnCheckedChangeListener(null); // 摘 listener 再回填（防编程性 setChecked 误触发）
        sw.setChecked(showSys);
        sw.setOnCheckedChangeListener((b, on) -> {
            act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("apps_show_sys", on).apply();
            load(act);
        });
        // v2.96 悬浮球开关（prefs: floatball.enabled；球体创建/销毁在 FloatBall）
        final android.widget.Switch swBall = act.findViewById(R.id.swFloatBall);
        swBall.setOnCheckedChangeListener(null);
        swBall.setChecked(FloatBall.enabled(act));
        swBall.setOnCheckedChangeListener((b, on) -> FloatBall.setEnabled(act, on));
        sum.setText(showSys ? "应用（扫描中…）" : "个人应用（扫描中…）");
        EX.execute(() -> {
            final ArrayList<App> list = new ArrayList<>();
            String err = null;
            try {
                PackageManager pm = act.getPackageManager();
                for (PackageInfo pi : pm.getInstalledPackages(0)) {
                    ApplicationInfo ai = pi.applicationInfo;
                    if (ai == null) {
                        continue;
                    }
                    boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                            || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    // v2.86：系统应用仅开关打开时入列（用户定案默认不显示）
                    if (isSys && !showSys) {
                        continue;
                    }
                    App a = new App();
                    a.pkg = pi.packageName;
                    a.label = String.valueOf(pm.getApplicationLabel(ai));
                    a.version = pi.versionName == null ? "" : pi.versionName;
                    a.frozen = !ai.enabled;
                    a.self = a.pkg.equals(act.getPackageName());
                    a.sys = isSys;
                    try {
                        a.icon = pm.getApplicationIcon(a.pkg);
                    } catch (Throwable t) {
                        a.icon = null;
                    }
                    list.add(a);
                }
            } catch (Throwable t) {
                err = String.valueOf(t.getMessage());
            }
            // v2.87：中文按拼音字典序（Collator），修复 unicode 码点序导致的乱序
            java.text.Collator coll = java.text.Collator.getInstance(java.util.Locale.CHINA);
            Collections.sort(list, (x, y) -> coll.compare(x.label, y.label));
            final String fErr = err;
            act.runOnUiThread(() -> {
                if (fErr != null) {
                    sum.setText("应用列表获取失败：" + fErr);
                    return;
                }
                sum.setText(showSys ? "应用（" + list.size() + "，含系统）"
                        : "个人应用（" + list.size() + "）");
                ll.removeAllViews();
                for (int i = 0; i < list.size(); i++) {
                    ll.addView(buildRow(act, list.get(i)));
                    if (i < list.size() - 1) {
                        ll.addView(divider(act));
                    }
                }
            });
        });
    }

    private static View divider(MainActivity act) {
        View v = new View(act);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 1)));
        v.setBackgroundColor(act.getResources().getColor(R.color.stroke, act.getTheme()));
        return v;
    }

    private static View buildRow(MainActivity act, App a) {
        final android.content.Context c = act;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));

        ImageView iv = new ImageView(c);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(c, 40), dp(c, 40));
        iv.setLayoutParams(ivLp);
        if (a.icon != null) {
            iv.setImageDrawable(a.icon);
        } else {
            iv.setImageResource(android.R.drawable.sym_def_app_icon);
        }
        row.addView(iv);

        LinearLayout mid = new LinearLayout(c);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        midLp.setMarginStart(dp(c, 10));
        mid.setLayoutParams(midLp);

        TextView name = new TextView(c);
        name.setTextSize(14);
        name.setTextColor(c.getResources().getColor(R.color.text_primary, c.getTheme()));
        name.setText(a.label + (a.self ? "（本应用）" : ""));
        mid.addView(name);

        TextView sub = new TextView(c);
        sub.setTextSize(11);
        sub.setTextColor(c.getResources().getColor(R.color.text_tertiary, c.getTheme()));
        sub.setText(a.pkg + "  " + a.version
                + (a.sys ? "  · 系统" : "")
                + (a.frozen ? "  · 已冻结" : ""));
        mid.addView(sub);

        row.addView(mid);
        row.setOnClickListener(v -> showMenu(act, a));
        return row;
    }

    private static void showMenu(MainActivity act, App a) {
        ArrayList<String> items = new ArrayList<>();
        if (!a.frozen) {
            items.add("启动");
        }
        items.add(FloatBall.isFav(act, a.pkg) ? "取消固定悬浮球" : "固定到悬浮球");
        items.add(a.frozen ? "解冻" : "冻结");
        items.add("强制停止");
        items.add("提取安装包");
        items.add("清除缓存");
        items.add("清除数据（不可逆）");
        items.add("卸载（不可逆）");
        new AlertDialog.Builder(act)
                .setTitle(a.label + (a.frozen ? "（已冻结）" : ""))
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String it = items.get(w);
                    switch (it) {
                        case "启动":
                            launch(act, a);
                            break;
                        case "固定到悬浮球":
                        case "取消固定悬浮球":
                            FloatBall.toggleFav(act, a.pkg, a.label);
                            break;
                        case "冻结":
                            runOp(act, a, "冻结",
                                    "pm disable-user --user 0 " + a.pkg, "new state", false);
                            break;
                        case "解冻":
                            runOp(act, a, "解冻",
                                    "pm enable " + a.pkg, "new state", false);
                            break;
                        case "强制停止":
                            runOp(act, a, "强制停止",
                                    "am force-stop " + a.pkg + "; echo DONE", "DONE", false);
                            break;
                        case "提取安装包":
                            extractApk(act, a);
                            break;
                        case "清除缓存":
                            runOp(act, a, "清除缓存",
                                    "rm -rf /data/data/" + a.pkg + "/cache"
                                            + " /data/data/" + a.pkg + "/code_cache"
                                            + "; echo DONE", "DONE", false);
                            break;
                        case "清除数据（不可逆）":
                            confirmThen(act, a, "清除数据",
                                    "应用所有数据（登录态/设置/本地文件）将被抹除。",
                                    "pm clear " + a.pkg, "Success");
                            break;
                        case "卸载（不可逆）":
                            confirmThen(act, a, "卸载",
                                    "应用将从车机移除。",
                                    "pm uninstall --user 0 " + a.pkg, "Success");
                            break;
                        default:
                            break;
                    }
                })
                .show();
    }

    private static void launch(MainActivity act, App a) {
        try {
            Intent i = act.getPackageManager().getLaunchIntentForPackage(a.pkg);
            if (i == null) {
                act.appendLog("[应用] " + a.label + " 无启动入口（无 LAUNCHER Activity）");
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            act.appendLog("[应用] 启动 " + a.label);
        } catch (Throwable t) {
            act.appendLog("[应用] 启动失败: " + t.getMessage());
        }
    }

    /** 不可逆操作二次确认（红色语义靠文案，按钮保持系统样式） */
    private static void confirmThen(MainActivity act, App a, String desc,
                                    String warnText, String cmd, String okMark) {
        new AlertDialog.Builder(act)
                .setTitle("确认" + desc + "？")
                .setMessage(a.label + "\n" + a.pkg + "\n\n⚠ 此操作不可逆：" + warnText)
                .setPositiveButton("执行", (d2, w2) ->
                        runOp(act, a, desc, cmd, okMark, true))
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * root 操作执行（EX 单线程串行；ok 标记为唯一权威，失败报原始输出）。
     * 成功后整表重载（顺带刷新冻结态徽标）。
     */
    private static void runOp(MainActivity act, App a, String desc,
                              String cmd, String okMark, boolean reloadAfter) {
        act.appendLog("[应用] " + desc + " " + a.label + " …");
        EX.execute(() -> {
            String out = null;
            try {
                out = act.execAdbOrEngine(cmd);
            } catch (Throwable ignored) {
            }
            boolean ok = out != null && out.contains(okMark);
            act.appendLog("[应用] " + desc + " " + a.label
                    + (ok ? " ✓" : " ✗ " + (out == null || out.trim().isEmpty()
                    ? "通道失败/无输出" : out.trim())));
            if (ok && reloadAfter) {
                act.runOnUiThread(() -> load(act));
            }
        });
    }

    /**
     * v2.86 提取安装包：pm path 取 base.apk（root）→ mkdir -p 自动建目录 →
     * cp 到 /storage/emulated/0/MT3/APK/<应用名>_<版本>.apk → chmod 644 保证普通应用可读。
     * 拆分安装（split APK）只提取主体，日志注明；同名文件直接覆盖。
     */
    private static void extractApk(MainActivity act, App a) {
        act.appendLog("[应用] 提取安装包 " + a.label + " …");
        EX.execute(() -> {
            // 1. 定位 base.apk（root pm path；多行 = 拆分安装）
            String pr = null;
            try {
                pr = act.execAdbOrEngine("pm path " + a.pkg);
            } catch (Throwable ignored) {
            }
            String src = null;
            boolean split = false;
            if (pr != null) {
                for (String line : pr.split("\n")) {
                    line = line.trim();
                    if (line.startsWith("package:")) {
                        String p = line.substring(8).trim();
                        if (src == null) {
                            src = p;
                        } else {
                            split = true;
                        }
                    }
                }
            }
            if (src == null || !src.endsWith(".apk")) {
                final String msg = pr == null || pr.trim().isEmpty()
                        ? "通道失败/无输出" : pr.trim();
                act.appendLog("[应用] 提取失败 " + a.label + " ✗ " + msg);
                act.runOnUiThread(() -> android.widget.Toast.makeText(act,
                        "提取失败，详见日志", android.widget.Toast.LENGTH_SHORT).show());
                return;
            }
            final boolean fSplit = split;
            String safeName = a.label.replaceAll("[\\\\/:*?\"<>|]", "_");
            final String dst = "/storage/emulated/0/MT3/APK/"
                    + safeName + "_" + a.version + ".apk";
            // 2. 建目录（不存在时自动创建）+ 拷贝 + 放开读权限
            String out = null;
            try {
                out = act.execAdbOrEngine("mkdir -p /storage/emulated/0/MT3/APK"
                        + " && cp -f '" + src + "' '" + dst + "'"
                        + " && chmod 644 '" + dst + "'"
                        + " && echo DONE");
            } catch (Throwable ignored) {
            }
            final boolean ok = out != null && out.contains("DONE");
            final String fOut = out;
            act.runOnUiThread(() -> {
                if (ok) {
                    act.appendLog("[应用] 提取完成 ✓ " + dst
                            + (fSplit ? "（拆分安装，仅提取主体 base.apk）" : ""));
                    android.widget.Toast.makeText(act,
                            "已提取到 /storage/emulated/0/MT3/APK",
                            android.widget.Toast.LENGTH_SHORT).show();
                } else {
                    act.appendLog("[应用] 提取失败 ✗ " + (fOut == null || fOut.trim().isEmpty()
                            ? "通道失败/无输出" : fOut.trim()));
                    android.widget.Toast.makeText(act,
                            "提取失败，详见日志", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private static int dp(android.content.Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}
