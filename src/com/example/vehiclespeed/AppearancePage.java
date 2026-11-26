package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.SeekBar;
import java.io.File;
import java.util.ArrayList;

/**
 * v2.91 应用外观（自 MainActivity 机械迁出，逻辑零改动）。
 * 背景选图/浓度/主题三选一；attachBaseContext 的主题强制留宿主。
 */
public final class AppearancePage {

    private AppearancePage() {
    }

// ---- v2.74 应用背景（Download/Bizhi 选图，支持 GIF） ----
    static Button btnBgPick, btnBgClear, btnThemeSys, btnThemeLight, btnThemeDark;
    static BackgroundView bgView;
    static android.view.View bgVeil;
    static android.widget.SeekBar sbBgAlpha;
    static String bgPath;

    /** v2.74：背景层初始化（恢复上次设置） */
    static void initBackground(MainActivity act) {
        FloatBall.invalidate(); // v3.07：recreate（切主题/系统深浅色）后作废悬浮球面板缓存
        bgView = (BackgroundView) act.findViewById(R.id.bgView);
        bgVeil = act.findViewById(R.id.bgVeil);
        sbBgAlpha = (android.widget.SeekBar) act.findViewById(R.id.sbBgAlpha);
        btnBgPick = (Button) act.findViewById(R.id.btnBgPick);
        btnBgClear = (Button) act.findViewById(R.id.btnBgClear);
        bgPath = act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).getString("bg_path", null);
        sbBgAlpha.setProgress(act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).getInt("bg_alpha", 25));
        sbBgAlpha.setOnSeekBarChangeListener(new android.widget.SeekBar
                .OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar s, int v, boolean fromUser) {
                act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).edit().putInt("bg_alpha", v).apply();
                applyBgVeil(act);
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar s) {
            }
        });
        btnBgPick.setOnClickListener(v -> pickBackground(act));
        btnBgClear.setOnClickListener(v -> {
            bgPath = null;
            act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).edit().remove("bg_path").apply();
            bgView.setSource(null);
            applyBgVeil(act);
            act.toast("已恢复默认背景");
        });
        if (bgPath != null && new File(bgPath).isFile()) {
            act.executor.execute(() -> {
                bgView.setSource(bgPath);
                act.ui.post(() -> applyBgVeil(act));
            });
        } else {
            bgPath = null;
            applyBgVeil(act);
        }
        initThemeSwitch(act); // v2.82：主题三选一（工具页·外观卡）
    }

    /** v2.82：主题三选一（0跟随系统 1浅色 2深色）——prefs + act.recreate 换肤 */
    static void initThemeSwitch(MainActivity act) {
        btnThemeSys = (Button) act.findViewById(R.id.btnThemeSys);
        btnThemeLight = (Button) act.findViewById(R.id.btnThemeLight);
        btnThemeDark = (Button) act.findViewById(R.id.btnThemeDark);
        markThemeBtn(act, act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).getInt("theme_mode", 0));
        android.view.View.OnClickListener l = v -> {
            int mode = v.getId() == R.id.btnThemeSys ? 0
                    : v.getId() == R.id.btnThemeLight ? 1 : 2;
            int cur = act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).getInt("theme_mode", 0);
            markThemeBtn(act, mode);
            if (mode != cur) {
                act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).edit()
                        .putInt("theme_mode", mode).apply();
                act.recreate(); // 重建 Activity → 新配置下整套 token 重解析
            }
        };
        btnThemeSys.setOnClickListener(l);
        btnThemeLight.setOnClickListener(l);
        btnThemeDark.setOnClickListener(l);
    }

    static void markThemeBtn(MainActivity act, int mode) {
        android.util.TypedValue tv = new android.util.TypedValue();
        act.getTheme().resolveAttribute(android.R.attr.colorAccent, tv, true);
        int on = tv.data;
        int off = act.getResources().getColor(R.color.text_secondary, act.getTheme());
        btnThemeSys.setTextColor(mode == 0 ? on : off);
        btnThemeLight.setTextColor(mode == 1 ? on : off);
        btnThemeDark.setTextColor(mode == 2 ? on : off);
    }

    /** v2.83：主题强制（0跟随系统 1浅色 2深色）——attachBaseContext +
     *  createConfigurationContext（API 17+ 正式 API，不依赖 ROM 是否回调钩子）。
     *  此阶段无 Activity 上下文，直接用 base 读 prefs。 */
    static void applyBgVeil(MainActivity act) {
        float a = bgPath != null ? sbBgAlpha.getProgress() / 100f : 1f;
        bgVeil.setAlpha(a);
    }

    /** 引擎 fsFind 扫 Download/Bizhi 图片列表 → 点选生效 */
    static void pickBackground(MainActivity act) {
        final IVehicleBridge b = act.bridge;
        if (b == null) {
            act.toast("引擎未连接，无法列目录");
            return;
        }
        act.executor.execute(() -> {
            String dir = "/sdcard/Download/Bizhi";
            String[] exts = {".jpg", ".jpeg", ".png", ".webp", ".gif"};
            StringBuilder ej = new StringBuilder("[");
            for (int i = 0; i < exts.length; i++) {
                ej.append('"').append(exts[i]).append('"').append(i < exts.length - 1 ? "," : "");
            }
            ej.append("]");
            java.util.List<String> imgs = new ArrayList<>();
            try {
                String r = b.fsFind(new org.json.JSONArray().put(dir).toString(), 0, ej.toString());
                org.json.JSONObject o = new org.json.JSONObject(r);
                if (o.optBoolean("ok")) {
                    org.json.JSONArray fs = o.optJSONArray("files");
                    if (fs != null) {
                        for (int i = 0; i < fs.length(); i++) {
                            String p2 = fs.getJSONObject(i).optString("p");
                            String low = p2.toLowerCase();
                            for (String e : exts) {
                                if (low.endsWith(e)) {
                                    imgs.add(p2);
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            final java.util.List<String> fImgs = imgs;
            act.ui.post(() -> {
                if (fImgs.isEmpty()) {
                    act.toast("Download/Bizhi 目录无图片（手机互传上传后点刷新重试）");
                    return;
                }
                String[] names = new String[fImgs.size()];
                for (int i = 0; i < fImgs.size(); i++) {
                    String p3 = fImgs.get(i);
                    names[i] = p3.substring(p3.lastIndexOf('/') + 1);
                }
                new AlertDialog.Builder(act)
                        .setTitle("选择背景（" + fImgs.size() + " 张）")
                        .setItems(names, (d, w) -> {
                            bgPath = fImgs.get(w);
                            act.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE).edit()
                                    .putString("bg_path", bgPath).apply();
                            act.executor.execute(() -> {
                                bgView.setSource(bgPath);
                                act.ui.post(() -> applyBgVeil(act));
                            });
                            act.toast("背景已设置");
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    /** onResume：GIF 恢复播放 */
    static void resumeBg() {
        if (bgView != null) {
            bgView.setPaused(false);
        }
    }

    /** onPause：GIF 冻结（省电闸①） */
    static void pauseBg() {
        if (bgView != null) {
            bgView.setPaused(true);
        }
    }
}
