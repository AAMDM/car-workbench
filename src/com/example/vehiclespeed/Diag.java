package com.example.vehiclespeed;

import android.view.View;

/**
 * v2.93 环境探测与诊断（自 MainActivity 机械迁出，逻辑零改动）。
 * probeEnvironment 双域徽标/状态卡 + root 自取证/CMD_DIAG/CLI 兜底通道。
 */
public final class Diag {

    private Diag() {
    }

    static boolean diagRan; // v1.x：自动诊断只跑一次
    private static String lastEnvKey;      // v2.16：环境域状态去重（回前台重复确认不再刷日志）
    private static Boolean lastEngineRunning; // v2.16：引擎运行态去重

static void probeEnvironment(MainActivity act) {
        final IVehicleBridge b = act.bridge;
        if (b == null) return;
        act.executor.execute(() -> {
            String info;
            try {
                info = b.info();
            } catch (Throwable t) {
                act.ui.post(() -> {
                    act.log("环境探测失败: " + t.getMessage());
                    setEnvBadge(act, "环境未知", act.isNightMode() ? "#d29922" : "#9a6700");
                });
                return;
            }
            final String hal = act.jsonStr(info, "hal");
            final String audio = act.jsonStr(info, "audio");
            // v2.16：环境域去重——回前台重复确认时状态不变则静默
            final String envKey = hal + "|" + audio;
            final boolean envSame = envKey.equals(lastEnvKey);
            lastEnvKey = envKey;
            final boolean showEnvLog = !envSame;
            act.ui.post(() -> {
                // 车控域（vehicle HAL）
                String veh, vehColor;
                if ("real".equals(hal)) {
                    veh = "真实环境";
                    vehColor = "#58d364";
                    if (showEnvLog) {
                        act.log("【真实环境】已连接车机 HIDL（android.hardware.automotive.vehicle@2.0）");
                    }
                } else if ("mock".equals(hal)) {
                    veh = "模拟环境";
                    vehColor = "#d29922";
                    act.log("【模拟环境】设备无此 HAL，当前为 Mock 数据（数值非真实）");
                } else if ("failing".equals(hal)) {
                    veh = "HAL异常";
                    vehColor = "#f85149";
                    act.log("【HAL 异常】服务端 HAL 初始化失败，读写将如实报错");
                } else {
                    veh = "环境未知";
                    vehColor = "#d29922";
                    act.log("环境信息: " + info);
                }
                // 音频域（IHzAudioControl DSP 音效 HAL，v1.25 新增）
                String au;
                if ("real".equals(audio)) {
                    au = "音频✓";
                    if (showEnvLog) {
                        act.log("【音频域】IHzAudioControl 已连接（DSP 音效 HAL，hwbinder 直调）");
                    }
                } else if ("mock".equals(audio)) {
                    au = "音频模拟";
                    act.log("【音频域·模拟】本机无 com.hozonauto.hardware.dsp@1.0::IHzAudioControl，音频为 Mock 数据");
                } else if ("failing".equals(audio)) {
                    au = "音频异常";
                    act.log("【音频域异常】IHzAudioControl 初始化失败，音频读写将如实报错");
                } else {
                    au = "无音频";
                    act.log("【音频域】不可用（此通道不含音频 HAL）");
                }
                // 徽标双域合一：任一域异常=红，双域真实=绿，其余=黄（P3b 按深浅色取对比度适配色）
                boolean bad = "HAL异常".equals(veh) || "音频异常".equals(au);
                boolean good = "真实环境".equals(veh) && "音频✓".equals(au);
                String cBad = act.isNightMode() ? "#f85149" : "#cf222e";
                String cGood = act.isNightMode() ? "#58d364" : "#1a7f37";
                String cWarn = act.isNightMode() ? "#d29922" : "#9a6700";
                setEnvBadge(act, veh + "·" + au, bad ? cBad : good ? cGood : cWarn);
                // UI-2 状态面板：服务状态卡（连接时探测一次，不轮询）
                if (act.tvSvc != null) {
                    String head = act.USE_LOCAL_ADB
                            ? "引擎：内置 ADB root 直调（无需 Shizuku）"
                            : "Shizuku: UserService 直调（uid=" + rikka.shizuku.Shizuku.getUid() + "）";
                    act.tvSvc.setText(head + "\n车控域: " + veh + "\n音频域: " + au);
                }
            });
            // v1.26 P1：顺带查询引擎状态，同步「启动/停止自动化」按钮文案
            try {
                final String es = b.engineStatus();
                final boolean supported = es != null && !es.contains("\"error\"");
                final boolean running = es != null && es.contains("\"state\":\"running\"");
                act.ui.post(() -> {
                    if (!supported) {
                        act.btnEngine.setEnabled(false);
                        act.log("【自动化】此通道无引擎: " + es);
                    } else {
                        EngineCtl.setEngineBtn(act, running);
                        // v2.16：运行态去重——回前台重复确认不再刷引擎状态日志
                        boolean engSame = lastEngineRunning != null
                                && lastEngineRunning == running;
                        lastEngineRunning = running;
                        if (!engSame) {
                            act.log("【自动化】引擎" + (running ? "运行中" : "已停止") + " -> " + es);
                        }
                    }
                    EngineCtl.setEngineLine(act, es);
                    // 引擎就绪后首次读取能量状态（此后仅点击重读，不主动刷新）
                    EngineCtl.readEnergy(act);
                });
            } catch (Throwable t) {
                act.ui.post(() -> act.log("【自动化】引擎状态查询失败: " + t.getMessage()));
            }
        });
    }

    /** 标题右侧的环境徽标 */
    static void setEnvBadge(MainActivity act, String text, String color) {
        if (act.tvVer != null) {
            act.tvVer.setText(text);
            act.tvVer.setTextColor(android.graphics.Color.parseColor(color));
        }
    }

/** 单条精简诊断命令 */
    static String CMD_DIAG =
            "echo \"uid=`id -u` sctx=`id -Z 2>/dev/null` se=`getenforce`\"; " +
            "echo \"VINTF automotive:\"; grep -riE 'automotive.vehicle' /vendor/etc/vintf /odm/etc/vintf /system/etc/vintf 2>/dev/null | head -3 || echo '(无)'; " +
            "echo \"lshal vehicle:\"; lshal list 2>&1 | grep -i vehicle || echo '(无)'";

    static void autoDiagnostics(MainActivity act, String reason) {
        if (diagRan) return;
        diagRan = true;
        runDiagnostics(act, reason);
    }

    static void runDiagnostics(MainActivity act, String reason) {
        act.log("===== root 自取证（" + reason + "）=====");
        act.executor.execute(() -> {
            runRootCmd(act, "诊断", CMD_DIAG);

            // 探测 root 命令通道：有 HAL 则直接启用真实读取
            try {
                CliBridge cb = new CliBridge(act);
                final String probe = cb.info();
                act.ui.post(() -> act.log("★ root 通道探测 -> " + probe));
                enableCliBridge(act, cb);
            } catch (Throwable t) {
                act.ui.post(() -> act.log("✗ root 通道异常: " + t));
            }

            act.ui.post(() -> act.log("===== 自取证结束 ====="));
        });
    }

    /**
     * root 命令通道（已屏蔽自动触发，仅手动诊断时作为兜底启用）：
     * 经 Shizuku newProcess() 在 root 进程中跑 app_process + HalCli，
     * 直接访问 HIDL。不依赖 UserService 机制。
     * 注意：UserService 直调通道已连接时跳过启用，避免把 act.bridge 降级成慢速 CLI。
     */
    static void enableCliBridge(MainActivity act, final CliBridge cb) {
        act.ui.post(() -> {
            if (act.cliBridge != null) return;
            if (act.bound && act.bridge != null) {
                act.log("UserService 直调通道优先，跳过 root 命令通道启用");
                return;
            }
            act.cliBridge = cb;
            AppCore.bridge = cb; // v3.10 P2：权威同步
            AppCore.bound = true;
            act.bridge = cb;
            act.usingShizuku = true;
            act.log("✓ 已启用【root 命令通道】：经 newProcess() 在 root 进程访问 HIDL");
        });
    }

    static void runRootCmd(MainActivity act, String title, String shell) {
        final ShizukuShell.Result r =
                ShizukuShell.run(new String[]{"/system/bin/sh", "-c", shell}, 10000);
        StringBuilder sb = new StringBuilder();
        sb.append("★ root 执行 [").append(title).append("] exit=").append(r.exit)
                .append(r.ok() ? "" : ("  调用失败: " + r.error)).append("\n");
        if (!r.ok()) {
            act.ui.post(() -> logBlock(act, sb.toString()));
            return;
        }
        String body = r.out;
        if (body == null || body.trim().isEmpty()) {
            body = r.err;
        }
        if (body == null || body.trim().isEmpty()) {
            sb.append("  （命令无任何输出）\n");
        } else {
            String[] lines = body.split("\n");
            int limit = Math.min(lines.length, 260);
            for (int i = 0; i < limit; i++) {
                sb.append("  | ").append(lines[i]).append("\n");
            }
            if (lines.length > limit) {
                sb.append("  | ...省略 ").append(lines.length - limit).append(" 行\n");
            }
        }
        act.ui.post(() -> logBlock(act, sb.toString()));
    }

    /** 整块写入日志区（避免逐行 post；并保持滚动到底部） */
    static void logBlock(MainActivity act, String text) {
        act.ui.post(() -> {
            act.tvLog.append(text);
            act.svLog.post(() -> act.svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    // 打印构建版本，用于确认设备上运行的是哪一次构建的 APK
    static void logBuildVersion(MainActivity act) {
        try {
            android.content.pm.PackageManager pm = act.getPackageManager();
            String vName = pm.getPackageInfo(act.getPackageName(), 0).versionName;
            int vCode = pm.getPackageInfo(act.getPackageName(), 0).versionCode;
            act.log("v" + vName + " (" + vCode + ") act.targetSdk=" + act.targetSdk()
                    + " API=" + android.os.Build.VERSION.SDK_INT);
        } catch (Exception e) {
            act.log("v?");
        }
    }
}
