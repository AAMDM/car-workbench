package com.example.vehiclespeed;

/**
 * v3.10 P1+P2：App 级常驻内核（application 级单例，进程活则我活）。
 *
 * 动机：此前线程池/主线程 Handler/引擎连接/日志出口全挂在 MainActivity 上，
 * Activity 一被系统销毁（半死状态），进程虽在（FGS 撑着）但业务全瘫。
 * 本类把这些资源上收到 App 级，Activity 降级为「订阅者」：
 *   - exe / ui       ：线程池与主线程 Handler，进程级常驻
 *   - log / toast    ：门面，UI 出口由 MainActivity 动态注册（sink 模式）
 *   - bridge / bound ：引擎连接所有权（P2），Activity 死连接不死
 *   - eventCb        ：引擎事件回调 binder（P2），AppCore 持有并分发
 *
 * 页面代码继续用 act.xxx（MainActivity 镜像委托），后续 P3+ 逐块下沉。
 */
public final class AppCore {

    private static volatile android.content.Context sCtx;

    /** v3.10 P1：进程级单线程池（原 MainActivity.executor 迁入，Activity 死不 shutdown） */
    public static final java.util.concurrent.ExecutorService exe =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** v3.10 P1：主线程 Handler（原 MainActivity.ui 迁入） */
    public static final android.os.Handler ui =
            new android.os.Handler(android.os.Looper.getMainLooper());

    // ---------------- sink 注册（UI 存在时才有出口，Activity 死则静默） ----------------

    /** 日志出口：MainActivity onCreate 注册（写 tvLog），销毁注销 */
    public interface LogSink {
        void accept(String msg);
    }

    private static volatile LogSink sLogSink;
    /** 引擎事件 UI 出口：handleEvent（Activity 活着才注册） */
    private static volatile java.util.function.Consumer<String> sEventSink;
    /** 引擎断开等连接态变化的 UI 刷新（Activity 活着才注册） */
    private static volatile Runnable sUiStateSink;

    public static void init(android.content.Context ctx) {
        sCtx = ctx.getApplicationContext();
        startWatchdog(); // v3.43：引擎看门狗（进程级，init 幂等调用一次）
        GearLink.init(sCtx); // v3.46：记录仪档位联动恢复（prefs 开 → 常驻登记订阅）
        DcPStop.init(sCtx); // v3.56：P档自动停录恢复（手动录制防忘关，与联动互斥）
        TripRecorder.init(sCtx); // v3.134：行车行程记录采样（进程级，幂等）
        EnergyMonitor.init(sCtx); // v3.135：能量流 SOC 跳电监测（进程级，幂等）
        PropCapture.init(sCtx); // C6：属性标定录制（默认关闭，开启才订阅）
    }

    public static android.content.Context ctx() {
        return sCtx;
    }

    public static void setLogSink(LogSink s) {
        sLogSink = s;
    }

    public static void setEventSink(java.util.function.Consumer<String> s) {
        sEventSink = s;
    }

    public static void setUiStateSink(Runnable r) {
        sUiStateSink = r;
    }

    /** 日志门面：有 UI 出口写 UI，没有则丢弃（进程级安全，任何线程可调） */
    public static void log(String msg) {
        ui.post(() -> {
            LogSink s = sLogSink;
            if (s != null) {
                s.accept(msg);
            }
        });
    }

    /** toast 门面：applicationContext + 主线程（Activity 死了也能弹） */
    public static void toast(String msg) {
        ui.post(() -> {
            try {
                android.widget.Toast.makeText(sCtx, msg,
                        android.widget.Toast.LENGTH_SHORT).show();
            } catch (Throwable ignore) {
            }
        });
    }

    // ---------------- P2：引擎连接所有权 ----------------

    /** 引擎通道（SocketBridge 或 Shizuku binder 代理，同接口）。进程级持有。 */
    public static volatile IVehicleBridge bridge;
    /** 引擎通道就绪标记 */
    public static volatile boolean bound = false;
    /** 属性订阅状态（进程级：Activity 重建不重复订阅） */
    public static volatile boolean subscribed = false;

    /**
     * App 端回调 binder（原 MainActivity.eventCb 迁入）：
     * 事件分发到注册中的 UI sink；播放/TTS 用 applicationContext 执行。
     */
    public static final IVehicleEventCallback eventCb = new IVehicleEventCallback.Stub() {
        @Override
        public void onEvent(String json) {
            // v3.141：引擎取反/外放同步消息（{"t":"qk",...}）不走 HAL 属性事件链，
            // 直接同步 App 快捷卡状态与播放器，避免订阅计数被污染或状态取反漂移
            if (json != null && json.contains("\"t\":\"qk\"")) {
                try {
                    QuickOps.onEngineSync(sCtx, json);
                } catch (Throwable ignore) {
                }
                return;
            }
            // C6：属性标定录制（默认关闭，开启时仅白名单属性落盘；不影响其他事件消费）
            try {
                PropCapture.onEvent(sCtx, json);
            } catch (Throwable ignore) {
            }
            // v3.46：档位联动（进程级直调，不经 UI sink）——
            // 订阅合并里含 gearlink 的 557844012 时才解析到值，盲区拦截/Activity 生死不影响
            try {
                GearLink.onGearEvent(json);
            } catch (Throwable ignore) {
            }
            // v3.56：P档自动停录进程级直调（GearLink 同模式）
            try {
                DcPStop.onGearEvent(json);
            } catch (Throwable ignore) {
            }
            // v3.47：哨兵 P8 状态机进程级直调（GearLink 同模式）——
            // 不经 UI sink，recreate 间隙 550/62c 事件沿不丢（无宿主时 SentryPage 内部暂存）
            try {
                if (SentryPage.busy()) {
                    SentryPage.handleSentryP8Event(json);
                }
            } catch (Throwable ignore) {
            }
            // v3.23：盲区只截流转向灯事件；合并订阅后哨兵等事件并存，
            // 不能再整体 return（否则哨兵在盲区开启期间收不到事件）
            boolean blindTook = false;
            try {
                if (BlindPage.isOn()) {
                    blindTook = BlindPage.handleBlindEvent(sCtx, json);
                }
            } catch (Throwable ignore) {
            }
            if (!blindTook) {
                ui.post(() -> {
                    java.util.function.Consumer<String> s = sEventSink;
                    if (s != null) {
                        s.accept(json);
                    }
                });
            }
        }

        // v1.40：引擎播放动作回调到 App 进程执行（root 进程无 /sdcard 权限）。
        @Override
        public boolean onPlay(String path, int usage) {
            return AppMedia.play(sCtx, path, usage);
        }

        // v1.47：引擎 TTS 播报动作回调到 App 进程执行。
        @Override
        public boolean onTts(String text, int priority) {
            return AppMedia.tts(sCtx, text, priority);
        }
    };

    // ---------------- v3.23：订阅协调器（需求合并，杜绝互杀/泄漏/状态失真） ----------------
    // 背景：引擎桥是单订阅槽（新 subscribe 覆盖旧），此前盲区/哨兵/工具页各自
    // subscribe/unsubscribe，会互相覆盖、退订误杀、hal 侧泄漏累积。
    // 各功能只在这里登记需求（owner -> props），合并为一次订阅挂引擎槽，
    // 事件统一走 eventCb 分发（按 prop 各取所需）；合并集为空才真正退订。

    /** 各功能订阅需求表（owner: blind / sentry / tool） */
    public static final java.util.Map<String, long[]> subNeeds =
            new java.util.LinkedHashMap<>();
    /** 当前引擎槽上生效的属性合并集（null=未订阅） */
    public static volatile long[] activeSubProps;

    /** 登记订阅需求并应用（任意线程可调，内部切后台线程订阅） */
    public static void subAdd(String owner, long[] props) {
        synchronized (subNeeds) {
            long[] old = subNeeds.get(owner);
            if (old != null && java.util.Arrays.equals(old, props)) {
                return; // 需求未变化，跳过
            }
            subNeeds.put(owner, props.clone());
        }
        applySubs();
    }

    /** 移除订阅需求并应用（只移除自己的——不误杀其他功能的订阅） */
    public static void subRemove(String owner) {
        synchronized (subNeeds) {
            if (subNeeds.remove(owner) == null) {
                return;
            }
        }
        applySubs();
    }

    /** 合并所有需求 → 引擎槽（单 appListener，事件统一走 eventCb） */
    private static void applySubs() {
        exe.execute(() -> {
            long[] merged;
            synchronized (subNeeds) {
                java.util.Set<Long> set = new java.util.LinkedHashSet<>();
                for (long[] ps : subNeeds.values()) {
                    for (long p : ps) {
                        set.add(p);
                    }
                }
                merged = new long[set.size()];
                int i = 0;
                for (Long p : set) {
                    merged[i++] = p;
                }
            }
            final IVehicleBridge b = bridge;
            if (b == null) {
                log("⚠ [订阅] 引擎未连接，合并订阅暂缓（连接就绪后自动重放）");
                return;
            }
            try {
                if (merged.length == 0) {
                    if (activeSubProps == null) {
                        return; // 引擎槽本来就没订阅
                    }
                    String r = b.unsubscribe();
                    activeSubProps = null;
                    log("[订阅] 需求清空 → 已退订 " + r);
                } else {
                    if (activeSubProps != null
                            && java.util.Arrays.equals(activeSubProps, merged)) {
                        return; // 合并集没变化
                    }
                    StringBuilder pj = new StringBuilder("[");
                    for (int i = 0; i < merged.length; i++) {
                        pj.append("{\"prop\":").append(merged[i])
                                .append(",\"areaId\":0,\"sampleRate\":0}")
                                .append(i < merged.length - 1 ? "," : "");
                    }
                    pj.append("]");
                    String r = b.subscribe(pj.toString(), eventCb);
                    boolean ok = r != null && r.contains("\"ok\":true");
                    if (ok) {
                        activeSubProps = merged;
                        if (subNeeds.containsKey("gearlink")) {
                            GearLink.syncOnce(); // v3.46：订阅就绪补读档位初值（订阅只有变化沿）
                        }
                    }
                    log("[订阅] 合并订阅 " + merged.length + " 信号 " + subNeeds.keySet()
                            + ": " + (ok ? "✓" : "✗ " + r));
                }
            } catch (Throwable t) {
                log("✗ [订阅] 合并订阅异常: " + t.getMessage());
            }
        });
    }

    /** 引擎（重）连接后重放合并订阅（daemon 重启会清空引擎侧订阅状态） */
    public static void reapplySubs() {
        if (subNeeds.isEmpty()) {
            return;
        }
        activeSubProps = null; // 引擎侧状态未知，强制重新订阅
        log("[订阅] 引擎连接就绪 → 重放合并订阅");
        applySubs();
    }

    /** root 命令双通道（原 MainActivity.execAdbOrEngine 迁入）。仅后台线程调用。 */
    public static String execAdbOrEngine(String cmd) {
        final IVehicleBridge vb = bridge;
        if (vb != null) {
            try {
                String r = vb.shell(cmd);
                org.json.JSONObject o = new org.json.JSONObject(r);
                if (o.optBoolean("ok")) {
                    return o.optString("out", "");
                }
                log("引擎 shell 失败: " + o.optString("error") + "，回退 adb");
            } catch (Throwable t) {
                log("引擎 shell 不可用（" + t.getMessage() + "），回退 adb");
            }
        }
        try {
            return com.example.vehiclespeed.adb.LocalAdbManager.runShellOnce(cmd, AppCore::log);
        } catch (Exception e) {
            log("✗ adb 通道也失败: " + e.getMessage());
            return null;
        }
    }

    /** socket 意外断开（原 MainActivity.onLocalEngineDead 的状态部分迁入）：
     *  置回未连接态 + 记日志 + 通知 UI 刷新。进程级：Activity 死也正确清状态。 */
    public static void onEngineDead(String why, SocketBridge b) {
        if (bridge != b) {
            return; // 旧通道迟到的死亡通知（已被新连接顶掉），忽略
        }
        bound = false;
        bridge = null;
        log("✗ 引擎连接断开: " + why + "（看门狗将自动重连）");
        wdDelay = 5_000L; // v3.43：刚断连 → 下个看门狗节拍加快到 5s
        ui.post(() -> {
            Runnable r = sUiStateSink;
            if (r != null) {
                r.run();
            }
        });
    }

    // ---------------- v3.43 引擎看门狗（进程级，与 Activity 生死解耦） ----------------

    /** 单飞互斥：看门狗重连进行中（MainActivity 全新连接路径也要避让） */
    public static volatile boolean wdBusy;
    /** 当前重试节拍（ms）：健康 30s；失败指数退避至 5min；刚断连 5s */
    private static volatile long wdDelay = 30_000L;

    /** init 时启动看门狗心跳：每节拍检查连接态，断开即自动重连。
     *  背景：盲区/订阅是纯被动事件链路，socket 死后没有任何"下一次操作"
     *  能触发重连——长时间停放/休眠唤醒后表现为"保活通知还在但盲区无画面"。 */
    private static void startWatchdog() {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    wdTick();
                } catch (Throwable t) {
                    log("看门狗异常: " + t.getMessage());
                }
                ui.postDelayed(this, wdDelay);
            }
        }, wdDelay);
    }

    private static void wdTick() {
        if (bound && bridge != null) {
            wdDelay = 30_000L; // 连接健康 → 回归常规节拍
            // v3.54：僵尸连接探活——长时间停放/冻结后半开 socket 的读线程永久阻塞，
            // onEngineDead 永不触发，本看门狗的标志位判定会永远误判「健康」。
            // 每个健康节拍做一次短超时探活，失败强杀 socket 走正常断开链。
            if (bridge instanceof SocketBridge) {
                final SocketBridge sb = (SocketBridge) bridge;
                exe.execute(() -> {
                    if (!sb.ping(4000)) {
                        log("看门狗：探活超时，判定僵尸连接，强制断开重连");
                        sb.forceKill(); // 读线程立刻解除阻塞 → onEngineDead → 下节拍重连
                    }
                });
            }
            return;
        }
        if (wdBusy || MainActivity.adbConnecting()) {
            return; // 重连已在进行（看门狗自己或 Activity 全新连接路径）
        }
        wdBusy = true;
        exe.execute(() -> {
            try {
                log("看门狗：引擎断连，自动重连…");
                com.example.vehiclespeed.LineSocket ls =
                        com.example.vehiclespeed.adb.LocalAdbManager
                                .ensureEngineRunning(sCtx, AppCore::log);
                SocketBridge nb = new SocketBridge(ls, eventCb, AppCore::onEngineDead);
                bridge = nb;
                bound = true;
                wdDelay = 30_000L;
                log("✓ 看门狗：引擎已重连");
                try { // 重放回调通道注册（等同 ensureAppCallback 的通道部分）
                    nb.subscribe("[]", eventCb);
                } catch (Throwable ignore) {
                }
                reapplySubs(); // 重放合并订阅（盲区转向灯等被动功能复活）
                ui.post(() -> BlindPage.autoResume(sCtx)); // 盲区开关状态恢复
                MainActivity a = liveActivity();
                if (a != null) {
                    ui.post(a::syncBridgeFromAppCore); // 同步页面镜像
                }
            } catch (Throwable t) {
                wdDelay = Math.min(wdDelay * 2, 300_000L); // 失败退避至 5min 上限
                log("看门狗：重连失败（" + t.getMessage() + "），"
                        + (wdDelay / 1000) + "s 后重试");
            } finally {
                wdBusy = false;
            }
        });
    }

    // ---------------- P5：哨兵/四向录制状态（进程级，权威在此） ----------------

    /** 四路后台录制引擎（原 MainActivity.sentryRec 迁入；数组引用恒定，元素写入天然共享） */
    public static final SentryRecorder[] sentryRec = new SentryRecorder[4];
    /** 四路预览实例（UI 绑定，随 Activity 生灭；数组引用恒定） */
    public static final SentryPreview[] sentryPrev = new SentryPreview[4];
    /** 四路错误信息 */
    public static final String[] sentryErrMsg = new String[4];
    /** P6 当前会话目录（四路共享；写入点一律双写 AppCore+镜像） */
    public static volatile java.io.File sessionDir;
    /** 四向录制器（SentryPage/回放/四向 共享） */
    public static volatile QuadRecorder quadRec;

    /** 正在录制的哨兵路数（语义与原 SentryCore.countRecording 完全一致——
     *  四向有自己的分段时钟 sQuadSegTask，不并入本计数，避免空转切片） */
    public static int countRecording() {
        int n = 0;
        for (SentryRecorder r : sentryRec) {
            if (r != null && r.isRecording()) {
                n++;
            }
        }
        return n;
    }

    /** P6 统一分段时钟：到点换切片目录（四路 rotateSegment 同一 File → 严格同目录）。
     *  v3.10 P5：原 MainActivity.sessionSegTask 迁入——进程级单实例，
     *  Activity 销毁后切片轮转照常（录制不再随界面死亡中断）。 */
    public static final Runnable sessionSegTask = new Runnable() {
        @Override
        public void run() {
            if (countRecording() <= 0 || sessionDir == null) {
                return;
            }
            java.io.File nd = SentryStorage.newSessionDir(sessionDir.getParentFile());
            log("P6 分段切片 → " + nd.getName());
            sessionDir = nd;
            for (SentryRecorder r : sentryRec) {
                if (r != null) {
                    r.rotateSegment(nd);
                }
            }
            scheduleNextSegment();
        }
    };

    /** 分段时钟排程（原 MainActivity.scheduleNextSegment 迁入） */
    public static void scheduleNextSegment() {
        ui.removeCallbacks(sessionSegTask);
        int segMin = SentryPrefs.segMinutes(sCtx);
        if (segMin > 0) {
            ui.postDelayed(sessionSegTask, segMin * 60_000L);
        }
    }

    // ---------------- v3.13：录制链零散状态（原 MainActivity 字段迁入） ----------------

    /** 四路单路失败自动重启计数 */
    public static final int[] laneRetry = new int[4];
    /** 用户主动全停标记（收尾时才允许 tidy 空目录） */
    public static volatile boolean stopAllRequested;

    // ---------------- P3：UI 宿主守门（少数确需 Activity 的功能用） ----------------

    private static volatile MainActivity sAct;

    /** MainActivity onCreate 调用（不注销，销毁态由 liveActivity() 判定） */
    public static void setActivity(MainActivity a) {
        sAct = a;
    }

    /** 当前存活的 Activity（销毁/退出中返回 null）——录像开关等 UI 绑定功能的守门 */
    public static MainActivity liveActivity() {
        MainActivity a = sAct;
        return (a == null || a.isDestroyed() || a.isFinishing()) ? null : a;
    }

    private AppCore() {
    }
}
