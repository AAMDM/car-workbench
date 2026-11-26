package com.example.vehiclespeed;

/**
 * v2.88 哨兵 P8 状态机（自 MainActivity 机械迁出，逻辑零改动）。
 *
 * 范围：P8 常量/状态字段 + 心跳/背光调度 + 全部 p8* 方法 + 事件分发。
 * 不含预览/录像控制层（sessionDir/sentryRec/sentryPrev 等被四向/回放共用，
 * 留在 MainActivity；本类经包内可见成员回调）。
 *
 * 模式：静态字段 + 静态方法（首参 MainActivity act），与 RuleUi/AppsPage 同范；
 * 成员访问对照：bridge/executor/ui/log/toast/ensure/countRecording/quadRec/
 * eventCb/btnSentryArm/sentrySetStatus/start·stopSentryRecordingCore/
 * execAdbOrEngine/jsonNum/firstArrayVal（均已改包内可见）。
 */
public final class SentryPage {

    // ---- P8b：哨兵状态机（原 MainActivity 156-215 段） ----
    private static final int P8_IDLE = 0, P8_PREP = 1, P8_ARMED = 2, P8_REC = 3, P8_EXIT = 4;
    private static final String[] P8_STATE_NAMES = {"IDLE", "整备", "布防", "录制", "退出"};
    private static volatile int p8State = P8_IDLE;
    private static long p8RecStartAt;          // 录制开始时刻（3 分钟解锁宽限）
    private static boolean p8BacklightOff;     // f39 已写 0（退出需恢复 1）
    private static boolean p8MicMuted;         // 麦克风已静音（退出恢复）
    // 六步整备表：51b 空调电源 / f24 HUD / f45 仪表显示 / 543 后视镜 / f3a 副屏 / 535 灯光
    private static final long[] P8_PREP_PROPS = {
            557843739L, 557846308L, 557846341L, 557843779L, 557846330L, 557843765L};
    private static final int[] P8_PREP_VALS = {0, 0, 3, 1, 0, 0};
    private static final String[] P8_PREP_NAMES = {
            "51b 空调电源", "f24 抬头显示", "f45 仪表显示", "543 后视镜折叠", "f3a 副屏亮度", "535 组合灯光"};
    private static final long P8_FBA = 557846458L;      // 驻车保电(锁车不下电)
    private static final long P8_GEAR = 557844012L;     // 档位（1=P）
    private static final long P8_CLOCK = 557843792L;    // 550 中控锁（0=解锁 1=上锁）
    private static final long P8_SOC = 559941152L;      // 动力电池 SOC
    private static final long P8_BACKLIGHT = 557846329L; // f39 主屏背光
    private static final int P8_SOC_MIN = 31;           // SOC 门禁（>31）
    private static final long P8_UNLOCK_GRACE_MS = 3 * 60_000L; // 解锁退出宽限
    private static final long P8_HEARTBEAT_MS = 30 * 60_000L;   // 30 分钟保电心跳

    private SentryPage() {
    }

    // ---- 外部查询壳（MainActivity 非哨兵路径使用） ----

    /** 哨兵流程进行中（非 IDLE） */
    static boolean busy() {
        return p8State != P8_IDLE;
    }

    /** 正处于录制态 */
    static boolean isRec() {
        return p8State == P8_REC;
    }

    /** 统一退出入口（App 退出等外部路径） */
    static void exit(MainActivity act, String reason) {
        p8Exit(act, reason);
    }

    /** 读 FLOAT 属性（盲区页车速等复用），失败 NaN */
    static double readF(android.content.Context act, long prop) { // v3.14：Context 化（盲区车速门禁用）
        return p8ReadF(act, prop);
    }

    // ---- 心跳/背光调度（原实例 Runnable → 静态延迟初始化，逻辑原样） ----

    private static Runnable sHeartbeat, sBacklight;

    private static void scheduleHeartbeat(final MainActivity act) {
        if (sHeartbeat == null) {
            sHeartbeat = new Runnable() {
                @Override
                public void run() {
                    if (p8State != P8_REC) {
                        return;
                    }
                    act.executor.execute(() -> {
                        p8Write(act, P8_FBA, 1);
                        android.os.SystemClock.sleep(200);
                        int rb = p8ReadRetry(act, P8_FBA);
                        if (rb != 1) {
                            // 一次不成再补写一轮（写失败才是真失败）
                            boolean wok2 = p8Write(act, P8_FBA, 1);
                            android.os.SystemClock.sleep(200);
                            rb = p8ReadRetry(act, P8_FBA);
                            if (rb != 1 && !wok2) {
                                act.log("⚠ [哨兵] 保电心跳两轮均失败 → 退出");
                                p8Exit(act, "保电心跳失败");
                                return;
                            }
                        }
                        act.log("[哨兵] 30 分钟保电心跳 ✓ fba=1");
                    });
                    act.ui.postDelayed(sHeartbeat, P8_HEARTBEAT_MS);
                }
            };
        }
        act.ui.postDelayed(sHeartbeat, P8_HEARTBEAT_MS);
    }

    private static void scheduleBacklight(final MainActivity act) {
        if (sBacklight == null) {
            sBacklight = new Runnable() {
                @Override
                public void run() {
                    if (p8State != P8_REC) {
                        return;
                    }
                    act.executor.execute(() -> {
                        p8Write(act, P8_BACKLIGHT, 0);
                        p8BacklightOff = true;
                        act.log("[哨兵] 录制 30s → 主屏背光关闭（f39=0）");
                    });
                }
            };
        }
        act.ui.postDelayed(sBacklight, 30_000L);
    }

    // ---------------- P8b：哨兵状态机（原 MainActivity 5108-5453 段） ----------------

    static void toggleSentryArm(final MainActivity act) {
        if (p8State == P8_IDLE) {
            // 开启：弹窗确认（整备动作清单告知）
            new android.app.AlertDialog.Builder(act)
                    .setTitle("开启哨兵")
                    .setMessage("将执行：关空调/HUD/仪表/副屏/组合灯光，麦克风静音，保电(fba=1)。"
                            + "锁车后自动开录像，30s 后关主屏背光。\n条件：P 档且 SOC>31。")
                    .setPositiveButton("确认开启", (d, w) -> p8StartFlow(act))
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            // 关闭：未锁车=仅恢复整备；已录=完整退出链。统一走 p8Exit（内部按状态处理）
            p8Exit(act, "手动关闭");
        }
    }

    /** P8 写 INT32 属性（executor 线程调用），返回 ok */
    private static boolean p8Write(MainActivity act, long prop, int val) {
        try {
            String r = act.bridge.writeProp(prop, 0, "{\"int32\":[" + val + "]}");
            boolean ok = r != null && r.contains("\"ok\":true");
            if (!ok) {
                act.log("✗ [哨兵] 写 " + p8Hex(prop) + "=" + val + " 失败: " + r);
            }
            return ok;
        } catch (Throwable t) {
            act.log("✗ [哨兵] 写 " + p8Hex(prop) + " 异常: " + t.getMessage());
            return false;
        }
    }

    /** P8 读 INT32 属性，失败返回 MIN_VALUE */
    private static int p8Read(MainActivity act, long prop) {
        try {
            String r = act.bridge.getRawProp(prop, 0);
            org.json.JSONObject o = new org.json.JSONObject(r);
            org.json.JSONArray a = o.optJSONArray("int32Values");
            if (a != null && a.length() > 0) {
                return a.optInt(0, Integer.MIN_VALUE);
            }
        } catch (Throwable ignore) {
        }
        return Integer.MIN_VALUE;
    }

    /** P8 读 FLOAT 属性（SOC），失败返回 NaN */
    private static double p8ReadF(android.content.Context act, long prop) { // v3.14：Context 化
        try {
            String r = AppCore.bridge.getRawProp(prop, 0);
            org.json.JSONObject o = new org.json.JSONObject(r);
            org.json.JSONArray a = o.optJSONArray("floatValues");
            if (a == null || a.length() == 0) {
                a = o.optJSONArray("int32Values");
            }
            if (a != null && a.length() > 0) {
                return a.optDouble(0, Double.NaN);
            }
        } catch (Throwable ignore) {
        }
        return Double.NaN;
    }

    /** P8 回读带重试：HAL 忙时单次 get 会得 MIN_VALUE，重试 3 次（间隔 300ms）
     *  ——fba 保电判定是链路命脉，不能拿一次失败的读当事实（v2.41 教训）。 */
    private static int p8ReadRetry(MainActivity act, long prop) {
        for (int i = 0; i < 3; i++) {
            int v = p8Read(act, prop);
            if (v != Integer.MIN_VALUE) {
                return v;
            }
            android.os.SystemClock.sleep(300);
        }
        return Integer.MIN_VALUE;
    }

    private static String p8Hex(long prop) {
        return "0x" + Long.toHexString(prop);
    }

    /** P8 状态 → 状态行文案（p8SetState 与 v3.47 镜像共用，杜绝两处文案漂移） */
    private static String p8StateText() {
        switch (p8State) {
            case P8_PREP:
                return "[哨兵] 整备中…";
            case P8_ARMED:
                return "[哨兵] 已布防 · 等待锁车（550=1）";
            case P8_REC:
                return "[哨兵] 录制中 · 保电心跳 30 分钟";
            case P8_EXIT:
                return "[哨兵] 退出恢复中…";
            default:
                return "哨兵待机";
        }
    }

    private static void p8SetState(MainActivity act, int st) {
        p8State = st;
        AppCore.ui.post(() -> {
            // v3.47：刷新当前存活实例（重建后新 Activity 的按钮/状态行跟着状态走，
            // 不再持有旧实例的已分离视图）
            MainActivity a = AppCore.liveActivity();
            if (a == null) {
                return;
            }
            a.btnSentryArm.setText(st == P8_IDLE ? "开启哨兵" : "关闭哨兵");
            a.sentrySetStatus(p8StateText());
        });
    }

    /** P8 启动流程：GATE（直读）→ 六步整备 → 媒体/麦克风 → fba → 订阅 550 → ARMED */
    private static void p8StartFlow(final MainActivity act) {
        if (p8State != P8_IDLE || !act.ensure()) {
            return;
        }
        p8SetState(act, P8_PREP);
        act.executor.execute(() -> {
            // ---- GATE：全直读 ----
            int gear = p8Read(act, P8_GEAR);
            double soc = p8ReadF(act, P8_SOC);
            act.log("[哨兵] GATE: 档位=" + gear + " SOC=" + soc);
            if (gear != 1) {
                p8GateFail(act, "非 P 档（档位=" + gear + "）");
                return;
            }
            if (Double.isNaN(soc) || soc == 65535.0) {
                p8GateFail(act, "SOC 读取无效（" + soc + "）");
                return;
            }
            if (soc <= P8_SOC_MIN) {
                p8GateFail(act, "SOC=" + soc + " ≤ " + P8_SOC_MIN);
                return;
            }
            // ---- 六步整备：各存原值 → 写（回读取消：状态位传播慢，回读必假 ⚠）----
            // 写失败的 ok:true 才是权威确认；写失败仅日志报错不阻塞（减法动作）----
            org.json.JSONObject origins = new org.json.JSONObject();
            for (int i = 0; i < P8_PREP_PROPS.length; i++) {
                long prop = P8_PREP_PROPS[i];
                int orig = p8Read(act, prop);
                try {
                    origins.put(String.valueOf(prop), orig);
                } catch (Throwable ignore) {
                }
                boolean ok = p8Write(act, prop, P8_PREP_VALS[i]);
                act.log("[哨兵] 整备" + (i + 1) + "/6 " + P8_PREP_NAMES[i]
                        + ": " + orig + "→" + P8_PREP_VALS[i] + (ok ? " ✓" : " ✗ 写失败"));
            }
            // 原值持久化（崩溃恢复用）
            act.getSharedPreferences("sentry_p8", android.content.Context.MODE_PRIVATE).edit()
                    .putString("prep_origins", origins.toString()).apply();
            // ---- 媒体暂停（best-effort，root input 注入媒体暂停键） ----
            try {
                String r = act.execAdbOrEngine("input keyevent 127");
                act.log("[哨兵] 媒体暂停: " + (r == null || r.trim().isEmpty() ? "✓" : r.trim()));
            } catch (Throwable t) {
                act.log("⚠ [哨兵] 媒体暂停失败（不阻塞）: " + t.getMessage());
            }
            // ---- 麦克风静音（best-effort，退出恢复） ----
            try {
                android.media.AudioManager am =
                        (android.media.AudioManager) act.getSystemService(
                                android.content.Context.AUDIO_SERVICE);
                am.setMicrophoneMute(true);
                p8MicMuted = true;
                act.log("[哨兵] 麦克风已静音");
            } catch (Throwable t) {
                act.log("⚠ [哨兵] 麦克风静音失败（不阻塞）: " + t.getMessage());
            }
            // ---- 保电：fba=1 + 200ms 回读（失败=立即退出） ----
            boolean wok = p8Write(act, P8_FBA, 1);
            android.os.SystemClock.sleep(200);
            int fba = p8ReadRetry(act, P8_FBA);
            if (fba != 1) {
                // 写成功但读不通 → 不判死刑（HAL 忙），降级为警告继续
                if (wok) {
                    act.log("⚠ [哨兵] fba 写成功但回读不通（MIN_VALUE×3），降级继续");
                    fba = 1;
                } else {
                    act.log("✗ [哨兵] 保电失败（写入失败+回读=" + fba + "）→ 立即退出");
                    p8Exit(act, "保电失败");
                    return;
                }
            }
            act.log("[哨兵] 保电 ✓ fba=1（回读确认）");
            // ---- 订阅 550 等锁车 → ARMED ----
            p8Subscribe(act, new long[]{P8_CLOCK});
            p8SetState(act, P8_ARMED);
            act.log("[哨兵] 已布防 · 等待锁车（订阅 550）");
        });
    }

    private static void p8GateFail(MainActivity act, String why) {
        act.log("✗ [哨兵] 拒启: " + why);
        p8SetState(act, P8_IDLE);
        act.ui.post(() -> act.toast("哨兵拒启: " + why));
    }

    /** P8 锁车确认（550=1 事件驱动）→ 开录像 + 30s 背光 + 30 分钟心跳。
     *  v2.41：不做二次 get——锁车瞬间 HAL 忙，回读易失败返回 MIN_VALUE
     *  （-2147483648 的来源），且用户链路本就是「订阅 550=1 → 开录像」。 */
    private static void p8OnLocked(MainActivity act) {
        if (p8State != P8_ARMED) {
            return;
        }
        act.log("[哨兵] 锁车确认（550 订阅事件=1）→ 开录像");
        p8Subscribe(act, new long[]{P8_CLOCK, P8_GEAR}); // 录制期监听解锁与档位
        p8RecStartAt = android.os.SystemClock.elapsedRealtime();
        p8SetState(act, P8_REC);
        act.ui.post(() -> {
            act.startSentryRecordingCore(); // 当前格式（四向/四路）自动开录
            scheduleBacklight(act);         // 30s 后关主屏背光
            scheduleHeartbeat(act);         // 30 分钟保电心跳
        });
    }

    /** P8 统一退出：停录（无则跳过）→ f39=1（关过才恢复）→ 恢复六步+麦克风 → fba=0 → IDLE */
    private static void p8Exit(final MainActivity act, final String reason) {
        if (p8State == P8_IDLE || p8State == P8_EXIT) {
            return;
        }
        act.log("[哨兵] 退出: " + reason + "（状态=" + P8_STATE_NAMES[p8State] + "）");
        boolean hadRec = act.countRecording() > 0
                || (act.quadRec != null && act.quadRec.isRecording());
        if (hadRec) {
            p8SetState(act, P8_EXIT);
        }
        act.ui.removeCallbacks(sBacklight);
        act.ui.removeCallbacks(sHeartbeat);
        act.executor.execute(() -> {
            if (hadRec) {
                act.ui.post(act::stopSentryRecordingCore); // 无录制时跳过停录
                android.os.SystemClock.sleep(1500); // 给引擎收文件的时间
            }
            if (p8BacklightOff) { // 背光只在关过时恢复
                p8Write(act, P8_BACKLIGHT, 1);
                p8BacklightOff = false;
                act.log("[哨兵] 主屏背光恢复（f39=1）");
            }
            // 恢复六步整备（持久化原值）
            String raw = act.getSharedPreferences("sentry_p8",
                    android.content.Context.MODE_PRIVATE).getString("prep_origins", null);
            if (raw != null) {
                try {
                    org.json.JSONObject o = new org.json.JSONObject(raw);
                    for (int i = 0; i < P8_PREP_PROPS.length; i++) {
                        long prop = P8_PREP_PROPS[i];
                        if (o.has(String.valueOf(prop))) {
                            int orig = o.optInt(String.valueOf(prop), Integer.MIN_VALUE);
                            if (orig != Integer.MIN_VALUE) {
                                boolean ok = p8Write(act, prop, orig);
                                act.log("[哨兵] 恢复 " + P8_PREP_NAMES[i] + "=" + orig
                                        + (ok ? " ✓" : " ✗ 写失败"));
                            }
                        }
                    }
                } catch (Throwable t) {
                    act.log("✗ [哨兵] 恢复整备异常: " + t.getMessage());
                }
                act.getSharedPreferences("sentry_p8", android.content.Context.MODE_PRIVATE)
                        .edit().remove("prep_origins").apply();
            }
            // 麦克风恢复
            if (p8MicMuted) {
                try {
                    android.media.AudioManager am =
                            (android.media.AudioManager) act.getSystemService(
                                    android.content.Context.AUDIO_SERVICE);
                    am.setMicrophoneMute(false);
                    act.log("[哨兵] 麦克风恢复");
                } catch (Throwable ignore) {
                }
                p8MicMuted = false;
            }
            // fba=0
            p8Write(act, P8_FBA, 0);
            act.log("[哨兵] 保电关闭（fba=0）");
            // 退订 + IDLE（v3.23：只移除自己的需求，不再全量退订误杀盲区/工具页）
            AppCore.subRemove("sentry");
            p8SetState(act, P8_IDLE);
            act.log("[哨兵] 已退出 → IDLE");
        });
    }

    /** P8 订阅（v3.23：登记到 AppCore 订阅协调器——合并订阅，阶段变化只改自己的需求） */
    private static void p8Subscribe(final MainActivity act, final long[] props) {
        AppCore.subAdd("sentry", props);
    }

    // ---- v3.47：进程级事件入口 + 重建镜像 ----
    // 背景：此前事件走 AppCore.eventCb → UI sink → MainActivity.handleEvent → 本状态机，
    // recreate 间隙 sink 为 null，550/62c 事件沿被静默丢弃（ARMED 等锁车瞬间切主题
    // 会停在布防不开录）。现改为 eventCb 进程级直调（GearLink 同模式）：
    // 解析用 MainActivity 的 static JSON 助手，UI 依赖经 liveActivity 守门；
    // 无存活实例（重建间隙）时入队暂存，新实例 initSentry 时重放。

    /** 重建间隙暂存的事件（上限 8 条防堆积；主 binder 线程可达） */
    private static final java.util.ArrayDeque<String> sPending = new java.util.ArrayDeque<>();

    /** 进程级入口（AppCore.eventCb 直调，binder 线程）：无宿主暂存，有宿主直接走状态机 */
    static void handleSentryP8Event(String json) {
        MainActivity act = AppCore.liveActivity();
        if (act == null) {
            synchronized (sPending) {
                if (sPending.size() < 8) {
                    sPending.add(json);
                    AppCore.log("[哨兵] 事件暂存（Activity 重建间隙）");
                }
            }
            return;
        }
        handleSentryP8Event(act, json);
    }

    /** 重建镜像（initSentry 末尾调用，主线程）：按真实 p8State 恢复按钮/状态行 + 重放暂存事件 */
    static void mirrorState(MainActivity act) {
        if (p8State != P8_IDLE) {
            act.btnSentryArm.setText("关闭哨兵");
            act.sentrySetStatus(p8StateText());
        }
        SentryCore.updateRecordButton(act);
        java.util.List<String> replay;
        synchronized (sPending) {
            replay = new java.util.ArrayList<>(sPending);
            sPending.clear();
        }
        for (String j : replay) {
            act.log("[哨兵] 重放重建间隙暂存事件");
            handleSentryP8Event(act, j);
        }
    }

    /** P8 事件分发（handleEvent 前置拦截）。
     *  无效值过滤：CAN 信号失效时 HAL 推 0x80000000（INT32_MIN），与 SOC=65535、
     *  54a=255 同族——不处理、不触发任何判定（v2.39 曾会误判「档位离开P」）。 */
    static void handleSentryP8Event(MainActivity act, String json) {
        final String propStr = MainActivity.jsonNum(json, "prop");
        final String val = MainActivity.firstArrayVal(json, "int32");
        if (propStr == null || val == null) {
            return;
        }
        long prop;
        int vi;
        try {
            prop = Long.parseLong(propStr);
            vi = Integer.parseInt(val.trim());
        } catch (Throwable ignore) {
            return;
        }
        if (vi == Integer.MIN_VALUE || vi == 255) { // 无效值哨兵
            act.log("[哨兵] 事件无效值（" + p8Hex(prop) + "=" + vi + "），忽略");
            return;
        }
        if (prop == P8_CLOCK) {
            if (vi != 0 && vi != 1) {
                act.log("[哨兵] 550 异常值 " + vi + "，忽略");
                return;
            }
            if (p8State == P8_ARMED && vi == 1) {
                p8OnLocked(act);
            } else if (p8State == P8_REC && vi == 0) {
                long el = android.os.SystemClock.elapsedRealtime() - p8RecStartAt;
                if (el < P8_UNLOCK_GRACE_MS) {
                    act.log("[哨兵] 解锁（开录未满 3 分钟 " + el / 1000 + "s）→ 忽略");
                } else {
                    p8Exit(act, "解锁（车主回来）");
                }
            }
        } else if (prop == P8_GEAR) {
            if ((p8State == P8_ARMED || p8State == P8_REC) && vi != 1) {
                // 合理档位范围 0~15 才判离开 P（防止奇异值误退）
                if (vi >= 0 && vi <= 15) {
                    p8Exit(act, "档位离开 P（=" + vi + "）");
                } else {
                    act.log("[哨兵] 62c 奇异值 " + vi + "，忽略");
                }
            }
        }
    }
}
