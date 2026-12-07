package com.example.vehiclespeed;

import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v3.110 副屏悬浮球（副驾屏，displayId 默认 1，prefs 可覆盖）：
 *  - DisplayManager 探副屏 + DisplayListener 热插拔：副屏不在 → 球不建；
 *    接上自动出现、拔掉自动移除。无副屏的车打开开关只提示，功能静默休眠。
 *  - 窗口落在副屏：createDisplayContext(display) 取该屏的 WindowManager addView
 *    （TYPE_APPLICATION_OVERLAY，悬浮窗权限沿用 SYSTEM_ALERT_WINDOW）。
 *    ROM 若拦截三方应用往副屏加窗口 → 异常降级为 toast 并自动回关开关，
 *    主屏 FloatBall 零感知。
 *  - 面板精简版（每次打开重建，树小无缓存必要）：
 *      ① 快捷：「✕ 退出应用」（dumpsys Display#1 段解析副屏前台包名 →
 *         am force-stop --user 10，副驾桌面自动顶上）/「🏠 副屏桌面」
 *         （am start 副驾 Launcher --display 1 --user 10，软主页不杀进程）
 *      ② 应用：favs2 收藏 4 列图标网格（独立于主球 favs），启动 = 引擎
 *         resolve-activity 预解析组件 + am start --display 1 --user 10
 *  - 按键注入路线已实测判死（input keyevent -d 只影响触摸，按键仍落全局
 *    焦点屏），故副屏一律不做 keyevent，回主页语义由上面两卡覆盖。
 *  - 独立 prefs 命名空间 floatball2（enabled/pos/favs2/displayId），
 *    与主球 floatball 互不读写；HUD(display 2)/盲区投屏各走各的。
 *  - 全部命令走 AppCore.execAdbOrEngine 双通道（引擎 root 优先）。
 */
public final class FloatBall2 {

    private FloatBall2() {
    }

    static final String PREFS = "floatball2";

    /** 副驾桌面包名（这台车机实测：com.android.vicelauncher，跑在 user 10） */
    static final String PASSENGER_LAUNCHER = "com.android.vicelauncher";
    /** 副驾桌面兜底组件（resolve 失败时用，surface 名里实测过） */
    static final String PASSENGER_LAUNCHER_COMP =
            "com.android.vicelauncher/com.android.vicelauncher.launcher.Launcher";

    static WindowManager wm2;          // 副屏专属 WM（createDisplayContext 派生）
    static android.view.Display disp;  // 当前副屏
    static View ball;
    static View scrim;
    static ViewGroup panel;
    static final Handler ui = new Handler(Looper.getMainLooper());
    static boolean listenerOn;

    // ---------- 开关/记忆 ----------

    static boolean enabled(android.content.Context c) {
        return c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getBoolean("enabled", false);
    }

    static int displayId(android.content.Context c) {
        return c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getInt("displayId", 1);
    }

    static void setEnabled(android.content.Context c, boolean on) {
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("enabled", on).apply();
        if (on) {
            show(c);
        } else {
            teardown(c);
        }
    }

    /** App 启动恢复（MainActivity.onCreate 调用，与 FloatBall.restore 并排） */
    public static void restore(android.content.Context c) {
        if (ball == null && enabled(c)) {
            show(c);
        }
    }

    // ---------- 副屏探测 ----------

    /**
     * 找目标副屏（prefs displayId，默认 1）；不在返回 null。
     * v3.110b 修复：与盲区 HUD 测试窗（实车已证实可行）完全同款——
     * dm.getDisplay(id) 按 id 直查 + isValid()，不再遍历 getDisplays()
     * （部分 ROM 对普通应用过滤可见屏列表，getDisplays() 可能只回主屏）。
     */
    static android.view.Display findDisplay(android.content.Context c) {
        try {
            android.hardware.display.DisplayManager dm =
                    c.getSystemService(android.hardware.display.DisplayManager.class);
            android.view.Display d = dm.getDisplay(displayId(c));
            if (d != null && d.isValid()) {
                return d;
            }
            AppCore.log("[副屏球] getDisplay(" + displayId(c)
                    + ") 无效（d=" + (d == null ? "null" : "isValid=false") + "）");
        } catch (Throwable t) {
            AppCore.log("[副屏球] 找副屏异常: " + t);
        }
        return null;
    }

    /** 副屏热插拔感知：首次建球时注册，进程级一次 */
    static void ensureListener(final android.content.Context c) {
        if (listenerOn) {
            return;
        }
        try {
            android.hardware.display.DisplayManager dm =
                    c.getSystemService(android.hardware.display.DisplayManager.class);
            dm.registerDisplayListener(new android.hardware.display.DisplayManager
                    .DisplayListener() {
                @Override
                public void onDisplayAdded(int id) {
                    // 目标屏接上且开关开着 → 自动建球
                    if (id == displayId(AppCore.ctx()) && ball == null
                            && enabled(AppCore.ctx())) {
                        show(AppCore.ctx());
                    }
                }

                @Override
                public void onDisplayRemoved(int id) {
                    // 目标屏拔掉 → 收面板拆球（下次接上自动恢复）
                    if (id == displayId(AppCore.ctx())) {
                        teardown(AppCore.ctx());
                    }
                }

                @Override
                public void onDisplayChanged(int id) {
                }
            }, ui);
            listenerOn = true;
        } catch (Throwable ignore) {
        }
    }

    // ---------- 收藏应用（应用管理页「副驾屏应用」tab 菜单写入） ----------

    static java.util.ArrayList<String> favs2(android.content.Context c) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        String s = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString("favs2", "");
        for (String p : s.split("\\|")) {
            if (!p.trim().isEmpty()) {
                out.add(p.trim());
            }
        }
        return out;
    }

    static boolean isFav2(android.content.Context c, String pkg) {
        return favs2(c).contains(pkg);
    }

    static void toggleFav2(android.content.Context c, String pkg, String label) {
        java.util.ArrayList<String> l = favs2(c);
        boolean had = l.contains(pkg);
        if (had) {
            l.remove(pkg);
        } else {
            if (l.size() >= 8) {
                AppCore.toast("副屏球最多固定 8 个应用");
                return;
            }
            l.add(pkg);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) {
                sb.append('|');
            }
            sb.append(l.get(i));
        }
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putString("favs2", sb.toString()).apply();
        AppCore.toast(had ? "已从副屏球移除「" + label + "」"
                : "已固定「" + label + "」到副屏球");
    }

    // ---------- 引擎命令构造（AppsPage 副驾屏 tab 复用） ----------

    /**
     * 启动副屏应用：resolve-activity 预解析 LAUNCHER 组件（取正则过滤行防
     * priority= 头行误入）→ am start -n 组件 --display 1 --user 10。
     * 一条命令链一次往返；组件解析失败如实报「无启动入口」。
     */
    static String launchCmd(String pkg, android.content.Context c) {
        String self = c == null ? "vehiclespeed" : c.getPackageName();
        return "C=$(cmd package resolve-activity --user 10 --brief " + pkg
                + " | grep -oE '[a-zA-Z][a-zA-Z0-9_.]+/[a-zA-Z0-9_./]+' | head -1);"
                + " if [ -n \"$C\" ]; then am start -n $C --display 1 --user 10"
                + " >/dev/null 2>&1 && echo LAUNCHED:$C || echo ERR:am;"
                + " else echo NOENT; fi"
                + " # self=" + self;
    }

    /** 副屏「退出应用」：Display#1 段解析前台 u10 包名 → force-stop --user 10 */
    static String exitCmd(android.content.Context c) {
        String self = c == null ? "vehiclespeed" : c.getPackageName();
        return "P=$(dumpsys activity activities"
                + " | awk '/Display #" + displayId(c) + " /{f=1;next}"
                + " /Display #[2-9] /{f=0} f'"
                + " | grep -oE 'u10 [a-zA-Z0-9._]+/'"
                + " | sed 's|u10 ||; s|/$||'"
                + " | grep -ivE 'vicelauncher|systemui|inputmethod|multiwindow|"
                + self + "'"
                + " | head -1);"
                + " if [ -n \"$P\" ]; then am force-stop --user 10 $P;"
                + " echo EXIT:$P; else echo EXIT:NONE; fi";
    }

    /** 副屏「回桌面」：resolve 副驾 Launcher → am start --display 1 --user 10 */
    static String homeCmd() {
        return "C=$(cmd package resolve-activity --user 10 --brief "
                + PASSENGER_LAUNCHER
                + " | grep -oE '[a-zA-Z][a-zA-Z0-9_.]+/[a-zA-Z0-9_./]+' | head -1);"
                + " am start -n ${C:-" + PASSENGER_LAUNCHER_COMP + "}"
                + " --display 1 --user 10 >/dev/null 2>&1 && echo OK || echo ERR";
    }

    /** 启动结果解析 + toast（球内网格与 AppsPage 副驾屏 tab 共用） */
    static void launchViaEngine(android.content.Context c, String pkg, String label) {
        AppCore.exe.execute(() -> {
            String r = AppCore.execAdbOrEngine(launchCmd(pkg, c));
            final String msg;
            if (r != null && r.contains("LAUNCHED:")) {
                msg = "副屏已启动「" + label + "」";
            } else if (r != null && r.contains("NOENT")) {
                msg = "「" + label + "」无启动入口（可能已冻结）";
            } else {
                msg = "副屏启动失败: " + (r == null ? "通道不可用"
                        : r.replaceAll("[{}\"]", " ").trim());
            }
            AppCore.ui.post(() -> AppCore.toast(msg));
        });
    }

    // ---------- 球本体 ----------

    /** 副屏密度缓存（show() 建球时从副屏 display context 取；-1=未取过，退主屏密度）。
     *  外接 HDMI 屏 ROM 配的密度常与主屏不同，窗口尺寸必须按副屏基准换算才不显小 */
    static float subDen = -1f;

    static int dp(android.content.Context c, float v) {
        float den = subDen > 0 ? subDen
                : c.getResources().getDisplayMetrics().density;
        return (int) (v * den * scale(c) + 0.5f);
    }

    /** v3.110d 副屏球缩放系数（prefs floatball2.scale）：ROM 给外接屏配的密度
     *  本身可能就不准（偏小），换算出来仍偏小 → 手动循环兜底，上车点按钮即见效 */
    static float scale(android.content.Context c) {
        return c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getFloat("scale", 1.0f);
    }

    static String scaleLabel(android.content.Context c) {
        float s = scale(c);
        return (s == (int) s ? String.valueOf((int) s) : String.valueOf(s)) + "×";
    }

    static void setScale(android.content.Context c, float s) {
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putFloat("scale", s).apply();
        if (ball != null) { // 已建球 → 立即重建生效（位置记忆保留，loadPos 会夹紧）
            teardown(c);
            if (enabled(c)) {
                show(c);
            }
        }
    }

    /** 缩放循环：1.0 → 1.25 → 1.5 → 1.75 → 1.0，返回新值 */
    static float cycleScale(android.content.Context c) {
        float cur = scale(c);
        float next = cur >= 1.75f ? 1.0f
                : cur >= 1.5f ? 1.75f
                : cur >= 1.25f ? 1.5f : 1.25f;
        setScale(c, next);
        return next;
    }

    static void show(android.content.Context c) {
        if (ball != null) {
            return;
        }
        // v3.110b：基础 context 统一 AppCore.ctx()（application context），
        // 与盲区 HUD 测试窗（实车已证实可行）完全同款——此前开关路径传的是
        // activity context，个别 ROM 对其 createDisplayContext 的窗口 token
        // 归属处理不同。无 AppCore.ctx() 时（极端早期）退回传入 context。
        final android.content.Context c0 = AppCore.ctx() != null ? AppCore.ctx() : c;
        try {
            android.view.Display d = findDisplay(c0);
            if (d == null) {
                // v3.110b：带上实际可见屏列表，一条 toast 即可定位枚举问题
                StringBuilder seen = new StringBuilder();
                try {
                    android.hardware.display.DisplayManager dm = c0
                            .getSystemService(android.hardware.display.DisplayManager.class);
                    for (android.view.Display dd : dm.getDisplays()) {
                        if (seen.length() > 0) {
                            seen.append(',');
                        }
                        seen.append(dd.getDisplayId());
                    }
                } catch (Throwable ignore) {
                }
                AppCore.log("[副屏球] ✗ 未检测到副驾屏（目标 " + displayId(c0)
                        + "，可见屏: " + seen + "）");
                AppCore.toast("未检测到副驾屏（目标 displayId " + displayId(c0)
                        + "，实际可见屏: " + seen + "）");
                return;
            }
            if (!android.provider.Settings.canDrawOverlays(c0)) {
                AppCore.log("[副屏球] ✗ 无悬浮窗权限");
                AppCore.toast("无悬浮窗权限，请先在系统设置授予");
                return;
            }
            // 关键：createDisplayContext → 该屏专属 WM，addView 即落副屏
            //（v3.110b：基础 context 与盲区 HUD 测试窗同款用 AppCore.ctx()；
            //  v3.110c：视图 context 也对齐盲区——用 c0 建视图，dc 只取 WM）
            android.content.Context dc = c0.createDisplayContext(d);
            WindowManager w = dc.getSystemService(WindowManager.class);
            disp = d;
            // v3.110d 缓存副屏密度：球/面板尺寸按副屏基准换算（此前用主屏密度，
            // 外接屏密度配置不同 → 窗口显小）
            try {
                subDen = dc.getResources().getDisplayMetrics().density;
            } catch (Throwable t) {
                subDen = c0.getResources().getDisplayMetrics().density;
            }

            ensureListener(c0); // 建球时顺带注册热插拔

            final int size = dp(c, 44);
            View v = new View(c0); // v3.110c 视图 context 对齐盲区（App context）
            // 样式与主球同款：半透明深灰蓝底 + 青描边 + 白圆心
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(0xA622303B);
            gd.setStroke(dp(c, 1), 0x80B26CDA); // 副屏球用紫描边，与主屏青色区分
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(0xFFF2F2F2);
            int inset = (size - dp(c, 10)) / 2;
            android.graphics.drawable.LayerDrawable ld =
                    new android.graphics.drawable.LayerDrawable(
                            new android.graphics.drawable.Drawable[]{gd, dot});
            ld.setLayerInset(1, inset, inset, inset, inset);
            v.setBackground(ld);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            // v3.110c：安卓 11 无 lp.displayId（编译期已证实），投屏依赖 WM 绑定
            // 的 display context；去掉 FLAG_LAYOUT_NO_LIMITS（盲区实证可行路径
            // 没有它，副屏上可能把窗口渲染到边界外被裁掉）。
            lp.gravity = Gravity.TOP | Gravity.START;
            android.graphics.Point p = new android.graphics.Point();
            d.getRealSize(p);
            int sw = p.x, sh = p.y;
            int[] pos = loadPos(c, sw, sh, size);
            lp.x = pos[0];
            lp.y = pos[1];
            try {
                w.addView(v, lp);
            } catch (Throwable t) {
                // ROM 拦副屏窗口等最坏情况：降级提示 + 自动回关，主屏不受影响
                AppCore.log("[副屏球] ✗ addView 失败: " + t);
                AppCore.toast("副屏球创建失败（ROM 可能限制副屏窗口）: "
                        + t.getMessage());
                c0.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                        .edit().putBoolean("enabled", false).apply();
                return;
            }
            wm2 = w;
            ball = v;

            final android.content.Context fc = c0;
            final WindowManager.LayoutParams flp = lp;
            final float[] downRaw = new float[2];
            final int[] startLp = new int[2];
            final boolean[] moved = new boolean[1];
            final Runnable[] hideRun = new Runnable[1];

            v.setOnTouchListener((vw, ev) -> {
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        gd.setColor(0xCC38516B);
                        v.invalidate();
                        downRaw[0] = ev.getRawX();
                        downRaw[1] = ev.getRawY();
                        startLp[0] = flp.x;
                        startLp[1] = flp.y;
                        moved[0] = false;
                        hideRun[0] = () -> { // 长按 600ms 关副屏球
                            if (!moved[0] && ball != null) {
                                setEnabled(fc, false);
                                AppCore.toast("副屏球已关闭（应用管理页可重新开启）");
                            }
                        };
                        v.postDelayed(hideRun[0], 600);
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float dx = ev.getRawX() - downRaw[0];
                        float dy = ev.getRawY() - downRaw[1];
                        if (!moved[0]
                                && dx * dx + dy * dy > dp(fc, 12) * dp(fc, 12)) {
                            moved[0] = true;
                            v.removeCallbacks(hideRun[0]);
                        }
                        if (moved[0]) {
                            int[] rs = disp == null ? new int[]{sw, sh}
                                    : realSize(disp);
                            flp.x = Math.max(0, Math.min(rs[0] - size,
                                    startLp[0] + (int) dx));
                            flp.y = Math.max(0, Math.min(rs[1] - size,
                                    startLp[1] + (int) dy));
                            try {
                                wm2.updateViewLayout(v, flp);
                            } catch (Throwable ignore) {
                            }
                        }
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        gd.setColor(0xA622303B);
                        v.invalidate();
                        v.removeCallbacks(hideRun[0]);
                        if (!moved[0] && ev.getActionMasked()
                                == android.view.MotionEvent.ACTION_UP) {
                            togglePanel(fc); // 点按：开/关面板
                        } else if (moved[0]) {
                            int[] rs = disp == null ? new int[]{sw, sh}
                                    : realSize(disp);
                            flp.x = (flp.x + size / 2 < rs[0] / 2)
                                    ? 0 : rs[0] - size; // 吸边
                            try {
                                wm2.updateViewLayout(v, flp);
                            } catch (Throwable ignore) {
                            }
                            savePos(fc, flp.x, flp.y);
                        }
                        return true;
                    default:
                        return false;
                }
            });
        } catch (Throwable t) {
            AppCore.log("[副屏球] ✗ show() 异常: " + t);
            AppCore.toast("副屏球创建失败: " + t.getMessage());
        }
    }

    static int[] realSize(android.view.Display d) {
        android.graphics.Point p = new android.graphics.Point();
        d.getRealSize(p);
        return new int[]{p.x, p.y};
    }

    static void teardown(android.content.Context c) {
        dismissPanel();
        if (ball != null) {
            try {
                wm2.removeView(ball);
            } catch (Throwable ignore) {
            }
            ball = null;
        }
    }

    static int[] loadPos(android.content.Context c, int sw, int sh, int size) {
        String p = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString("pos", "");
        String[] xy = p.split(",");
        try {
            if (xy.length == 2) {
                return new int[]{Math.max(0, Math.min(sw - size, Integer.parseInt(xy[0]))),
                        Math.max(0, Math.min(sh - size, Integer.parseInt(xy[1])))};
            }
        } catch (Exception ignore) {
        }
        return new int[]{sw - size - dp(c, 4), sh / 2}; // 默认右缘中部
    }

    static void savePos(android.content.Context c, int x, int y) {
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putString("pos", x + "," + y).apply();
    }

    // ---------- 面板（精简版：快捷一行 + 应用网格；每次打开重建） ----------

    static void togglePanel(android.content.Context c) {
        if (panel != null) {
            dismissPanel();
            return;
        }
        openPanel(c);
    }

    static void dismissPanel() {
        if (panel != null) {
            try {
                wm2.removeView(panel);
            } catch (Throwable ignore) {
            }
            panel = null;
        }
        if (scrim != null) {
            try {
                wm2.removeView(scrim);
            } catch (Throwable ignore) {
            }
            scrim = null;
        }
    }

    static void openPanel(android.content.Context c) {
        try {
            if (wm2 == null || disp == null || ball == null) {
                return;
            }
            if (!android.provider.Settings.canDrawOverlays(c)) {
                return;
            }
            // 全透明遮罩：点面板外任意处收起
            View sc = new View(c);
            sc.setBackgroundColor(0x00000000);
            WindowManager.LayoutParams slp = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            sc.setOnTouchListener((v, ev) -> {
                dismissPanel();
                return true;
            });
            wm2.addView(sc, slp);
            scrim = sc;

            LinearLayout box = buildPanelTree(c);
            int pw = dp(c, FloatBall.PANEL_W);
            box.measure(
                    View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.UNSPECIFIED);
            int ph = box.getMeasuredHeight();

            // 面板落位：球旁弹出，按副屏尺寸夹紧
            WindowManager.LayoutParams flp =
                    (WindowManager.LayoutParams) ball.getLayoutParams();
            int[] rs = realSize(disp);
            boolean leftSide = flp.x + BALL_DP2(c) / 2 < rs[0] / 2;
            WindowManager.LayoutParams plp = new WindowManager.LayoutParams(
                    pw, ViewGroup.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            plp.gravity = Gravity.TOP | Gravity.START;
            plp.x = Math.min(leftSide ? flp.x + BALL_DP2(c) + dp(c, 6)
                    : Math.max(0, flp.x - pw - dp(c, 6)), rs[0] - pw);
            plp.y = Math.max(0, Math.min(rs[1] - ph, flp.y - dp(c, 8)));
            wm2.addView(box, plp);
            panel = box;
        } catch (Throwable t) {
            dismissPanel();
            AppCore.toast("副屏面板打开失败: " + t.getMessage());
        }
    }

    static int BALL_DP2(android.content.Context c) {
        return dp(c, 44);
    }

    static LinearLayout buildPanelTree(android.content.Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 18));
        bg.setColor(0xE61A1E24);
        bg.setStroke(dp(c, 1), 0x1FFFFFFF);
        box.setBackground(bg);
        box.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 8));

        // ---- ① 快捷区：退出应用 / 副屏桌面 ----
        addHeader(box, c, "副屏快捷");
        LinearLayout row = gridRow(c);
        row.addView(cell(c, "✕ 退出应用", () -> {
            dismissPanel();
            exitSubApp(c);
        }));
        row.addView(cell(c, "🏠 副屏桌面", () -> {
            dismissPanel();
            AppCore.exe.execute(() -> {
                String r = AppCore.execAdbOrEngine(homeCmd());
                final boolean ok = r != null && r.contains("OK");
                AppCore.ui.post(() -> AppCore.toast(ok ? "副屏已回桌面"
                        : "回桌面失败: " + (r == null ? "通道不可用"
                        : r.replaceAll("[{}\"]", " ").trim())));
            });
        }));
        box.addView(row);

        // ---- ② 副屏应用区：favs2 4 列图标网格 ----
        java.util.ArrayList<Object[]> appRows = new java.util.ArrayList<>();
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            for (String pkg : favs2(c)) {
                String label;
                android.graphics.drawable.Drawable icon;
                try {
                    // 同包名 user 0 有 → 镜像图标/名字（副驾屏应用大多主屏也装）
                    android.content.pm.ApplicationInfo ai =
                            pm.getApplicationInfo(pkg, 0);
                    label = String.valueOf(pm.getApplicationLabel(ai));
                    icon = pm.getApplicationIcon(pkg);
                } catch (Throwable t) {
                    label = pkg; // user 0 没有：包名 + 默认图标如实降级
                    icon = null;
                }
                appRows.add(new Object[]{label, icon, pkg});
            }
        } catch (Throwable ignore) {
        }
        if (!appRows.isEmpty()) {
            addSep(box, c);
            addHeader(box, c, "应用");
            LinearLayout arow = null;
            for (int i = 0; i < appRows.size(); i++) {
                Object[] o = appRows.get(i);
                if (i % 4 == 0) {
                    arow = gridRow(c);
                    box.addView(arow);
                }
                final String label = (String) o[0];
                final android.graphics.drawable.Drawable icon =
                        (android.graphics.drawable.Drawable) o[1];
                final String pkg = (String) o[2];
                arow.addView(appCell(c, icon, label, () -> {
                    dismissPanel();
                    launchViaEngine(c, pkg, label);
                }));
            }
        }
        return box;
    }

    /** 副屏退出应用（引擎解析 Display#N 段前台包名 → force-stop --user 10） */
    static void exitSubApp(android.content.Context c) {
        AppCore.exe.execute(() -> {
            String r = AppCore.execAdbOrEngine(exitCmd(c));
            String p = null;
            if (r != null && r.contains("EXIT:NONE")) {
                p = "";
            } else if (r != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("EXIT:([\\w.]+)").matcher(r);
                if (m.find()) {
                    p = m.group(1);
                }
            }
            final String fP = p;
            AppCore.ui.post(() -> {
                if (fP == null) {
                    AppCore.toast("副屏前台未识别（通道异常）");
                } else if (fP.isEmpty()) {
                    AppCore.toast("副屏在桌面/系统界面，无可退出的应用");
                } else {
                    AppCore.toast("副屏已退出 " + fP);
                }
            });
        });
    }

    // ---------- 面板控件（样式与 FloatBall 同款，避免引用其 private 级静态成员） ----------

    static LinearLayout gridRow(android.content.Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    static TextView cell(android.content.Context c, String label, Runnable action) {
        TextView tv = new TextView(c);
        tv.setText(label);
        // v3.110d 字号按副屏密度×缩放直接给 px（视图 context 是主屏，sp 会用主屏密度）
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(c, 13));
        tv.setTextColor(0xFFEEEEEE);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setPadding(dp(c, 4), dp(c, 10), dp(c, 4), dp(c, 10));
        tv.setBackground(cardBg(c, 0x14FFFFFF));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(c, 3);
        lp.rightMargin = dp(c, 3);
        lp.topMargin = dp(c, 3);
        lp.bottomMargin = dp(c, 3);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> action.run());
        return tv;
    }

    static LinearLayout appCell(android.content.Context c,
                                android.graphics.drawable.Drawable icon, String label,
                                Runnable action) {
        LinearLayout cell = new LinearLayout(c);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(c, 2), dp(c, 8), dp(c, 2), dp(c, 6));
        cell.setBackground(cardBg(c, 0x14FFFFFF));
        ImageView iv = new ImageView(c);
        if (icon != null) {
            iv.setImageDrawable(icon);
        } else {
            iv.setImageResource(android.R.drawable.sym_def_app_icon);
        }
        cell.addView(iv, new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(c, 10));
        tv.setTextColor(0xFFCCCCCC);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setPadding(dp(c, 2), dp(c, 4), dp(c, 2), 0);
        cell.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(c, 3);
        lp.rightMargin = dp(c, 3);
        lp.topMargin = dp(c, 3);
        lp.bottomMargin = dp(c, 3);
        cell.setLayoutParams(lp);
        cell.setOnClickListener(v -> action.run());
        return cell;
    }

    static android.graphics.drawable.StateListDrawable cardBg(
            android.content.Context c, int normal) {
        GradientDrawable n = new GradientDrawable();
        n.setCornerRadius(dp(c, 10));
        n.setColor(normal);
        GradientDrawable pr = new GradientDrawable();
        pr.setCornerRadius(dp(c, 10));
        pr.setColor(0x38FFFFFF);
        android.graphics.drawable.StateListDrawable sld =
                new android.graphics.drawable.StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pr);
        sld.addState(new int[]{}, n);
        return sld;
    }

    static void addHeader(LinearLayout box, android.content.Context c, String text) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(c, 4), dp(c, 6), dp(c, 4), dp(c, 4));
        View dot = new View(c);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(0xFFB26CDA); // 副屏分区点用紫，与主球青区分
        dot.setBackground(dg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                dp(c, 5), dp(c, 5));
        dlp.rightMargin = dp(c, 6);
        h.addView(dot, dlp);
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(c, 11));
        tv.setTextColor(0x99FFFFFF);
        h.addView(tv);
        box.addView(h);
    }

    static void addSep(LinearLayout box, android.content.Context c) {
        View sep = new View(c);
        sep.setBackgroundColor(0x14FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        lp.leftMargin = dp(c, 4);
        lp.rightMargin = dp(c, 4);
        lp.topMargin = dp(c, 5);
        lp.bottomMargin = dp(c, 5);
        box.addView(sep, lp);
    }
}
