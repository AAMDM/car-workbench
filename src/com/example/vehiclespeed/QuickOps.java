package com.example.vehiclespeed;

import android.content.Context;
import android.widget.Button;

import java.util.HashMap;
import java.util.Map;

/**
 * v3.29 车控快捷操作（大喇叭/后视镜/后备箱/后雾灯）。
 * - 面板页「车控」卡 + 悬浮球「车控」区共用本逻辑（进程级，AppCore.bridge）；
 * - 按钮文本随状态变：写入成功后本地记忆 st_<id>（PersonalAVAS 真机无回读，均本地记忆）；
 * - 无二次确认（用户要求）；点击执行，长按 = 添加/移出悬浮球（prefs 记忆）。
 */
public final class QuickOps {
    private QuickOps() {
    }

    /** 操作定义顺序即显示顺序（v3.39：+无线充电 wless / +全屏分屏 disp） */
    private static final String[] IDS = {"avas", "mirror", "trunk", "fog", "wless", "disp"};

    /** 全部操作 ID（悬浮球遍历用） */
    public static String[] ids() {
        return IDS.clone();
    }

    private static android.content.SharedPreferences p(Context c) {
        return c.getSharedPreferences("quickops", Context.MODE_PRIVATE);
    }

    /** 悬浮球成员与否 */
    public static boolean onBall(Context c, String id) {
        return p(c).getBoolean("ball_" + id, false);
    }

    /** 当前状态文本（面板按钮/悬浮球行共用） */
    public static String label(Context c, String id) {
        return label(id, p(c).getInt("st_" + id, 0));
    }

    /** v3.38：悬浮球卡片高亮用——当前是否为开启态 */
    public static boolean active(Context c, String id) {
        return p(c).getInt("st_" + id, 0) == 1;
    }

    private static String label(String id, int st) {
        switch (id) {
            case "avas":
                return st == 1 ? "大喇叭：开" : "大喇叭：关";
            case "mirror":
                return st == 1 ? "后视镜：折叠" : "后视镜：展开";
            case "trunk":
                return st == 1 ? "后备箱：开" : "后备箱：关";
            case "fog":
                return st == 1 ? "后雾灯：开" : "后雾灯：关";
            case "wless":
                return st == 1 ? "无线充电：开" : "无线充电：关"; // HZ_WPC_ON 0=OFF,1=ON
            case "disp":
                return st == 1 ? "显示：全屏" : "显示：分屏"; // 单开关：点一下切换
        }
        return id;
    }

    /** 面板按钮注册表（toggle 成功后刷新文本） */
    private static final Map<String, Button> panelBtns = new HashMap<>();

    /** 面板页「车控」卡：8 列网格（与快捷任务同款），点击执行 / 长按加入悬浮球 */
    public static void bindPanel(MainActivity act) {
        if (act.llOps == null) {
            return;
        }
        act.llOps.removeAllViews();
        panelBtns.clear();
        android.content.Context c = act;
        float den = c.getResources().getDisplayMetrics().density;
        android.widget.GridLayout grid = new android.widget.GridLayout(c);
        grid.setColumnCount(8);
        grid.setOrientation(android.widget.GridLayout.HORIZONTAL);
        for (String id : IDS) {
            Button b = new Button(c);
            b.setText(label(c, id));
            b.setTextSize(11);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            android.widget.GridLayout.LayoutParams glp =
                    new android.widget.GridLayout.LayoutParams();
            glp.columnSpec = android.widget.GridLayout.spec(
                    android.widget.GridLayout.UNDEFINED, 1f);
            glp.width = 0;
            glp.height = (int) (34 * den);
            glp.topMargin = (int) (4 * den);
            glp.leftMargin = (int) (2 * den);
            glp.rightMargin = (int) (2 * den);
            final String fid = id;
            b.setOnClickListener(v -> toggle(c, fid));
            b.setOnLongClickListener(v -> {
                boolean add = !onBall(c, fid);
                p(c).edit().putBoolean("ball_" + fid, add).apply();
                FloatBall.invalidate(); // 下次开球面板重建出/去条目
                android.widget.Toast.makeText(c,
                        (add ? "已添加到悬浮球：" : "已从悬浮球移除：") + label(c, fid),
                        android.widget.Toast.LENGTH_SHORT).show();
                return true;
            });
            grid.addView(b, glp);
            panelBtns.put(id, b);
        }
        act.llOps.addView(grid);
        initState(c); // 尽力回读初始化三个车控开关状态（AVAS 无回读，维持本地记忆）
    }

    /** 尽力回读 mirror/trunk/fog 当前值（读不到维持本地记忆，不阻塞 UI） */
    private static void initState(Context c) {
        AppCore.exe.execute(() -> {
            long[][] props = {{557843779L}, {557843800L}, {557843759L},
                    {557846273L}}; // v3.39：镜/箱/灯/无线充电
            String[] ids = {"mirror", "trunk", "fog", "wless"};
            for (int i = 0; i < ids.length; i++) {
                if (panelBtns.get(ids[i]) == null) {
                    return; // 面板已重建，放弃本轮
                }
                try {
                    String r = AppCore.bridge != null
                            ? AppCore.bridge.getRawProp(props[i][0], 0) : null;
                    if (r == null || r.contains("\"error\"")) {
                        continue;
                    }
                    org.json.JSONArray a = new org.json.JSONObject(r)
                            .optJSONArray("int32Values");
                    if (a != null && a.length() > 0) {
                        int v = a.getInt(0);
                        if (v == 0 || v == 1) {
                            int old = p(c).getInt("st_" + ids[i], -1);
                            if (old != v) {
                                p(c).edit().putInt("st_" + ids[i], v).apply();
                                postRefresh(ids[i]);
                            }
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
        });
    }

    /** 主线程刷新面板按钮文本 + 置悬浮球脏（下次开面板重建标签） */
    private static void postRefresh(String id) {
        AppCore.ui.post(() -> {
            Button b = panelBtns.get(id);
            if (b != null && b.isAttachedToWindow()) {
                b.setText(label(b.getContext(), id));
            }
            FloatBall.invalidate();
        });
    }

    /** 执行开关（无二次确认；成功才翻转本地状态） */
    public static void toggle(Context c, String id) {
        if (AppCore.bridge == null) {
            AppCore.toast("引擎未连接");
            return;
        }
        int nv = p(c).getInt("st_" + id, 0) == 0 ? 1 : 0;
        final String name = label(id, nv);
        AppCore.exe.execute(() -> {
            String r = null;
            boolean ok = false;
            try {
                switch (id) {
                    case "avas":
                        r = AppCore.bridge.audioExec("set", "setPersonalAVAS:" + nv);
                        break;
                    case "mirror":
                        r = AppCore.bridge.writeProp(557843779L, 0,
                                "{\"int32\":[" + nv + "]}");
                        break;
                    case "trunk":
                        r = AppCore.bridge.writeProp(557843800L, 0,
                                "{\"int32\":[" + nv + "]}");
                        break;
                    case "fog":
                        r = AppCore.bridge.writeProp(557843759L, 0,
                                "{\"int32\":[" + nv + "]}");
                        break;
                    case "wless":
                        // v3.39：无线充电开关 HZ_WPC_ON（PropCatalog 已核实 0=OFF,1=ON）
                        r = AppCore.bridge.writeProp(557846273L, 0,
                                "{\"int32\":[" + nv + "]}");
                        break;
                    case "disp":
                        // v3.39：全屏/分屏切换（ROM 私有事务码，目标=本应用窗口）。
                        // nv=1 → 全屏；nv=0 → 分屏。经引擎双通道执行
                        r = AppCore.execAdbOrEngine(
                                "service call activity 221 s16 "
                                        + c.getPackageName() + " i32 " + nv + " i32 0 i32 0");
                        break;
                }
                // disp 走 service call，成功判据不同（Result: 回包）；其余 prop 写入看 "ok":true
                ok = r != null && (id.equals("disp")
                        ? r.contains("Result:")
                        : r.contains("\"ok\":true"));
            } catch (Throwable t) {
                r = t.getMessage();
            }
            final boolean fok = ok;
            final String fr = r;
            AppCore.ui.post(() -> {
                if (fok) {
                    p(c).edit().putInt("st_" + id, nv).apply();
                    AppCore.toast(name + " ✓");
                    postRefresh(id);
                } else {
                    AppCore.toast(name + " ✗ " + (fr == null ? "无响应" : fr));
                }
            });
            AppCore.log("[车控] " + name + " -> " + (fr == null ? "null" : fr));
        });
    }
}
