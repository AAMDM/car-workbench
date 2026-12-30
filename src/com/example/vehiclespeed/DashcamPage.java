package com.example.vehiclespeed;

import java.io.File;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/**
 * v3.27 行车记录仪页：独立于哨兵的四向连续录制（行车场景）。
 *
 * 定位与边界：
 * - 引擎复用 QuadRecorder（AppCore.quadRec 单槽，与哨兵四向互斥，不能同时录）
 * - 比例固定 16:9（盲区同款裁切，鱼眼黑角全消）；档位复用 quad_res（省/标/高），
 *   码率复用 quad_bit_mbps（与哨兵页共享设置）
 * - 纯手动开关：无开机自启、无布防/锁车触发、无移动/振动检测（引擎侧 motionCb=null）
 * - 分段时长独立设置（dc_seg_min，默认 3 分钟）
 * - 存储：<存储根>/Dashcam/<时间戳>/dc.mp4，与 Sentry/ 平级；滚动清理规则复用
 * - 保活：SentryService 前台服务（通知文案按模式区分）；心跳监控防断流
 * - 盲区借帧：起录时若盲区窗开着 → BlindPage.requestBorrowFrame() 切借帧模式
 */
public final class DashcamPage {

    private DashcamPage() {
    }

    static TextView tvDcStatus, tvDcHint;
    static Button btnDcMaster;
    static Button btnDcGearLink; // v3.46：档位联动开关（非P开录 · P停录）
    static Button btnDcPStop;    // v3.56：P档自动停录开关（手动录制 · 回P自动结束，与联动互斥）
    static android.widget.Spinner spDcSeg, spDcTier;

    static volatile boolean dcActive;      // 引擎归属标记（行车记录仪 vs 哨兵）
    static boolean dcStartPending;         // 起录保险窗口期防双击
    static HeartbeatMonitor dcHeartbeat;
    static Runnable sDcSegTask;
    static Runnable sDcTick;
    static int lastDcMbps;                 // 断流自愈重启时复用
    static long dcStartTs;                 // 本轮录制起始（uptime，算时长用）
    static int dcSegCount;                 // 当前分段号
    static final RecoveryPolicy dcRecovery = new RecoveryPolicy(); // v3.144 失败自愈受限策略
    static long dcStartMono;               // 本轮启动时刻（uptime，判启动失败）

    static boolean isOn() {
        return dcActive;
    }

    // ---------------- 页面 ----------------

    static void init(MainActivity act) {
        tvDcStatus = (TextView) act.findViewById(R.id.tvDcStatus);
        tvDcHint = (TextView) act.findViewById(R.id.tvDcHint);
        btnDcMaster = (Button) act.findViewById(R.id.btnDcMaster);
        btnDcGearLink = (Button) act.findViewById(R.id.btnDcGearLink); // v3.46
        btnDcPStop = (Button) act.findViewById(R.id.btnDcPStop); // v3.56
        spDcSeg = (android.widget.Spinner) act.findViewById(R.id.spDcSeg);
        spDcTier = (android.widget.Spinner) act.findViewById(R.id.spDcTier);
        btnDcMaster.setOnClickListener(v -> toggle(act));
        btnDcGearLink.setOnClickListener(v -> { // v3.46：档位联动开关
            GearLink.setEnabled(act, !GearLink.isEnabled());
            applyGearLinkBtn();
            applyPStopBtn(); // v3.56：互斥联动后同步刷新另一开关
        });
        btnDcPStop.setOnClickListener(v -> { // v3.56：P档自动停录开关
            DcPStop.setEnabled(act, !DcPStop.isEnabled());
            applyPStopBtn();
            applyGearLinkBtn(); // 互斥联动后同步刷新另一开关
        });

        // 分段时长（独立于哨兵）
        final String[] segItems = {"分段：1 分钟", "分段：3 分钟", "分段：5 分钟", "分段：10 分钟"};
        final int[] segVals = {1, 3, 5, 10};
        android.widget.ArrayAdapter<String> segAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, segItems);
        segAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spDcSeg.setAdapter(segAd);
        int cur = SentryPrefs.dcSegMinutes(act);
        for (int i = 0; i < segVals.length; i++) {
            if (segVals[i] == cur) {
                spDcSeg.setSelection(i, false);
                break;
            }
        }
        spDcSeg.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setDcSegMinutes(act, segVals[pos]);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        // 档位（与哨兵共用 quad_res；比例固定 16:9 不暴露选项）
        final String[] tierItems = {"档位：省（低存储）", "档位：标（默认）", "档位：高（1:1 零损）"};
        android.widget.ArrayAdapter<String> tierAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, tierItems);
        tierAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spDcTier.setAdapter(tierAd);
        spDcTier.setSelection(SentryPrefs.quadRes(act), false);
        spDcTier.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setQuadRes(act, pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        StorageLimitUi.bindDashcam(act); // v3.144 记录仪独立存储上限
        refresh(act);
    }

    /** v3.46：档位联动按钮文案（recreate 后 init 幂等重读静态开关状态） */
    private static void applyGearLinkBtn() {
        if (btnDcGearLink == null) {
            return;
        }
        boolean on = GearLink.isEnabled();
        btnDcGearLink.setText(on
                ? "档位联动：开（非P开录 · P停录）" : "档位联动：关（非P开录 · P停录）");
        btnDcGearLink.setTextColor(on ? 0xFF26C6DA
                : tvDcStatus != null ? tvDcStatus.getCurrentTextColor() : 0xFFCCCCCC);
    }

    /** v3.56：P档自动停录按钮文案（recreate 后 init 幂等重读静态开关状态） */
    private static void applyPStopBtn() {
        if (btnDcPStop == null) {
            return;
        }
        boolean on = DcPStop.isEnabled();
        btnDcPStop.setText(on
                ? "P档自动停录：开（手动录制 · 回P自动结束）"
                : "P档自动停录：关（手动录制 · 回P自动结束）");
        btnDcPStop.setTextColor(on ? 0xFF26C6DA
                : tvDcStatus != null ? tvDcStatus.getCurrentTextColor() : 0xFFCCCCCC);
    }

    /** 进页/状态变化刷新（幂等；引擎状态权威在 AppCore/dcActive） */
    static void refresh(MainActivity act) {
        if (tvDcStatus == null) {
            return;
        }
        applyGearLinkBtn(); // v3.46：联动按钮状态随刷新
        applyPStopBtn(); // v3.56：P档自动停录按钮状态随刷新
        // v3.40：档位双向联动——与哨兵页共用 quad_res 键，进页时同步显示
        //（先比对再设，防 onItemSelected 回写循环）
        if (spDcTier != null) {
            int pos = SentryPrefs.quadRes(act);
            if (spDcTier.getSelectedItemPosition() != pos) {
                spDcTier.setSelection(pos, false);
            }
        }
        QuadRecorder r = AppCore.quadRec;
        boolean rec = dcActive && r != null && r.isRecording();
        btnDcMaster.setText(rec ? "■ 停止录制" : "● 开始录制");
        if (!dcActive) {
            tvDcStatus.setText(rec ? "● 四向录制中（哨兵）" : "行车记录仪待机");
            return;
        }
        tvDcStatus.setText(rec ? "● 录制中（" + elapsedStr() + " · 第 " + dcSegCount + " 段）"
                : "引擎启动中…");
    }

    static String elapsedStr() {
        if (dcStartTs <= 0) {
            return "00:00";
        }
        long s = (android.os.SystemClock.uptimeMillis() - dcStartTs) / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    // ---------------- 开关 ----------------

    /** 开/关（悬浮球与页面共用；Context 化，无 Activity 也能停） */
    static void toggle(android.content.Context c) {
        if (dcActive || (AppCore.quadRec != null && AppCore.quadRec.isRecording())) {
            stopEngine(c);
            return;
        }
        start(c);
    }

    static void start(android.content.Context c) {
        if (dcStartPending) {
            return;
        }
        if (c.checkSelfPermission("android.permission.CAMERA")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            AppCore.toast("请先授予摄像头权限");
            return;
        }
        if (AppCore.quadRec != null && AppCore.quadRec.isRecording()) {
            AppCore.toast(DashcamPage.dcActive
                    ? "行车记录仪已在录制中" : "哨兵四向录制中，请先停止");
            return;
        }
        if (AppCore.countRecording() > 0) {
            AppCore.toast("单路录制中，请先停止全部录制");
            return;
        }
        dcRecovery.reset(); // 新一次启动意图，重置连续失败计数
        dcStartPending = true;
        SentryCore.ensureUidUnlockThen(c, () -> {
            dcStartPending = false;
            startEngine(c);
        });
    }

    /** 启动引擎（uid 保险回调驱动，主线程） */
    static void startEngine(android.content.Context act) {
        SentryStorage.Dir d = SentryStorage.pickDir(act, SentryPrefs.saveDir(act));
        if (d.label.startsWith("⚠")) {
            AppCore.toast(d.label);
            return;
        }
        File dcRoot = SentryStorage.dashcamRoot(d.dir);
        String cleaned = SentryStorage.enforceLimit(dcRoot, SentryPrefs.dashcamLimitMb(act), null); // v3.144 记录仪独立上限
        if (cleaned != null) {
            AppCore.log("记录仪P6 " + cleaned);
        }
        File session = SentryStorage.newDashcamSession(dcRoot);
        AppCore.sessionDir = session;
        int mbps = SentryPrefs.quadBitMbps(act);
        int[] sz = SentryPrefs.quadResSize(SentryPrefs.quadRes(act), true); // 固定 16:9
        AppCore.log("[行车记录仪] 会话 → Dashcam/" + session.getName()
                + "（" + sz[0] + "×" + sz[1] + " · " + mbps + " Mbps · 分段 "
                + SentryPrefs.dcSegMinutes(act) + " 分钟 · 无移动/振动检测）");
        dcActive = true;
        dcStartTs = 0;
        dcSegCount = 1;
        dcStartMono = android.os.SystemClock.elapsedRealtime();
        // 引擎：motionCb=null → 不建运动检测旁路（零检测开销，纯连续录制）
        AppCore.quadRec = new QuadRecorder(act, SentryPrefs.camIds(act),
                makeDcListener(), AppCore::log, null);
        AppCore.quadRec.startRecording(session, "dc", mbps, sz);
        lastDcMbps = mbps;
        updateStatus();
        // v1.98 同款：发起即出通知（引擎初始化异步，recording 置位等起录）
        SentryService.start(act, 1);
        scheduleNextDcSegment();
        startHeartbeat(act);
        startTick(); // v3.144：即使相机打开失败也保持节拍，以便启动失败自愈接管
    }

    static void stopEngine(android.content.Context act) {
        if (sDcSegTask != null) {
            AppCore.ui.removeCallbacks(sDcSegTask);
        }
        stopTick();
        if (dcHeartbeat != null) {
            dcHeartbeat.stop();
            dcHeartbeat = null;
        }
        QuadRecorder r = AppCore.quadRec;
        if (r != null) {
            r.stopRecording();
        }
        AppCore.quadRec = null;
        dcActive = false;
        updateStatus();
        SentryCore.syncSentryService(act); // 无其他录制则撤前台服务（幂等）
    }

    // ---------------- 监听 / 分段 / 心跳 ----------------

    static SentryCamListener makeDcListener() {
        return new SentryCamListener() {
            @Override
            public void onOpened(String camId, android.util.Size size) {
            }

            @Override
            public void onError(String camId, String msg) {
                AppCore.log("✗ [行车记录仪] " + msg);
                updateStatus();
            }

            @Override
            public void onRecordStarted(String camId, File file, android.util.Size size) {
                dcStartTs = android.os.SystemClock.uptimeMillis();
                AppCore.log("[行车记录仪] ● 起录 → " + file.getAbsolutePath());
                BlindPage.requestBorrowFrame(); // 盲区窗开着则切借帧
                updateStatus();
                startTick();
            }

            @Override
            public void onRecordStopped(String camId, File file, boolean ok) {
                try {
                    if (!ok && file != null && file.exists() && file.length() == 0) {
                        file.delete();
                    }
                } catch (Exception ignore) {
                }
                AppCore.log("[行车记录仪] ■ 已停止: "
                        + (file != null ? file.getName() : ""));
                SentryStorage.tidySession(file != null ? file.getParentFile() : null);
                stopTick();
                updateStatus();
            }

            @Override
            public void onRecordError(String camId, String msg, File partial) {
                try {
                    if (partial != null && partial.exists() && partial.length() == 0) {
                        partial.delete();
                    }
                } catch (Exception ignore) {
                }
                AppCore.log("✗ [行车记录仪] 录制失败: " + msg);
                stopTick();
                updateStatus();
            }
        };
    }

    /** 分段时钟（记录仪独立分段时长） */
    static void scheduleNextDcSegment() {
        if (sDcSegTask == null) {
            sDcSegTask = new Runnable() {
                @Override
                public void run() {
                    QuadRecorder r = AppCore.quadRec;
                    if (!dcActive || r == null || !r.isRecording()
                            || AppCore.sessionDir == null) {
                        return;
                    }
                    // v3.144：每段切换前按记录仪独立上限滚动删旧，修复满盘不删旧
                    File dcRoot = AppCore.sessionDir.getParentFile();
                    String cl = SentryStorage.enforceLimit(dcRoot,
                            SentryPrefs.dashcamLimitMb(AppCore.ctx()),
                            AppCore.sessionDir);
                    if (cl != null) {
                        AppCore.log("[行车记录仪] " + cl);
                    }
                    if (dcRoot != null && dcRoot.getUsableSpace() < 64L * 1024 * 1024) {
                        AppCore.log("⚠ [行车记录仪] 可用空间不足 64MB，停止录制（防写满盘）");
                        stopEngine(AppCore.ctx());
                        return;
                    }
                    File nd = SentryStorage.newDashcamSession(dcRoot);
                    AppCore.log("[行车记录仪] 分段切片 → " + nd.getName());
                    dcSegCount++;
                    AppCore.sessionDir = nd;
                    r.rotateSegment(nd);
                    scheduleNextDcSegment();
                }
            };
        }
        AppCore.ui.removeCallbacks(sDcSegTask);
        int segMin = SentryPrefs.dcSegMinutes(AppCore.ctx());
        if (segMin > 0) {
            AppCore.ui.postDelayed(sDcSegTask, segMin * 60_000L);
        }
    }

    static void startHeartbeat(android.content.Context act) {
        if (dcHeartbeat != null) {
            dcHeartbeat.stop();
        }
        dcHeartbeat = new HeartbeatMonitor(new HeartbeatMonitor.Source() {
            @Override
            public File file() {
                QuadRecorder r = AppCore.quadRec;
                return r != null ? r.currentFile() : null;
            }

            @Override
            public boolean active() {
                return dcActive && AppCore.quadRec != null && AppCore.quadRec.isRecording();
            }
        }, stall -> {
            AppCore.log("⚠ [行车记录仪] 心跳告警: " + stall);
            AppCore.ui.post(() -> {
                if (dcActive && AppCore.quadRec != null && AppCore.quadRec.isRecording()) {
                    recoverDc(act, "断流：" + stall);
                }
            });
        }, 5000);
        dcHeartbeat.start();
    }

    // ---------------- 状态行 1s 刷新 ----------------

    static void startTick() {
        if (sDcTick != null) {
            return;
        }
        sDcTick = new Runnable() {
            @Override
            public void run() {
                if (!dcActive) {
                    sDcTick = null;
                    return;
                }
                MainActivity act = AppCore.liveActivity();
                boolean recording = AppCore.quadRec != null && AppCore.quadRec.isRecording();
                if (recording) {
                    dcRecovery.recordSuccess(); // v3.144：确认进入录制，清零连续失败
                    if (act != null && tvDcStatus != null) {
                        tvDcStatus.setText("● 录制中（" + elapsedStr()
                                + " · 第 " + dcSegCount + " 段）");
                    }
                } else if (android.os.SystemClock.elapsedRealtime() - dcStartMono > 6000L) {
                    // v3.144：启动后 6s 仍未进入录制 → 判定启动失败，受限自愈
                    recoverDc(AppCore.ctx(), "引擎启动后未进入录制状态");
                }
                AppCore.ui.postDelayed(this, 1000);
            }
        };
        AppCore.ui.postDelayed(sDcTick, 1000);
    }

    /** v3.144：录制失败受限自愈（冷却 + 连续失败上限，超限 fail-safe 停录） */
    static void recoverDc(android.content.Context act, String why) {
        if (!dcActive) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        RecoveryPolicy.Decision d = dcRecovery.check(now);
        if (!d.allowed) {
            AppCore.log("⚠ [行车记录仪] 自愈跳过：" + why + " → " + d.reason);
            if (dcRecovery.consecutive() >= RecoveryPolicy.DEFAULT_MAX_CONSECUTIVE) {
                AppCore.log("✗ [行车记录仪] 连续自愈失败，停止录制（fail-safe）");
                stopEngine(act);
                AppCore.toast("行车记录仪多次自愈失败，已停止录制");
            }
            return;
        }
        dcRecovery.recordAttempt(now);
        AppCore.log("[行车记录仪] 失败自愈：" + why + " → " + d.reason);
        stopEngine(act);
        startEngine(act); // 绕过 start() 的 dcRecovery.reset()，保持连续失败计数
    }

    static void stopTick() {
        if (sDcTick != null) {
            AppCore.ui.removeCallbacks(sDcTick);
            sDcTick = null;
        }
    }

    static void updateStatus() {
        MainActivity act = AppCore.liveActivity();
        if (act != null) {
            refresh(act);
        }
    }
}
