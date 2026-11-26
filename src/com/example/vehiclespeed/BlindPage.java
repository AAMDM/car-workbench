package com.example.vehiclespeed;

import android.view.View;
import android.widget.ArrayAdapter;
import android.content.Context;
import java.io.File;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.TextView;
import android.content.Intent;
import android.net.Uri;

/**
 * v2.90 盲区辅助页（自 MainActivity 机械迁出，逻辑零改动）。
 */
public final class BlindPage {

    private BlindPage() {
    }

// ---- 盲区辅助（v2.59：转向灯联动悬浮窗，显示对应侧摄像头） ----
    static long PROP_TURN_LIGHT = 557844605L; // 0=关 1=左 2=右 3=双跳
    static TextView tvBlindStatus;
    static Button btnBlindMaster;
    static android.widget.Spinner spBlindTimeout, spBlindSize, spBlindSpeed, spBlindZoom;
    static boolean blindOn;                 // 总开关（含订阅）
    static boolean blindSubscribed;         // 订阅槽归属标志
    static int blindSide = -1;              // 当前悬浮窗侧别（2=左 3=右）
    static long blindTimeoutMs = 5000;
    static float blindSizeFrac = 0.5f;      // 窗宽占屏比
    static int blindSpeedMin = 0;           // v2.64：车速条件（0=不限，km/h）
    static float blindZoom = 1.35f;         // v2.66：画面放大（裁鱼眼黑边）
    static android.os.Handler blindHide = new Handler(Looper.getMainLooper());
    static android.view.WindowManager blindWm;
    static android.view.View blindRoot;     // 悬浮窗根（FrameLayout）
    static android.view.TextureView blindTv;
    static TextView blindLabel;
    static SentryPreview blindPrev;
    static int blindLastX = Integer.MIN_VALUE; // v2.63：拖动后记忆位置（prefs 持久化）
    static int blindLastY = Integer.MIN_VALUE;
    static Runnable blindHideRun; // 延迟初始化（捕获 act）

    // ---- v3.15~v3.18：HUD 副屏显示 + 防定格 + 首帧后开窗 ----
    static Button btnBlindPos, btnHudTest;
    static boolean hudMode;             // 显示位置：false=主屏 true=HUD 副屏（prefs: hud_mode）
    static int hudDisplayId = 2;        // HUD 屏 displayId（长按位置按钮可输入，prefs: hud_id）
    static android.view.WindowManager hudTestWm;  // HUD 测试窗
    static android.view.View hudTestRoot;
    static Runnable hudTestCloseRun;    // 测试窗 5 秒自动关定时器
    static boolean blindRevealed;       // v3.18：窗口是否已显形（首帧相机画面上屏前保持全透明）
    static boolean blindBorrow;         // v3.27：借帧模式（行车记录仪占用相机，画面由其 GL 管线旁路）
    static int blindBorrowLane = -1;    // v3.27：借帧路别
    static boolean blindUseBorrow = true; // v3.42：借帧画面开关（关=录制中盲区自开相机）
    static Button btnBlindBorrow;       // v3.42：借帧开关按钮
    static boolean blindCamOpened;      // v3.20：相机已开路——空 buffer 帧不算首帧，开路后的帧更新才显形
    static int blindFrameCount;         // v3.21：开路后帧计数，第 2 帧到达才显形（此时第 1 帧必然已
                                        // 渲染上屏；单帧显形会撞上 TextureView 空纹理期，透出背景色）

    static void initBlind(MainActivity act) {
        act.navBlind = (TextView) act.findViewById(R.id.navBlind);
        act.pageBlind = act.findViewById(R.id.pageBlind);
        tvBlindStatus = (TextView) act.findViewById(R.id.tvBlindStatus);
        btnBlindMaster = (Button) act.findViewById(R.id.btnBlindMaster);
        spBlindTimeout = (android.widget.Spinner) act.findViewById(R.id.spBlindTimeout);
        spBlindSize = (android.widget.Spinner) act.findViewById(R.id.spBlindSize);
        act.navBlind.setOnClickListener(v -> act.showPage("blind"));
        blindLastX = act.getSharedPreferences("blind", android.content.Context.MODE_PRIVATE).getInt("x", Integer.MIN_VALUE);
        blindLastY = act.getSharedPreferences("blind", android.content.Context.MODE_PRIVATE).getInt("y", Integer.MIN_VALUE);        btnBlindMaster.setOnClickListener(v -> toggleBlind(act));
        // v3.41：Activity 重建镜像同步——blindOn 是进程级静态，重建后功能与订阅仍在，
        // 但新视图是布局默认文案（"开启盲区辅助"），与真实状态相反，再点一下反而会关掉
        if (blindOn) {
            btnBlindMaster.setText("关闭盲区辅助");
            tvBlindStatus.setText("监听转向灯中（0x2140087d）");
        }
        // v2.60：手动触发（调试用，与转向灯联动同一链路）
        act.findViewById(R.id.btnBlindLeft).setOnClickListener(v -> checkSpeedThenShow(act, 2, true));
        act.findViewById(R.id.btnBlindRight).setOnClickListener(v -> checkSpeedThenShow(act, 3, true));
        act.findViewById(R.id.btnBlindHide).setOnClickListener(v -> {
            hideBlindWindow(act);
            tvBlindStatus.setText("手动收起");
        });
        act.findViewById(R.id.btnBlindOverlayPerm).setOnClickListener(v -> {
            try {
                act.startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Throwable t) {
                act.toast("跳转失败: " + t.getMessage());
            }
        });
        String[] to = {"3 秒", "5 秒（默认）", "8 秒", "不自动关"};
        // v3.15：显示位置（主屏 / HUD 副屏）+ HUD 测试窗
        android.content.SharedPreferences bpf =
                AppCore.ctx().getSharedPreferences("blind", android.content.Context.MODE_PRIVATE);
        hudMode = bpf.getBoolean("hud_mode", false);
        hudDisplayId = bpf.getInt("hud_id", 2);
        // v3.42：借帧画面开关（默认开）——关=记录仪/四向录制中盲区自开相机，
        // 不走 QuadRecorder GL 旁路补帧
        blindUseBorrow = bpf.getBoolean("borrow", true);
        btnBlindBorrow = (Button) act.findViewById(R.id.btnBlindBorrow);
        updateBorrowBtnText();
        btnBlindBorrow.setOnClickListener(v -> {
            blindUseBorrow = !blindUseBorrow;
            bpf.edit().putBoolean("borrow", blindUseBorrow).apply();
            updateBorrowBtnText();
            AppCore.log("[盲区] 借帧画面: " + (blindUseBorrow ? "开" : "关（录制中自开相机）"));
            if (blindSide >= 0) { // 显示中切换：重建窗口立即生效
                int side = blindSide;
                hideBlindWindow(act);
                showBlindWindow(act, side);
            }
        });
        btnBlindPos = (Button) act.findViewById(R.id.btnBlindPos);
        btnHudTest = (Button) act.findViewById(R.id.btnHudTest);
        btnBlindPos.setOnClickListener(v -> {
            hudMode = !hudMode;
            bpf.edit().putBoolean("hud_mode", hudMode).apply();
            updatePosBtnText();
            if (blindSide >= 0) { // 显示中切换位置：重建窗口
                int side = blindSide;
                hideBlindWindow(act);
                showBlindWindow(act, side);
            }
        });
        btnBlindPos.setOnLongClickListener(v -> { // v3.16：长按直接输入 HUD 屏 ID
            showHudIdDialog(act);
            return true;
        });
        btnHudTest.setOnClickListener(v -> toggleHudTest());
        updatePosBtnText();
        spBlindTimeout.setAdapter(new ArrayAdapter<>(act,
                android.R.layout.simple_spinner_dropdown_item, to));
        spBlindTimeout.setSelection(1);
        spBlindTimeout.setOnItemSelectedListener(new android.widget.AdapterView
                .OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                blindTimeoutMs = new long[]{3000, 5000, 8000, Long.MAX_VALUE}[pos];
                if (blindSide >= 0) {
                    resetBlindTimer(act); // 改设置即时生效
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        String[] sz = {"小（35%）", "中（50%，默认）", "大（65%）", "80%", "全宽（100%）"};
        spBlindSize.setAdapter(new ArrayAdapter<>(act,
                android.R.layout.simple_spinner_dropdown_item, sz));
        // v2.64：窗口大小持久化
        spBlindSize.setSelection(act.getSharedPreferences("blind", android.content.Context.MODE_PRIVATE)
                .getInt("size", 1), false);
        spBlindSize.setOnItemSelectedListener(new android.widget.AdapterView
                .OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                blindSizeFrac = new float[]{0.35f, 0.5f, 0.65f, 0.8f, 1.0f}[pos];
                AppCore.ctx().getSharedPreferences("blind", android.content.Context.MODE_PRIVATE).edit()
                        .putInt("size", pos).apply();
                if (blindSide >= 0) { // 显示中改大小：重建窗口
                    int side = blindSide;
                    hideBlindWindow(act);
                    showBlindWindow(act, side);
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        // v2.64：车速条件（手动调试不受限）
        String[] spd = {"不限", "≥10 km/h", "≥20 km/h", "≥30 km/h"};
        spBlindSpeed = (android.widget.Spinner) act.findViewById(R.id.spBlindSpeed);
        spBlindSpeed.setAdapter(new ArrayAdapter<>(act,
                android.R.layout.simple_spinner_dropdown_item, spd));
        spBlindSpeed.setSelection(act.getSharedPreferences("blind", android.content.Context.MODE_PRIVATE)
                .getInt("spd", 0), false);
        spBlindSpeed.setOnItemSelectedListener(new android.widget.AdapterView
                .OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                blindSpeedMin = new int[]{0, 10, 20, 30}[pos];
                AppCore.ctx().getSharedPreferences("blind", android.content.Context.MODE_PRIVATE).edit()
                        .putInt("spd", pos).apply();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        // v2.66：画面放大（裁鱼眼黑边）
        spBlindZoom = (android.widget.Spinner) act.findViewById(R.id.spBlindZoom);
        spBlindZoom.setAdapter(new ArrayAdapter<>(act,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"原始 1.0", "标准 1.35（默认）", "1.45", "大 1.6"}));
        spBlindZoom.setSelection(act.getSharedPreferences("blind", android.content.Context.MODE_PRIVATE)
                .getInt("zoom", 1), false);
        spBlindZoom.setOnItemSelectedListener(new android.widget.AdapterView
                .OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                blindZoom = new float[]{1.0f, 1.35f, 1.45f, 1.6f}[pos];
                AppCore.ctx().getSharedPreferences("blind", android.content.Context.MODE_PRIVATE).edit()
                        .putInt("zoom", pos).apply();
                applyBlindZoom(act); // 即时生效
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
    }

    /** 总开关：订阅转向灯 + 校验悬浮窗权限 + 相机仲裁 */
    static void toggleBlind(MainActivity act) {
        if (blindOn) {
            blindOn = false;
            blindStopSub(act);
            hideBlindWindow(act);
            saveBlindOn(false); // v3.23：记住状态
            btnBlindMaster.setText("开启盲区辅助");
            tvBlindStatus.setText("盲区辅助已关闭");
            act.log("[盲区] 已关闭");
            return;
        }
        if (!android.provider.Settings.canDrawOverlays(act)) {
            act.toast("请先授予悬浮窗权限（跳转设置，授权后回来再开）");
            try {
                act.startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Throwable ignore) {
            }
            return;
        }
        if (AppCore.countRecording() > 0 || (AppCore.quadRec != null && AppCore.quadRec.isRecording())
                || QuadPage.demoRunning()) { // v3.14
            act.toast("哨兵/四向 正在使用相机，先停止录制再开启");
            return;
        }
        blindOn = true;
        btnBlindMaster.setText("关闭盲区辅助");
        tvBlindStatus.setText("监听转向灯中（0x2140087d）");
        blindStartSub(act);
        saveBlindOn(true); // v3.23：记住状态（App 重启自动恢复）
        act.log("[盲区] 已开启（超时 " + blindTimeoutMs + "ms，窗宽 " + blindSizeFrac + "）");
    }

    /** v3.23：盲区开关状态落库 */
    private static void saveBlindOn(boolean on) {
        AppCore.ctx().getSharedPreferences("blind", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("on", on).apply();
    }

    /** v3.23：引擎连接就绪后自动恢复上次的盲区开关状态（App 重启也能恢复）。
     *  v3.43：改收 Context——看门狗重连（Activity 可能已死）也能调；
     *  UI 控件为空（页面未建/Activity 已死）时静默跳过文案更新。 */
    static void autoResume(android.content.Context act) {
        if (blindOn) { // v3.41：静态态仍在（Activity 重建场景）→ 订阅活着，只镜像 UI
            if (btnBlindMaster != null) {
                btnBlindMaster.setText("关闭盲区辅助");
            }
            if (tvBlindStatus != null) {
                tvBlindStatus.setText("监听转向灯中（0x2140087d）");
            }
            return;
        }
        if (!act.getSharedPreferences("blind", android.content.Context.MODE_PRIVATE)
                .getBoolean("on", false)) {
            return;
        }
        if (!android.provider.Settings.canDrawOverlays(act)) {
            saveBlindOn(false); // 无悬浮窗权限不恢复并回写，避免"状态开着但弹不出窗"
            AppCore.log("[盲区] 上次为开启状态，但无悬浮窗权限 → 未恢复");
            return;
        }
        blindOn = true;
        if (btnBlindMaster != null) {
            btnBlindMaster.setText("关闭盲区辅助");
        }
        if (tvBlindStatus != null) {
            tvBlindStatus.setText("监听转向灯中（已自动恢复）");
        }
        blindStartSub(act);
        AppCore.log("[盲区] 已自动恢复上次开启的盲区辅助");
    }

    /** 订阅转向灯（v3.23：登记到 AppCore 订阅协调器，合并订阅不互杀） */
    static void blindStartSub(android.content.Context act) { // v3.14：Context 化
        if (AppCore.bridge == null) {
            AppCore.toast("引擎未连接，无法订阅转向灯");
            blindOn = false;
            btnBlindMaster.setText("开启盲区辅助");
            saveBlindOn(false);
            return;
        }
        AppCore.subAdd("blind", new long[]{PROP_TURN_LIGHT});
        blindSubscribed = true;
    }

    static void blindStopSub(MainActivity act) {
        if (!blindSubscribed) {
            return;
        }
        blindSubscribed = false;
        AppCore.subRemove("blind"); // v3.23：只移除自己的需求，合并集为空才真正退订
    }

    /** 转向灯事件（handleEvent 分发）：0=关 1=左 2=右 3=双跳。
     *  v3.23：返回是否为转向灯事件（合并订阅后非转向灯事件要继续走 UI 分发） */
    static boolean handleBlindEvent(android.content.Context act, String json) { // v3.14：Context 化
        final String propStr = MainActivity.jsonNum(json, "prop");
        long prop;
        try {
            prop = Long.parseLong(propStr);
        } catch (Exception e) {
            return false;
        }
        if (prop != PROP_TURN_LIGHT) {
            return false;
        }
        int vi;
        try {
            org.json.JSONArray a = new org.json.JSONObject(json).optJSONArray("int32");
            vi = a != null && a.length() > 0 ? a.getInt(0) : -1;
        } catch (Exception e) {
            return true; // 转向灯事件但解析失败：已处理，不重复分发
        }
        if (vi == Integer.MIN_VALUE) {
            return true; // CAN 失效值：转向灯事件已处理（不触发）
        }
        AppCore.ui.post(() -> { // v3.14
            if (!blindOn) {
                return;
            }
            if (vi == 1 || vi == 2) {
                int lane = (vi == 1) ? 2 : 3; // SENTRY 路序：左=2 右=3
                checkSpeedThenShow(act, lane, false);
            } // 0=回位不收起（轻拨只闪 3 秒，交给超时自动关）；3=双跳保持现状
        });
        return true; // 转向灯事件已处理（v3.23）
    }

    /** v2.64：车速门禁后显示（联动受车速条件约束；手动调试直通） */
    static void checkSpeedThenShow(android.content.Context act, int lane, boolean manual) { // v3.14：Context 化
        if (manual || blindSpeedMin <= 0) {
            showBlindSide(act, lane);
            return;
        }
        AppCore.exe.execute(() -> {
            double v = SentryPage.readF(act, 559941197L); // HZ_SPEED_STATUS，失败 NaN
            boolean pass = !Double.isNaN(v) && v >= blindSpeedMin;
            AppCore.ui.post(() -> { // v3.14
                if (pass) {
                    showBlindSide(act, lane);
                } else {
                    tvBlindStatus.setText(String.format(java.util.Locale.US,
                            "车速 %.0f km/h < %d，未显示（限速条件生效中）", v, blindSpeedMin));
                }
            });
        });
    }

    /** 显示某侧（防重复：同侧显示中只刷新计时；换侧重建窗口） */
    static void showBlindSide(android.content.Context act, int lane) { // v3.14：Context 化
        if (blindSide == lane) {
            resetBlindTimer(act);
            tvBlindStatus.setText(MainActivity.SENTRY_POS[lane] + "侧显示中（计时已刷新）");
            return;
        }
        // v3.32：quadRec 录制中（行车记录仪/哨兵四向）不再拦——放行到 showBlindWindow
        // 由其借帧判定接管（Quad 管线旁路补帧）；单路哨兵录制（countRecording）与
        // demo 预览非 Quad 管线、无帧可借，维持跳过
        if (AppCore.countRecording() > 0 || QuadPage.demoRunning()) { // v3.14
            tvBlindStatus.setText("相机被哨兵/预览 占用，跳过本次");
            return;
        }
        hideBlindWindow(act);
        blindSide = lane;
        showBlindWindow(act, lane);
        tvBlindStatus.setText(MainActivity.SENTRY_POS[lane] + "转向灯 → 悬浮窗显示中");
    }

    static void showBlindWindow(android.content.Context act, int lane) { // v3.14：Context 化
        try {
            // v3.15：HUD 模式用副屏 displayContext（WM/尺寸都按 HUD 屏算），主屏模式不变
            android.content.Context dctx = AppCore.ctx();
            if (hudMode) {
                dctx = AppCore.ctx().createDisplayContext(hudDisplay());
            }
            android.view.WindowManager wm = (android.view.WindowManager)
                    dctx.getSystemService(Context.WINDOW_SERVICE);
            int sw = dctx.getResources().getDisplayMetrics().widthPixels;
            int w = (int) (sw * blindSizeFrac);
            int h = w * 9 / 16; // v2.66：16:9 横带（配画面放大裁鱼眼黑边）
            android.widget.FrameLayout root = new android.widget.FrameLayout(AppCore.ctx()); // v3.14
            // v3.20：只给触发侧一条粗色边（左视角→左侧绿边，右视角→右侧琥珀橙边），
            // 其余三边 0 padding 无边框；用 padding 露出背景色当边，TextureView 自动内缩
            float dden = AppCore.ctx().getResources().getDisplayMetrics().density;
            int edge = Math.round(7 * dden);
            int accent = 0xFF26C6DA; // v3.22：左右统一柔和青色（醒目不刺眼，夜间不累眼）
            root.setBackgroundColor(accent);
            root.setPadding(lane == 2 ? edge : 0, 0, lane == 3 ? edge : 0, 0);
            blindTv = new android.view.TextureView(AppCore.ctx()); // v3.14
            root.addView(blindTv, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            // v3.21：去掉窗口文字标签——窗口只留画面+侧别色边（用户要求）
            blindLabel = null;
            android.view.WindowManager.LayoutParams lp =
                    new android.view.WindowManager.LayoutParams(
                            w, h, android.view.WindowManager.LayoutParams
                            .TYPE_APPLICATION_OVERLAY,
                            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                            android.graphics.PixelFormat.TRANSLUCENT);
            if (hudMode) { // v3.15：HUD 无触摸 → 固定居中，不挂拖动，忽略记忆坐标
                lp.gravity = android.view.Gravity.CENTER;
            } else {
                lp.x = blindLastX != Integer.MIN_VALUE ? blindLastX : sw - w - 20;
                lp.y = blindLastY != Integer.MIN_VALUE ? blindLastY : 200;
                lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                // 拖动：v2.62 整窗任意位置可拖（TextureView 不消费触摸，事件落到根布局）
                android.view.View.OnTouchListener drag = new android.view.View.OnTouchListener() {
                    float downX, downY;
                    int px, py;

                    @Override
                    public boolean onTouch(View v, android.view.MotionEvent ev) {
                        switch (ev.getAction()) {
                            case android.view.MotionEvent.ACTION_DOWN:
                                downX = ev.getRawX();
                                downY = ev.getRawY();
                                px = lp.x;
                                py = lp.y;
                                return true;
                            case android.view.MotionEvent.ACTION_MOVE:
                                lp.x = px + (int) (ev.getRawX() - downX);
                                lp.y = py + (int) (ev.getRawY() - downY);
                                try {
                                    wm.updateViewLayout(root, lp);
                                } catch (Throwable ignore) {
                                }
                                return true;
                            case android.view.MotionEvent.ACTION_UP:
                                // v2.63：松手记住位置（prefs 持久化，重启 App 仍有效）
                                blindLastX = lp.x;
                                blindLastY = lp.y;
                                AppCore.ctx().getSharedPreferences("blind", android.content.Context.MODE_PRIVATE).edit()
                                        .putInt("x", blindLastX).putInt("y", blindLastY).apply();
                                return true;
                        }
                        return false;
                    }
                };
                root.setOnTouchListener(drag); // 挂根布局：整窗可拖（v2.61 只挂标签，画面区拖不动）
            }
            // v3.18：先挂首帧监听再 addView——available 时才转发给预览引擎（attach 幂等，
            // 此时走直接 open 分支、不会覆盖本 listener），首帧 updated 后显形
            blindTv.setSurfaceTextureListener(new android.view.TextureView.SurfaceTextureListener() {

                @Override
                public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) {
                    if (blindBorrow && blindPrev == null) { // v3.27：借帧模式 → 注册给记录仪引擎
                        registerBorrow(st);
                        return;
                    }
                    if (blindPrev != null && blindTv != null) {
                        blindPrev.attach(blindTv); // 转发给预览引擎（幂等）
                    }
                }

                @Override
                public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) {
                }

                @Override
                public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) {
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {
                    // v3.21：双帧确认——第 1 帧进 SurfaceTexture 时 View 层可能还没渲染，
                    // 这时显形会露出空纹理（透背景成纯色块）；第 2 帧到达说明第 1 帧已上屏
                    if (blindCamOpened) {
                        blindFrameCount++;
                        if (blindFrameCount >= 2) {
                            AppCore.ui.post(() -> revealBlind(act));
                        }
                    }
                }
            });
            blindRevealed = false;
            blindCamOpened = false; // v3.20：复位，等本轮 onOpened
            blindFrameCount = 0;    // v3.21：帧计数复位
            blindWm = wm;
            wm.addView(root, lp);
            root.setAlpha(0f); // v3.18：先隐形等首帧，用户看到的是"带画面出现"而非"黑窗慢慢出图"
            blindRoot = root;
            // v3.18 兜底：4 秒仍未显形（相机慢/异常无回调）→ 强制开路+显形，不隐形僵死
            blindHide.postDelayed(() -> {
                if (!blindRevealed && blindRoot != null) {
                    AppCore.log("[盲区] 首帧 4s 未到，强制显形兜底");
                    if (blindPrev != null && blindTv != null) {
                        blindPrev.attach(blindTv); // 幂等：已开路直接跳过
                    }
                    revealBlind(act);
                }
            }, 4000);
            // 相机挂悬浮窗的 TextureView
            String[] ids = SentryPrefs.camIds(act);
            if (ids == null || lane >= ids.length) {
                AppCore.log("[盲区] ✗ 无 " + MainActivity.SENTRY_POS[lane] + " 路相机 ID"); // v3.14
                hideBlindWindow(act);
                return;
            }
            // v3.27：行车记录仪占用四路相机 → 借帧模式（画面由记录仪 GL 管线旁路输出，
            // 不再自己开相机）；v3.42：借帧画面开关关闭时跳过本分支 → 盲区自开相机
            //（盲区相机与四路环绕相机不同 ID，实测可并发；失败走 v3.18 黑窗兜底）
            QuadRecorder qr = AppCore.quadRec;
            if (qr != null && qr.isRecording() && blindUseBorrow) {
                blindBorrow = true;
                blindBorrowLane = lane;
                blindCamOpened = true; // 借帧无相机 onOpened 回调，直接放行帧计数显形
                if (blindTv.isAvailable()) {
                    registerBorrow(blindTv.getSurfaceTexture());
                } // else 等 SurfaceTextureListener.onSurfaceTextureAvailable 注册
                AppCore.log("[盲区] " + MainActivity.SENTRY_POS[lane]
                        + " 相机被行车记录仪占用 → 借帧模式");
                return;
            }
            blindBorrow = false;
            blindPrev = new SentryPreview(act, ids[lane], new SentryCamListener() {
                @Override
                public void onOpened(String camId, android.util.Size size) {
                    AppCore.log("[盲区] " + MainActivity.SENTRY_POS[lane] + " 相机已开 " // v3.14
                            + (size != null ? size.getWidth() + "x" + size.getHeight() : ""));
                    blindCamOpened = true; // v3.20：之后的第一次帧更新才是真相机画面
                    applyBlindZoom(act); // v2.66：按流宽高比放大居中，裁掉鱼眼黑边
                }

                @Override
                public void onError(String camId, String msg) {
                    AppCore.log("[盲区] ✗ " + MainActivity.SENTRY_POS[lane] + " 相机错误: " + msg); // v3.14
                    if (!blindRevealed) { // v3.18：相机开路失败也强制显形（黑窗+标签），不隐形僵死
                        AppCore.ui.post(() -> {
                            if (!blindRevealed && blindRoot != null) {
                                AppCore.log("[盲区] 相机开路失败，强制显形（黑窗兜底）");
                                revealBlind(act);
                            }
                        });
                    }
                }

                @Override
                public void onRecordStarted(String camId, File file, android.util.Size size) {
                }

                @Override
                public void onRecordStopped(String camId, File file, boolean ok) {
                }

                @Override
                public void onRecordError(String camId, String msg, File partial) {
                }
            });
            if (blindTv.isAvailable()) { // 罕见：Surface 已就绪 → 直接转发（open 分支不覆盖 listener）
                blindPrev.attach(blindTv);
            } // 否则等上面 SurfaceTextureListener.onSurfaceTextureAvailable 转发
        } catch (Throwable t) {
            AppCore.log("[盲区] ✗ 悬浮窗创建失败: " + t.getMessage() // v3.14
                    + "（检查悬浮窗权限）");
            blindSide = -1;
        }
    }

    /** v3.27：借帧注册（把盲区窗 TextureView 的 Surface 注册给记录仪引擎；主线程调用） */
    static void registerBorrow(android.graphics.SurfaceTexture st) {
        QuadRecorder qr = AppCore.quadRec;
        if (qr == null || st == null || blindBorrowLane < 0) {
            return;
        }
        try {
            st.setDefaultBufferSize(1280, 960); // 与相机流一致，保证借帧画质
            qr.setAuxSurface(new android.view.Surface(st), blindBorrowLane, 1280, 960);
        } catch (Throwable t) {
            AppCore.log("[盲区] 借帧注册失败: " + t.getMessage());
        }
    }

    /** v3.27：记录仪起录时若盲区窗已开 → 主动补挂借帧（DashcamPage 回调） */
    static void requestBorrowFrame() {
        if (!blindOn || blindRoot == null || blindSide < 0) {
            return;
        }
        QuadRecorder qr = AppCore.quadRec;
        if (qr == null || !qr.isRecording()) {
            return;
        }
        blindBorrow = true;
        blindBorrowLane = blindSide;
        blindCamOpened = true;
        if (blindTv != null && blindTv.isAvailable()) {
            registerBorrow(blindTv.getSurfaceTexture());
        }
        AppCore.log("[盲区] 行车记录仪起录 → 切借帧模式");
    }

    /** v3.15：取 HUD 目标屏（不存在/invalid 直接抛异常 → 走外层 catch，不崩） */
    static android.view.Display hudDisplay() {
        android.hardware.display.DisplayManager dm =
                (android.hardware.display.DisplayManager) AppCore.ctx()
                        .getSystemService(android.content.Context.DISPLAY_SERVICE);
        android.view.Display d = dm.getDisplay(hudDisplayId);
        if (d == null || !d.isValid()) {
            throw new IllegalStateException("display " + hudDisplayId + " 不存在");
        }
        return d;
    }

    /** v3.18：首帧上屏后显形（幂等），超时计时从看见画面起算 */
    static void revealBlind(android.content.Context act) {
        if (blindRevealed || blindRoot == null) {
            return;
        }
        blindRevealed = true;
        blindRoot.setAlpha(1f);
        AppCore.log("[盲区] 首帧上屏，窗口显形");
        resetBlindTimer(act);
    }

    /** v2.66：按预览流宽高比设置 TextureView 尺寸（zoom 倍 + 居中），
     *  鱼眼圆形直径≈流高度，放大后黑弧出框被窗口裁掉，只留中部有效横带 */
    static void applyBlindZoom(android.content.Context act) { // v3.14：Context 化
        if (blindTv == null || blindRoot == null || blindPrev == null) {
            return;
        }
        android.util.Size ps = blindPrev.getPreviewSize();
        int pw = ps != null ? ps.getWidth() : 4;
        int ph = ps != null ? ps.getHeight() : 3;
        float aspect = ph > 0 ? (float) pw / ph : 4f / 3f;
        AppCore.ui.post(() -> { // v3.14
            if (blindTv == null || blindRoot == null) {
                return;
            }
            int ww = blindRoot.getWidth(), wh = blindRoot.getHeight();
            if (ww <= 0 || wh <= 0) {
                return;
            }
            int vh = (int) (wh * blindZoom);
            int vw = (int) (vh * aspect);
            android.widget.FrameLayout.LayoutParams lp =
                    new android.widget.FrameLayout.LayoutParams(vw, vh,
                            android.view.Gravity.CENTER);
            blindTv.setLayoutParams(lp);
        });
    }

    static void resetBlindTimer(android.content.Context act) { // v3.14：Context 化
        blindHide.removeCallbacks(hideRun(act));
        if (blindTimeoutMs < Long.MAX_VALUE) {
            blindHide.postDelayed(hideRun(act), blindTimeoutMs);
        }
    }

    /** 收起悬浮窗 + 停相机（幂等）。v3.17：移除前先刷一帧全透明——
     *  HUD 屏会锁存最后一帧，直接 removeView 会让定格画面留在屏上；
     *  setAlpha(0) 强制重合成一帧透明覆盖锁存画面，150ms 后再移除 */
    static void hideBlindWindow(android.content.Context act) { // v3.13：Context 化
        blindHide.removeCallbacks(hideRun(act));
        blindSide = -1;
        if (blindBorrow) { // v3.27：借帧模式 → 注销记录仪侧输出
            QuadRecorder qr = AppCore.quadRec;
            if (qr != null) {
                qr.setAuxSurface(null, -1, 0, 0);
            }
            blindBorrow = false;
            blindBorrowLane = -1;
            blindCamOpened = false;
            blindFrameCount = 0;
        }
        if (blindPrev != null) {
            try {
                blindPrev.close();
            } catch (Throwable ignore) {
            }
            blindPrev = null;
            blindCamOpened = false; // v3.20：收起即复位，下轮重新等相机开路
            blindFrameCount = 0;    // v3.21
        }
        if (blindRoot != null && blindWm != null) {
            final android.view.View r = blindRoot;
            final android.view.WindowManager wm = blindWm;
            blindRoot = null; // v3.17：即时置空，快速换侧/改大小时新窗可立即创建，互不干扰
            blindTv = null;
            AppCore.ui.post(() -> { // setAlpha 需主线程
                r.setAlpha(0f); // 强制重合成一帧全透明，覆盖 HUD 锁存的定格画面
                blindHide.postDelayed(() -> {
                    try {
                        wm.removeView(r);
                    } catch (Throwable t) { // v3.17：不再静默吞掉，日志可区分"锁帧 vs 移除失败"
                        AppCore.log("[盲区] ✗ 移除悬浮窗失败: " + t.getMessage());
                    }
                }, 150);
            });
        }
    }

    /** 仲裁钩子：录制/预览/哨兵启动前调用，占用相机时自动收起（总开关保持） */
    static void blindReleaseFor(android.content.Context act, String why) { // v3.13：Context 化（球上起录可仲裁）
        if (blindSide >= 0) {
            hideBlindWindow(act);
            tvBlindStatus.setText(why + " → 相机让位，悬浮窗已收起（总开关仍在）");
            AppCore.log("[盲区] " + why + "，悬浮窗让位收起");
        }
    }

    /** blindHideRun 延迟初始化（原实例字段 this::hideBlindWindow） */
    /** 总开关状态（handleEvent 分发用） */
    static boolean isOn() {
        return blindOn;
    }

    /** v3.15：HUD 测试窗——目标屏弹居中测试块（屏 ID + 分辨率），不开相机即可验证副屏链路；
     *  v3.16：5 秒自动关闭；再点提前手动关（撤销定时器，不误关新窗） */
    static void toggleHudTest() {
        if (hudTestRoot != null) {
            closeHudTestView();
            AppCore.toast("HUD 测试窗已关闭");
            return;
        }
        try {
            android.content.Context dctx = AppCore.ctx().createDisplayContext(hudDisplay());
            android.view.WindowManager wm = (android.view.WindowManager)
                    dctx.getSystemService(Context.WINDOW_SERVICE);
            android.util.DisplayMetrics m = dctx.getResources().getDisplayMetrics();
            TextView tv = new TextView(AppCore.ctx());
            tv.setText("屏 " + hudDisplayId + " · " + m.widthPixels + "x" + m.heightPixels
                    + "\n5 秒后自动关闭");
            tv.setTextSize(16);
            tv.setTextColor(0xFFFFFFFF);
            tv.setBackgroundColor(0xE8015290);
            tv.setPadding(24, 16, 24, 16);
            tv.setGravity(android.view.Gravity.CENTER);
            android.widget.FrameLayout root = new android.widget.FrameLayout(AppCore.ctx());
            root.addView(tv, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER));
            android.view.WindowManager.LayoutParams lp =
                    new android.view.WindowManager.LayoutParams(
                            android.view.WindowManager.LayoutParams.MATCH_PARENT,
                            android.view.WindowManager.LayoutParams.MATCH_PARENT,
                            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                            android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.CENTER;
            wm.addView(root, lp);
            hudTestRoot = root;
            hudTestWm = wm;
            hudTestCloseRun = () -> {
                closeHudTestView();
                AppCore.toast("HUD 测试窗已自动关闭");
            };
            blindHide.postDelayed(hudTestCloseRun, 5000);
            AppCore.log("[盲区] HUD 测试窗已弹出（屏 " + hudDisplayId + "）");
        } catch (Throwable t) {
            AppCore.toast("HUD 测试窗失败: " + t.getMessage());
            AppCore.log("[盲区] ✗ HUD 测试窗失败: " + t.getMessage());
        }
    }

    /** v3.17：测试窗关闭同盲区窗——先刷透明帧再移除，防 HUD 锁存定格 */
    static void closeHudTestView() {
        if (hudTestCloseRun != null) {
            blindHide.removeCallbacks(hudTestCloseRun);
            hudTestCloseRun = null;
        }
        if (hudTestRoot != null && hudTestWm != null) {
            final android.view.View r = hudTestRoot;
            final android.view.WindowManager wm = hudTestWm;
            hudTestRoot = null;
            hudTestWm = null;
            AppCore.ui.post(() -> {
                r.setAlpha(0f);
                blindHide.postDelayed(() -> {
                    try {
                        wm.removeView(r);
                    } catch (Throwable t) { // v3.17：日志可定位"锁帧 vs 移除失败"
                        AppCore.log("[盲区] ✗ 移除 HUD 测试窗失败: " + t.getMessage());
                    }
                }, 150);
            });
        }
    }

    /** v3.15：位置按钮文案 */
    static void updatePosBtnText() {
        if (btnBlindPos == null) {
            return;
        }
        btnBlindPos.setText(hudMode
                ? "显示位置: HUD 屏 " + hudDisplayId + "（长按输入 ID）"
                : "显示位置: 主屏");
    }

    /** v3.42：借帧开关按钮文案 */
    static void updateBorrowBtnText() {
        if (btnBlindBorrow == null) {
            return;
        }
        btnBlindBorrow.setText(blindUseBorrow ? "借帧画面: 开" : "借帧画面: 关（自开相机）");
    }

    /** v3.16：长按位置按钮 → 直接键入 HUD 屏 displayId（非数字不存、负数归 0） */
    static void showHudIdDialog(MainActivity act) {
        try {
            final android.widget.EditText et = new android.widget.EditText(act);
            et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            et.setText(String.valueOf(hudDisplayId));
            et.setSelection(et.getText().length());
            new android.app.AlertDialog.Builder(act)
                    .setTitle("HUD 屏 ID")
                    .setMessage("输入副屏 displayId（车机上可先跑 dumpsys display 确认；\n"
                            + "模拟器: settings put global overlay_display_devices \"1280x720/160\"）")
                    .setView(et)
                    .setPositiveButton("保存", (d, w) -> {
                        int id;
                        try {
                            id = Integer.parseInt(et.getText().toString().trim());
                        } catch (Exception e) {
                            AppCore.toast("非数字，未保存");
                            return;
                        }
                        if (id < 0) {
                            id = 0;
                        }
                        hudDisplayId = id;
                        AppCore.ctx().getSharedPreferences("blind",
                                android.content.Context.MODE_PRIVATE).edit()
                                .putInt("hud_id", id).apply();
                        updatePosBtnText();
                        if (hudTestRoot != null) {
                            closeHudTestView(); // 换屏：旧测试窗关掉，下次开在新屏
                        }
                        if (hudMode && blindSide >= 0) { // HUD 窗显示中 → 按新 ID 重建
                            int side = blindSide;
                            hideBlindWindow(act);
                            showBlindWindow(act, side);
                        }
                        AppCore.toast("HUD 屏 ID 已保存: " + id);
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            AppCore.toast("弹窗失败: " + t.getMessage());
        }
    }

    static android.content.Context blindHideAct; // v3.12 P6：闭包所属代（换代重建）

    static Runnable hideRun(android.content.Context act) { // v3.13：Context 化
        if (blindHideRun == null || blindHideAct != act) {
            blindHideAct = act;
            blindHideRun = () -> hideBlindWindow(act);
        }
        return blindHideRun;
    }
}
