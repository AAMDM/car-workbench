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
        boolean sys;  // v2.86：系统应用标记（显示系统应用开关打开时才入列）
        boolean sub;  // v3.110：副驾屏（user 10）列表行标记
    }

    // ---- v3.110 主屏球/副驾屏应用 tab ----
    static final String TAB_MAIN = "main";
    static final String TAB_SUB = "sub";
    static String tab = TAB_MAIN;                       // 当前 tab（prefs ui.apps_tab 记忆）
    static java.util.Set<String> user10Pkgs =           // user 10 已装包名集合（主屏菜单「安装到副驾屏」判据）
            new java.util.HashSet<>();

    /** tab 切换（MainActivity 两个 tab 按钮调用） */
    static void setTab(MainActivity act, String t) {
        tab = t;
        act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
                .edit().putString("apps_tab", t).apply();
        load(act);
    }

    /** 进页刷新：后台枚举应用 → 主线程重建列表（进入页面/点刷新/操作成功后调用） */
    static void load(MainActivity act) {
        final TextView sum = act.findViewById(R.id.tvAppsSummary);
        final LinearLayout ll = act.findViewById(R.id.llApps);
        // tab 按钮高亮（当前 tab 实心色、另一 tab 压暗）
        final android.widget.Button bMain = act.findViewById(R.id.btnTabMain);
        final android.widget.Button bSub = act.findViewById(R.id.btnTabSub);
        bMain.setTextColor(act.getResources().getColor(
                TAB_MAIN.equals(tab) ? R.color.text_primary : R.color.text_quaternary,
                act.getTheme()));
        bSub.setTextColor(act.getResources().getColor(
                TAB_SUB.equals(tab) ? R.color.text_primary : R.color.text_quaternary,
                act.getTheme()));
        bMain.setOnClickListener(v -> setTab(act, TAB_MAIN));
        bSub.setOnClickListener(v -> setTab(act, TAB_SUB));
        if (TAB_SUB.equals(tab)) {
            loadSub(act, sum, ll);
            return;
        }
        // ---- 主屏球 tab：v2.85 起的原列表（user 0），逻辑不动 ----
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
        // v2.96 悬浮球开关 + v3.110 副屏球开关（两球 prefs 独立）
        wireBallSwitches(act);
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
            // v3.110：顺带抓 user 10 已装包名集合（主屏菜单「安装到副驾屏」判据）
            try {
                String out = act.execAdbOrEngine("pm list packages --user 10");
                java.util.Set<String> s = new java.util.HashSet<>();
                if (out != null) {
                    for (String line : out.split("\n")) {
                        line = line.trim();
                        if (line.startsWith("package:")) {
                            s.add(line.substring(8).trim());
                        }
                    }
                }
                user10Pkgs = s;
            } catch (Throwable ignore) {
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

    /**
     * v3.110 副驾屏应用 tab：引擎 `pm list packages --user 10` 枚举（显示系统
     * 应用开关 = 是否带 -3 只列三方），禁用清单回读 `pm list packages -d`。
     * 图标/名字用 user 0 同包名镜像（副驾应用大多主屏也装），对不上如实降级
     * 包名+默认图标。操作菜单全部 --user 10（见 showMenuSub）。
     */
    private static void loadSub(MainActivity act, TextView sum, LinearLayout ll) {
        final boolean showSys = act.getSharedPreferences("ui",
                android.content.Context.MODE_PRIVATE).getBoolean("apps_show_sys", false);
        final android.widget.Switch sw = act.findViewById(R.id.swShowSys);
        sw.setOnCheckedChangeListener(null);
        sw.setChecked(showSys);
        sw.setOnCheckedChangeListener((b, on) -> {
            act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("apps_show_sys", on).apply();
            load(act);
        });
        wireBallSwitches(act);
        sum.setText("副驾屏应用（扫描中…）");
        EX.execute(() -> {
            final ArrayList<App> list = new ArrayList<>();
            String err = null;
            java.util.Set<String> disabled = new java.util.HashSet<>();
            try {
                // 两条命令一次往返：包名清单（-3 过滤系统）+ 禁用清单（冻结徽标）
                String out = act.execAdbOrEngine(
                        "pm list packages " + (showSys ? "--user 10" : "-3 --user 10")
                                + "; echo '---DISABLED---';"
                                + " pm list packages -d --user 10");
                if (out == null) {
                    err = "通道失败/无输出";
                } else {
                    boolean disSec = false;
                    for (String line : out.split("\n")) {
                        line = line.trim();
                        if (line.startsWith("---DISABLED---")) {
                            disSec = true;
                            continue;
                        }
                        if (!line.startsWith("package:")) {
                            continue;
                        }
                        String pkg = line.substring(8).trim();
                        if (disSec) {
                            disabled.add(pkg);
                        } else {
                            App a = new App();
                            a.pkg = pkg;
                            a.sub = true;
                            a.self = pkg.equals(act.getPackageName());
                            a.frozen = false; // 第二段统一回填
                            // user 0 镜像图标/名字（没有就降级包名+默认图标）
                            try {
                                PackageManager pm = act.getPackageManager();
                                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                                a.label = String.valueOf(pm.getApplicationLabel(ai));
                                a.icon = pm.getApplicationIcon(pkg);
                            } catch (Throwable t) {
                                a.label = pkg;
                                a.icon = null;
                            }
                            list.add(a);
                        }
                    }
                    for (App a : list) {
                        a.frozen = disabled.contains(a.pkg);
                    }
                }
            } catch (Throwable t) {
                err = String.valueOf(t.getMessage());
            }
            java.text.Collator coll = java.text.Collator.getInstance(java.util.Locale.CHINA);
            Collections.sort(list, (x, y) -> coll.compare(x.label, y.label));
            final String fErr = err;
            act.runOnUiThread(() -> {
                if (fErr != null) {
                    sum.setText("副驾屏列表获取失败：" + fErr);
                    return;
                }
                sum.setText(showSys ? "副驾屏应用（" + list.size() + "，含系统）"
                        : "副驾屏个人应用（" + list.size() + "）");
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

    /** 悬浮球开关 ×2（主球 v2.96 + 副屏球 v3.110），主/副 tab 共用 */
    private static void wireBallSwitches(MainActivity act) {
        final android.widget.Switch swBall = act.findViewById(R.id.swFloatBall);
        swBall.setOnCheckedChangeListener(null);
        swBall.setChecked(FloatBall.enabled(act));
        swBall.setOnCheckedChangeListener((b, on) -> FloatBall.setEnabled(act, on));
        final android.widget.Switch swBall2 = act.findViewById(R.id.swFloatBall2);
        swBall2.setOnCheckedChangeListener(null);
        swBall2.setChecked(FloatBall2.enabled(act));
        swBall2.setOnCheckedChangeListener((b, on) -> FloatBall2.setEnabled(act, on));
        // v3.110d 副屏球缩放循环（外接屏密度不准时手动兜底；已建球立即重建生效）
        final android.widget.Button bScale = act.findViewById(R.id.btnBall2Scale);
        bScale.setText("缩放 " + FloatBall2.scaleLabel(act));
        bScale.setOnClickListener(v -> {
            float s = FloatBall2.cycleScale(act);
            bScale.setText("缩放 " + FloatBall2.scaleLabel(act));
            AppCore.toast("副屏球缩放 " + FloatBall2.scaleLabel(act));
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
        sub.setText(a.pkg + (a.version == null || a.version.isEmpty()
                ? "" : "  " + a.version)
                + (a.sys ? "  · 系统" : "")
                + (a.frozen ? "  · 已冻结" : "")
                + (a.sub ? "  · 副驾屏" : ""));
        mid.addView(sub);

        row.addView(mid);
        row.setOnClickListener(v -> showMenu(act, a));
        return row;
    }

    private static void showMenu(MainActivity act, App a) {
        if (a.sub) {
            showMenuSub(act, a); // v3.110：副驾屏行 → user 10 命令族菜单
            return;
        }
        ArrayList<String> items = new ArrayList<>();
        if (!a.frozen) {
            items.add("启动");
        }
        items.add(FloatBall.isFav(act, a.pkg) ? "取消固定悬浮球" : "固定到悬浮球");
        if (!user10Pkgs.contains(a.pkg)) {
            items.add("安装到副驾屏"); // v3.110：副驾屏 user 10 未装时提供秒装入口
        }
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
                        case "安装到副驾屏":
                            runOp(act, a, "安装到副驾屏",
                                    "pm install-existing --user 10 " + a.pkg,
                                    "Success", true);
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

    /**
     * v3.110 副驾屏应用菜单：操作项与主屏一一对应，命令全部限定 user 10——
     * 卸载/清数据只影响副驾屏那份，主屏应用与数据不受波及。启动走
     * FloatBall2.launchViaEngine（--display 1 --user 10）。
     */
    private static void showMenuSub(MainActivity act, App a) {
        ArrayList<String> items = new ArrayList<>();
        if (!a.frozen) {
            items.add("启动（副驾屏）");
        }
        items.add(FloatBall2.isFav2(act, a.pkg) ? "取消固定副屏球" : "固定到副屏球");
        items.add(a.frozen ? "解冻" : "冻结");
        items.add("强制停止");
        items.add("提取安装包");
        items.add("清除缓存");
        items.add("清除数据（不可逆）");
        items.add("卸载（仅副驾屏，不可逆）");
        new AlertDialog.Builder(act)
                .setTitle(a.label + (a.frozen ? "（已冻结）" : "") + " · 副驾屏")
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String it = items.get(w);
                    switch (it) {
                        case "启动（副驾屏）":
                            FloatBall2.launchViaEngine(act, a.pkg, a.label);
                            break;
                        case "固定到副屏球":
                        case "取消固定副屏球":
                            FloatBall2.toggleFav2(act, a.pkg, a.label);
                            break;
                        case "冻结":
                            runOp(act, a, "冻结（副驾屏）",
                                    "pm disable-user --user 10 " + a.pkg,
                                    "new state", true);
                            break;
                        case "解冻":
                            // pm enable 是全局的（组件级），解冻后 user 10 恢复
                            runOp(act, a, "解冻",
                                    "pm enable " + a.pkg, "new state", true);
                            break;
                        case "强制停止":
                            runOp(act, a, "强制停止（副驾屏）",
                                    "am force-stop --user 10 " + a.pkg + "; echo DONE",
                                    "DONE", false);
                            break;
                        case "提取安装包":
                            extractApk(act, a); // APK 文件全用户共用，逻辑同主屏
                            break;
                        case "清除缓存":
                            // user 10 数据目录在 /data/user/10/，不能沿用 /data/data/
                            runOp(act, a, "清除缓存（副驾屏）",
                                    "rm -rf /data/user/10/" + a.pkg + "/cache"
                                            + " /data/user/10/" + a.pkg + "/code_cache"
                                            + "; echo DONE", "DONE", false);
                            break;
                        case "清除数据（不可逆）":
                            confirmThen(act, a, "清除副驾屏数据",
                                    "仅抹除副驾屏（user 10）该应用数据，主屏不受影响。",
                                    "pm clear --user 10 " + a.pkg, "Success");
                            break;
                        case "卸载（仅副驾屏，不可逆）":
                            confirmThen(act, a, "卸载副驾屏应用",
                                    "仅从副驾屏（user 10）移除，主屏保留。",
                                    "pm uninstall --user 10 " + a.pkg, "Success");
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
