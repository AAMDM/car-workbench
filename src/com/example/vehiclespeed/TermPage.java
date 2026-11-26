package com.example.vehiclespeed;

import android.view.View;
import java.io.File;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/**
 * v2.90 终端页（自 MainActivity 机械迁出，逻辑零改动）。
 */
public final class TermPage {

    private TermPage() {
    }

// ---- 终端页（v2.53：引擎 root 执行命令，免 adb） ----
    static EditText etTermCmd;
    static Button btnTermRun, btnTermExport;
    static TextView tvTermOut;
    static android.widget.LinearLayout llTermQuick;

    /** v2.53：终端页初始化（快捷命令条 + 导出 + 执行；v2.57 去掉长按历史） */
    static void initTerminal(MainActivity act) {
        act.navTerm = (TextView) act.findViewById(R.id.navTerm);
        act.pageTerm = act.findViewById(R.id.pageTerm);
        etTermCmd = (EditText) act.findViewById(R.id.etTermCmd);
        btnTermRun = (Button) act.findViewById(R.id.btnTermRun);
        btnTermExport = (Button) act.findViewById(R.id.btnTermExport);
        tvTermOut = (TextView) act.findViewById(R.id.tvTermOut);
        llTermQuick = (android.widget.LinearLayout) act.findViewById(R.id.llTermQuick);
        act.navTerm.setOnClickListener(v -> act.showPage("term"));
        btnTermRun.setOnClickListener(v -> runTermCmd(act));
        btnTermExport.setOnClickListener(v -> exportTerm(act));
        etTermCmd.setOnEditorActionListener((v, actionId, ev) -> {
            runTermCmd(act);
            return true;
        });
        addQuickBtn(act, "getprop", "getprop");
        addQuickBtn(act, "版本", "getprop ro.build.version.release");
        addQuickBtn(act, "内存", "cat /proc/meminfo | head -3");
        addQuickBtn(act, "传感器", "dumpsys sensorservice | head -40");
        addQuickBtn(act, "相机", "dumpsys media.camera | head -40");
        addQuickBtn(act, "本进程", "ps -A | grep vehicle");
        addQuickBtn(act, "Sentry目录", "ls -la $(dumpsys storage | grep -o '/storage/usb[0-9]*' | head -1)/Sentry 2>/dev/null | head");
        addQuickBtn(act, "杀后台", "am kill-all"); // v2.87
        // v3.43：双通知排查——列出本包全部通知的 key（user/uid/tag/id），定位第二条真身
        addQuickBtn(act, "通知诊断",
                "dumpsys notification | grep -B3 -A8 vehiclespeed | head -120");
        // v3.39：一键权限——电池优化白名单/后台运行/悬浮窗/存储/相机（引擎执行，
        // 结果逐条落在下方输出区；特殊权限须走 appops，pm grant 只授运行时权限）
        String pkg = act.getPackageName();
        addQuickBtn(act, "一键权限",
                "pkg=" + pkg + "; echo '== 一键权限 开始 ==' "
                + "; cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow"
                + "; cmd appops set $pkg RUN_IN_BACKGROUND allow"
                + "; dumpsys deviceidle whitelist +$pkg"
                + "; cmd appops set $pkg SYSTEM_ALERT_WINDOW allow"
                + "; cmd appops set $pkg WRITE_SETTINGS allow"
                + "; cmd appops set $pkg MANAGE_EXTERNAL_STORAGE allow"
                + "; pm grant $pkg android.permission.CAMERA"
                + "; echo '== 完成：逐条检查上方输出，无 Error 即生效 =='");
    }

    static void addQuickBtn(MainActivity act, String label, String cmd) {
        Button b = new Button(act);
        b.setText(label);
        b.setTextSize(11);
        b.setPadding(12, 4, 12, 4);
        llTermQuick.addView(b);
        b.setOnClickListener(v -> {
            etTermCmd.setText(cmd);
            runTermCmd(act);
        });
    }

    /** v2.57：终端输出导出到 /storage/emulated/0/Download（互传页可直接下载） */
    static void exportTerm(MainActivity act) {
        String text = tvTermOut.getText().toString();
        if (text.trim().isEmpty()) {
            act.toast("没有可导出的内容");
            return;
        }
        act.executor.execute(() -> {
            try {
                File dir = new File("/storage/emulated/0/Download");
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                String name = "term_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                        java.util.Locale.US).format(new java.util.Date()) + ".txt";
                File f = new File(dir, name);
                java.io.FileWriter fw = new java.io.FileWriter(f);
                fw.write(text);
                fw.close();
                act.ui.post(() -> act.toast("已导出: " + f.getAbsolutePath()));
                act.log("终端导出: " + f.getAbsolutePath());
            } catch (Throwable t) {
                act.ui.post(() -> act.toast("导出失败: " + t.getMessage()));
            }
        });
    }

    static void runTermCmd(MainActivity act) {
        String cmd = etTermCmd.getText().toString().trim();
        if (cmd.isEmpty()) {
            return;
        }
        tvTermOut.append("\n$ " + cmd + "  （执行中…）");
        act.executor.execute(() -> {
            long t0 = android.os.SystemClock.uptimeMillis();
            String out = act.execAdbOrEngine(cmd);
            long ms = android.os.SystemClock.uptimeMillis() - t0;
            final String fOut = out == null ? "(命令失败)" : out;
            act.ui.post(() -> {
                String cur = tvTermOut.getText().toString();
                int i = cur.lastIndexOf("（执行中…）");
                if (i >= 0) {
                    cur = cur.substring(0, i);
                }
                tvTermOut.setText(cur + fOut + (fOut.endsWith("\n") ? "" : "\n")
                        + "(" + ms + "ms)\n");
            });
        });
    }
}
