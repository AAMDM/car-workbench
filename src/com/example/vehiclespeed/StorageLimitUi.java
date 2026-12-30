package com.example.vehiclespeed;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;

/**
 * v3.144：哨兵/行车记录仪独立存储上限设置入口。
 * 0=不设目录上限（仅按可用空间红线）；非零夹到 100~65536 MB。
 */
public final class StorageLimitUi {

    private StorageLimitUi() {
    }

    public static void bindSentry(MainActivity act) {
        bind(act, (Button) act.findViewById(R.id.btnSentryLimit), true);
    }

    public static void bindDashcam(MainActivity act) {
        bind(act, (Button) act.findViewById(R.id.btnDcLimit), false);
    }

    private static void bind(MainActivity act, Button b, boolean sentry) {
        if (b == null) {
            return;
        }
        refresh(act, b, sentry);
        b.setOnClickListener(v -> showDialog(act, b, sentry));
    }

    private static void refresh(Context c, Button b, boolean sentry) {
        int mb = sentry ? SentryPrefs.sentryLimitMb(c) : SentryPrefs.dashcamLimitMb(c);
        b.setText((sentry ? "哨兵上限 " : "记录仪上限 ")
                + (mb <= 0 ? "不限(按空间)" : mb + "MB") + " · 满自动删旧");
    }

    private static void showDialog(Context c, Button b, boolean sentry) {
        EditText et = new EditText(c);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(sentry
                ? SentryPrefs.sentryLimitMb(c) : SentryPrefs.dashcamLimitMb(c)));
        new AlertDialog.Builder(c)
                .setTitle(sentry ? "哨兵录像存储上限" : "行车记录仪存储上限")
                .setMessage("单位 MB；0=不设目录上限（仅按可用空间红线），"
                        + "其余夹到 100~65536。超限自动按时间从旧到新删除录像段。")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        int mb = Integer.parseInt(et.getText().toString().trim());
                        if (sentry) {
                            SentryPrefs.setSentryLimitMb(c, mb);
                        } else {
                            SentryPrefs.setDashcamLimitMb(c, mb);
                        }
                        refresh(c, b, sentry);
                    } catch (NumberFormatException ignored) {
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
