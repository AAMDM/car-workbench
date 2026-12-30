package com.example.vehiclespeed;

import java.io.File;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/**
 * v2.88 四向 测试页（自 MainActivity 机械迁出，逻辑零改动）。
 * 范围：GL 合成 demo + 四向录制引擎 + 心跳自愈 + 分段时钟 + 振动检测生产者。
 * static 模式（首参 MainActivity act），与 SentryPage/PlayPage 同范；
 * quadRec/sessionDir 留宿主（哨兵/回放共享），经 act. 访问。
 */
public final class QuadPage {

    private QuadPage() {
    }

// ---- P9a-1：四向 测试页（GL 合成显示 demo） ----
    static TextView navQuad;
    static android.view.View pageQuad;
    static TextView tvQuadStatus, tvQuadMem, tvQuadDet;
    static Button btnQuadStart;
    static Button btnQuadRecord;
    static android.view.TextureView tvQuadOut;
    static QuadDemo quadDemo;
    static boolean quadStartPending; // P9a-2：起录保险窗口期防双击双开
    static HeartbeatMonitor heartbeat; // P7a：四向 录像文件心跳
    static VibrationSensor vibProd; // P7.5b：四向 录制期振动检测（与视觉检测并行）
    static int lastQuadMbps; // P7a：断流自愈重启时复用上次码率
    static long quadSegStartTs; // P7a.5：当前段起始时刻（uptime，事件相对偏移基准）


    /** P9a-2：四向 分段时钟（独立于单路引擎，切段=GL 换靶）；延迟初始化捕获 act */
    static Runnable sQuadSegTask;

    static void scheduleNextQuadSegment(android.content.Context act) { // v3.13：Context 化
        if (sQuadSegTask == null) {
            sQuadSegTask = new Runnable() {
                @Override
                public void run() {
                    if (AppCore.quadRec == null || !AppCore.quadRec.isRecording()
                            || AppCore.sessionDir == null) { // v3.13
                        return;
                    }
                    java.io.File nd = SentryStorage.newSessionDir(AppCore.sessionDir.getParentFile());
                    AppCore.log("四向 分段切片 → " + nd.getName());
                    AppCore.sessionDir = nd; // v3.13：权威直写
                    AppCore.quadRec.rotateSegment(nd);
                    scheduleNextQuadSegment(act);
                }
            };
        }
        AppCore.ui.removeCallbacks(sQuadSegTask);
        int segMin = SentryPrefs.segMinutes(act);
        if (segMin > 0) {
            AppCore.ui.postDelayed(sQuadSegTask, segMin * 60_000L);
        }
    }

    // ---------------- P9a-1：四向 测试页（GL 合成显示 demo） ----------------

    static void initQuad(MainActivity act) {
        tvQuadStatus = (TextView) act.findViewById(R.id.tvQuadStatus);
        tvQuadDet = (TextView) act.findViewById(R.id.tvQuadDet);
        tvQuadMem = (TextView) act.findViewById(R.id.tvQuadMem);
        btnQuadStart = (Button) act.findViewById(R.id.btnQuadStart);
        btnQuadRecord = (Button) act.findViewById(R.id.btnQuadRecord);
        tvQuadOut = (android.view.TextureView) act.findViewById(R.id.tvQuadOut);
        btnQuadStart.setOnClickListener(v -> toggleQuadDemo(act));
        btnQuadRecord.setOnClickListener(v -> toggleQuadRecord(act));
    }

    /** P9a-2：四向 录制开关（与单路录制/预览/合成显示互斥） */
    /** P9a-3：四向 回调（哨兵主按钮与测试页按钮共用） */
    static SentryCamListener makeQuadListener(android.content.Context act) { // v3.13：Context 化
        return new SentryCamListener() {
            @Override
            public void onOpened(String camId, android.util.Size size) {
            }

            @Override
            public void onError(String camId, String msg) {
                tvQuadStatus.setText("✗ 四向：" + msg);
                btnQuadRecord.setText("● 四向录制");
            }

            @Override
            public void onRecordStarted(String camId, java.io.File file,
                                        android.util.Size size) {
                tvQuadStatus.setText("● 四向 录制中 " + size.getWidth() + "×"
                        + size.getHeight() + " → " + file.getName());
                btnQuadRecord.setText("■ 停止四向");
                // P7a.5：段起始基准 + events.txt 段头（事件相对此时刻计秒）
                quadSegStartTs = android.os.SystemClock.uptimeMillis();
                appendQuadSegHeader(act, file);
                SentryCore.updateRecordButton(act); // v3.13：直调（含 UI 守门）
                SentryCore.updateSentryStatus(act);
            }

            @Override
            public void onRecordStopped(String camId, java.io.File file, boolean ok) {
                try {
                    if (!ok && file != null && file.exists() && file.length() == 0) {
                        file.delete();
                    }
                } catch (Exception ignore) {
                }
                if (AppCore.quadRec == null || !AppCore.quadRec.isRecording()) {
                    btnQuadRecord.setText("● 四向录制");
                    tvQuadStatus.setText("四向 已停止: " + (file != null ? file.getName() : ""));
                    if (AppCore.countRecording() == 0) {
                        SentryStorage.tidySession(AppCore.sessionDir);
                    }
                }
                SentryCore.updateRecordButton(act); // v3.13：直调（含 UI 守门）
                SentryCore.updateSentryStatus(act);
                SentryCore.syncSentryService(act);
            }

            @Override
            public void onRecordError(String camId, String msg, java.io.File partial) {
                try {
                    if (partial != null && partial.exists() && partial.length() == 0) {
                        partial.delete();
                    }
                } catch (Exception ignore) {
                }
                tvQuadStatus.setText("✗ 四向 录制失败: " + msg);
                AppCore.log("✗ 四向 录制失败: " + msg);
                SentryCore.updateRecordButton(act); // v3.13：直调（含 UI 守门）
                SentryCore.updateSentryStatus(act);
                SentryCore.syncSentryService(act);
            }
        };
    }

    /** P9a-3：停止 四向 引擎（哨兵主按钮/测试页按钮共用） */
    static void stopQuadEngine(android.content.Context act) { // v3.13：Context 化（球上全停可达）
        if (heartbeat != null) {
            heartbeat.stop();
            heartbeat = null;
        }
        stopVibProd(); // P7.5b：振动检测随录制结束
        if (sQuadSegTask != null) {
            AppCore.ui.removeCallbacks(sQuadSegTask);
        }
        AppCore.quadRec.stopRecording();
        AppCore.quadRec = null; // v3.10 P5：权威在 AppCore
        DashcamPage.dcActive = false; // v3.27：归属清零（哨兵路径停掉记录仪引擎时）
        btnQuadRecord.setText("● 四向录制");
    }

    /** P9a-3：启动 四向 引擎（act.sessionDir 已就绪；uid 保险回调驱动，主线程） */
    static void startQuadEngine(android.content.Context act, int mbps) { // v3.13：Context 化
        if (DashcamPage.dcActive) { // v3.27：行车记录仪占用引擎/相机
            AppCore.toast("行车记录仪录制中，请先在行车记录页停止");
            return;
        }
        AppCore.quadRec = new QuadRecorder(act, SentryPrefs.camIds(act),
                makeQuadListener(act), AppCore::log,
                (lane, ts, score) -> appendQuadEvent(act, lane, ts, score));
        AppCore.quadRec.startRecording(AppCore.sessionDir, "quad", mbps,
                SentryPrefs.quadResSize(SentryPrefs.quadRes(act),
                        SentryPrefs.quadAspect(act) == 1)); // v3.26：档位×比例
        lastQuadMbps = mbps;
        btnQuadRecord.setText("■ 停止四向");
        tvQuadStatus.setText("四向 引擎启动中…");
        scheduleNextQuadSegment(act);
        startVibProd(act); // P7.5b：振动检测随 四向 录制启动
        // v1.98：发起即出通知（引擎初始化是异步的，recording 置位要等起录）
        SentryService.start(act, 1);
        // P7a：文件心跳——静默断流告警 + 自动重启引擎
        heartbeat = new HeartbeatMonitor(new HeartbeatMonitor.Source() {
            @Override
            public File file() {
                QuadRecorder r = AppCore.quadRec;
                return r != null ? r.currentFile() : null;
            }

            @Override
            public boolean active() {
                QuadRecorder r = AppCore.quadRec;
                return r != null && r.isRecording();
            }
        }, stall -> {
            AppCore.log("⚠ 心跳告警: " + stall);
            AppCore.ui.post(() -> {
                if (AppCore.quadRec != null && AppCore.quadRec.isRecording()) {
                    AppCore.log("四向 断流自愈：重启引擎");
                    int mb = lastQuadMbps;
                    stopQuadEngine(act);
                    AppCore.sessionDir = SentryStorage.newSessionDir(AppCore.sessionDir.getParentFile());
                    SentryCore.ensureUidUnlockThen(act, () -> startQuadEngine(act, mb)); // v3.13：直调
                }
            });
        }, 5000);
        heartbeat.start();
    }

    static void toggleQuadRecord(MainActivity act) {
        if (DashcamPage.dcActive) { // v3.27：行车记录仪占用引擎
            act.toast("行车记录仪录制中，请先在行车记录页停止");
            return;
        }
        if (act.quadRec != null && act.quadRec.isRecording()) {
            stopQuadEngine(act);
            return;
        }
        if (act.checkSelfPermission("android.permission.CAMERA")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(new String[]{"android.permission.CAMERA"}, 1003);
            return;
        }
        if (act.countRecording() > 0) {
            act.toast("单路录制中，请先 ■ 停止全部");
            return;
        }
        if (act.sentryAnyOn()) {
            act.stopSentryPreview(); // 互斥：收预览让出相机
        }
        // v2.07：从输入框实时落盘（同上，防止录制/回放目录错位）
        SentryPrefs.setSaveDir(act, act.etSentryDir.getText().toString().trim());
        if (quadDemo != null && quadDemo.isRunning()) {
            quadDemo.stop(); // 合成显示与 四向 录制共用相机，先收
            quadDemo = null;
            btnQuadStart.setText("开启合成");
            if (sQuadMemTick != null) {
            act.ui.removeCallbacks(sQuadMemTick);
        }
        }
        SentryStorage.Dir d = SentryStorage.pickDir(act, SentryPrefs.saveDir(act));
        if (d.label.startsWith("⚠")) {
            act.toast(d.label);
            return;
        }
        String cleaned = SentryStorage.enforceLimit(d.dir, SentryPrefs.dashcamLimitMb(act), null);
        if (cleaned != null) {
            act.log("哨兵P6 " + cleaned);
        }
        act.sessionDir = SentryStorage.newSessionDir(d.dir);
        AppCore.sessionDir = act.sessionDir; // v3.10 P5 双写
        act.log("四向 录制会话 → " + act.sessionDir.getName() + "（" + d.label + "）");
        int mbps = SentryPrefs.quadBitMbps(act);
        int[] sz = SentryPrefs.quadResSize(SentryPrefs.quadRes(act),
                SentryPrefs.quadAspect(act) == 1); // v3.26：档位×比例
        act.log("四向 码率 " + mbps + " Mbps · 输出 "
                + sz[0] + "×" + sz[1]
                + (SentryPrefs.quadAspect(act) == 1 ? "（16:9 盲区同款裁切）" : ""));
        if (quadStartPending) {
            return; // 保险窗口期防双击双开（引擎创建是异步的）
        }
        quadStartPending = true;
        // 后台开相机：同 P6.5，先同步挂 uid 保险
        act.ensureUidUnlockThen(() -> {
            quadStartPending = false;
            startQuadEngine(act, mbps);
        });
    }

    /** P7a.5：运动事件写入当前会话目录 events.txt（JSON Lines，t=相对段起始秒）。
     *  低频追加，每次 open-append-close；检测线程调用。 */
    static void appendQuadEvent(android.content.Context act, int lane, long ts, int score) { // v3.13：Context 化
        try {
            if (AppCore.sessionDir == null) {
                return;
            }
            double rel = Math.max(0, (ts - quadSegStartTs) / 1000.0);
            String line = "{\"t\":"
                    + String.format(java.util.Locale.US, "%.1f", rel)
                    + ",\"lane\":\"" + MainActivity.SENTRY_TAG[lane] + "\",\"score\":" + score + "}";
            java.io.FileWriter fw = new java.io.FileWriter(
                    new java.io.File(AppCore.sessionDir, "events.txt"), true);
            fw.write(line + "\n");
            fw.close();
        } catch (Throwable ignore) {
        }
    }

    /** P7a.5：段头行（每段起录时追加，播放器对账用） */
    static void appendQuadSegHeader(android.content.Context act, java.io.File segFile) { // v3.13：Context 化
        try {
            if (AppCore.sessionDir == null || segFile == null) {
                return;
            }
            String t = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.US).format(new java.util.Date());
            java.io.FileWriter fw = new java.io.FileWriter(
                    new java.io.File(AppCore.sessionDir, "events.txt"), true);
            fw.write("# seg=" + segFile.getName() + " start=" + t + "\n");
            fw.close();
        } catch (Throwable ignore) {
        }
    }

    /** P7.5b：振动事件写入 events.txt（lane=vibration，score=峰值 m/s²） */
    static void appendVibEvent(android.content.Context act, long ts, float score) { // v3.13：Context 化
        try {
            if (AppCore.sessionDir == null) {
                return;
            }
            double rel = Math.max(0, (ts - quadSegStartTs) / 1000.0);
            String line = "{\"t\":"
                    + String.format(java.util.Locale.US, "%.1f", rel)
                    + ",\"lane\":\"vibration\",\"score\":"
                    + String.format(java.util.Locale.US, "%.2f", score) + "}";
            java.io.FileWriter fw = new java.io.FileWriter(
                    new java.io.File(AppCore.sessionDir, "events.txt"), true);
            fw.write(line + "\n");
            fw.close();
        } catch (Throwable ignore) {
        }
    }

    /** P7.5b：启动 四向 录制期振动检测（关闭档不建实例；看门狗自愈，失败不影响录制） */
    static void startVibProd(android.content.Context act) { // v3.13：Context 化
        int sens = SentryPrefs.vibSens(act);
        if (sens >= 3) {
            AppCore.log("振动检测已关闭（灵敏度=关闭）");
            return;
        }
        stopVibProd();
        vibProd = new VibrationSensor(act, new VibrationSensor.Listener() {
            @Override
            public void onSample(float amp, float jerk) {
            }

            @Override
            public void onEvent(String ch, float score, float other, long ts) {
                appendVibEvent(act, ts, score);
                // v2.50：ACC 事件附 jerk 对侧值（m/s³），JERK 事件附幅值对侧值（m/s²）
                AppCore.log(String.format(java.util.Locale.US,
                        "⚠ 检测到振动[%s]: 峰值 %.2f %s（%s %.2f）→ events.txt",
                        ch, score, "ACC".equals(ch) ? "m/s²" : "m/s³",
                        "ACC".equals(ch) ? "jerk" : "幅值", other));
            }
        });
        vibProd.setLogger(AppCore::log);
        vibProd.setSens(sens);
        if (!vibProd.available()) {
            AppCore.log("✗ 本机无加速度传感器，振动检测不可用");
            vibProd = null;
            return;
        }
        vibProd.start();
        AppCore.log("振动检测已启动（灵敏度 " + (sens == 0 ? "低" : sens == 1 ? "中" : "高")
                + "，200Hz，ACC线 " + VibrationSensor.TH_BY_LEVEL[sens]
                + " / JERK线 " + VibrationSensor.JTH_BY_LEVEL[sens] + "）");
    }

    static void stopVibProd() {
        if (vibProd != null) {
            vibProd.stop();
            vibProd = null;
        }
    }

    static void toggleQuadDemo(MainActivity act) {        act.blindReleaseFor("合成启动"); // v2.59 仲裁
        if (quadDemo != null && quadDemo.isRunning()) {
            quadDemo.stop();
            quadDemo = null;
            btnQuadStart.setText("开启合成");
            if (sQuadMemTick != null) {
            act.ui.removeCallbacks(sQuadMemTick);
        }
            tvQuadMem.setText("可用内存 --");
            return;
        }
        if (act.checkSelfPermission("android.permission.CAMERA")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(new String[]{"android.permission.CAMERA"}, 1003);
            return;
        }
        if (act.countRecording() > 0) {
            act.toast("录制中相机被占用，请先 ■ 停止全部");
            return;
        }
        if (act.quadRec != null && act.quadRec.isRecording()) {
            act.toast("四向 录制中，请先 ■ 停止四向");
            return;
        }
        if (act.sentryAnyOn()) {
            act.stopSentryPreview(); // 互斥：收预览让出四路相机
            act.log("四向 demo：预览已收起");
        }
        // 落盘 ID 设置（与哨兵同一套 ID）
        SentryPrefs.setCamIds(act,
                act.etCamF.getText().toString().trim(),
                act.etCamB.getText().toString().trim(),
                act.etCamL.getText().toString().trim(),
                act.etCamR.getText().toString().trim());
        quadDemo = new QuadDemo(act, new QuadDemo.Callback() {
            @Override
            public void onStatus(String msg) {
                tvQuadStatus.setText(msg);
            }

            @Override
            public void onDetect(String msg) { // P7a：检测数据实时可视化
                tvQuadDet.setText("检测： " + msg);
            }
        });
        quadDemo.start(tvQuadOut, SentryPrefs.camIds(act));
        btnQuadStart.setText("关闭合成");
        refreshQuadMem(act);
        if (sQuadMemTick != null) {
            act.ui.removeCallbacks(sQuadMemTick);
        }
        scheduleQuadMemTick(act);
    }

    /** demo 内存监控：5s 刷新（GL 上下文+纹理开销观察用） */
static Runnable sQuadMemTick;
static MainActivity sQuadMemTickAct; // v3.12 P6：闭包所属代（换代重建）

    static void scheduleQuadMemTick(MainActivity act) {
        if (sQuadMemTick != null) {
            act.ui.removeCallbacks(sQuadMemTick); // v3.12 P6：防换代后双链
        }
        if (sQuadMemTick == null || sQuadMemTickAct != act) {
            sQuadMemTickAct = act;
            sQuadMemTick = new Runnable() {
                @Override
                public void run() {
                    if (quadDemo == null || !quadDemo.isRunning()) {
                        return;
                    }
                    refreshQuadMem(act);
                    act.ui.postDelayed(sQuadMemTick, 5000);
                }
            };
        }
        act.ui.postDelayed(sQuadMemTick, 5000);
    }

    static void refreshQuadMem(MainActivity act) {
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) act.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            tvQuadMem.setText("系统可用内存 " + (mi.availMem / 1048576) + " MB"
                    + "（合成输出 1920×1440 · 每路 640×480）");
        } catch (Exception e) {
            tvQuadMem.setText("可用内存 --");
        }
    }

    // ---- 外部接口壳（MainActivity/盲区/退出流程） ----

    /** 释放录制伴生线程（心跳自愈 + 振动检测；App 退出/引擎全停路径） */
    static void stopRecordingLoop(MainActivity act) {
        if (heartbeat != null) {
            heartbeat.stop();
            heartbeat = null;
        }
        stopVibProd();
    }

    static boolean demoRunning() {
        return quadDemo != null && quadDemo.isRunning();
    }

    /** 收起合成 demo（哨兵/退出路径；幂等） */
    static void stopDemo(MainActivity act) {
        if (quadDemo != null) {
            quadDemo.stop();
            quadDemo = null;
            btnQuadStart.setText("开启合成");
            if (sQuadMemTick != null) {
                act.ui.removeCallbacks(sQuadMemTick);
            }
        }
    }

    /** onRequestPermissionsResult 四向分支（requestCode=1003 授权结果） */
    static void onCamPermission(MainActivity act, boolean granted) {
        if (granted) {
            toggleQuadDemo(act);
        } else {
            act.toast("未授予摄像头权限，无法开启合成");
        }
    }
}
