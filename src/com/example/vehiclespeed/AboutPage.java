package com.example.vehiclespeed;

import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v3.48 关于页（对话框形态，零布局 XML）：
 * 作者信息 / 官方渠道 / 签名防伪徽章 / 打赏码 / GPL 声明。
 *
 * 防篡改设计（防「改掉作者信息再分发」）：
 *  - 作者与官方渠道常量集中在本文件，任何修改都必须重编译 APK；
 *  - 重编译必须重签名 → 签名证书指纹必然变化 → 签名徽章自动显示「非官方编译版」，
 *    并提示「作者信息可能已被篡改」——改包者无法在不暴露篡改的前提下改掉出处；
 *  - GPL-3.0（见 LICENSE/NOTICE）法律层面要求保留版权声明，删除即侵权。
 */
public final class AboutPage {

    /** 官方签名证书 SHA-256（debug.keystore 导出 = apksigner print-certs = 运行时 Signature 摘要） */
    private static final String OFFICIAL_SIG_SHA256 =
            "f3f4f450b750aa2214a0d4eb1d321d59a51f717b7fcd3daf0e2c0f690f3b7f09";

    /** 作者信息（单一出处，NOTICE.txt / README.md 与此保持一致） */
    public static final String AUTHOR = "AAMDM (Awang)";
    public static final String CONTACT = "QQ 341078694";
    public static final String REPO = "https://github.com/AAMDM/car-workbench";

    private AboutPage() {
    }

    public static void show(final android.content.Context c0) {
        // v3.49：对话框必须挂在 Activity 上——悬浮球传入的是应用级 Context（无窗口
        // 令牌），直接弹 AlertDialog 会 BadTokenException 闪退；无存活 Activity 时提示
        android.content.Context c = c0;
        if (!(c instanceof android.app.Activity)) {
            android.app.Activity a = AppCore.liveActivity();
            if (a == null || a.isFinishing() || a.isDestroyed()) {
                AppCore.toast("请先打开车控工作台，再查看「关于」");
                return;
            }
            c = a;
        }
        final android.content.Context ctx = c; // lambda 捕获需 effectively final
        android.widget.ScrollView scroll = new android.widget.ScrollView(c);
        scroll.setFillViewport(true);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(c, 20);
        box.setPadding(pad, pad, pad, pad);
        scroll.addView(box);

        // ---- 标题区 ----
        box.addView(label(c, "车控工作台 CarWorkbench", 20, true, 0xFF26A6A6));
        box.addView(label(c, versionLine(c), 13, false, 0), dp(c, 4));

        // ---- 签名防伪徽章 ----
        String sig = sigSha256(c);
        boolean official = OFFICIAL_SIG_SHA256.equals(sig);
        TextView badge = label(c, official
                        ? "✓ 官方签名版（作者信息可信）"
                        : "⚠ 非官方编译版：签名与官方不符，作者信息可能已被篡改，请从官方仓库获取",
                13, true, official ? 0xFF2E9E5B : 0xFFD1522E);
        box.addView(badge, dp(c, 10));

        // ---- 作者与官方渠道 ----
        addSep(c, box);
        box.addView(label(c, "作者 / 联系", 15, true, 0xFF26A6A6), dp(c, 8));
        box.addView(label(c, AUTHOR + "　" + CONTACT, 14, false, 0));
        TextView repo = label(c, "官方开源仓库（唯一发布渠道 · 永久免费）\n" + REPO, 14, false, 0xFF4A9ED6);
        repo.setOnClickListener(v -> openRepo(ctx));
        box.addView(repo, dp(c, 4));

        // ---- 反倒卖声明 ----
        addSep(c, box);
        box.addView(label(c, "⚠ 反倒卖声明", 15, true, 0xFFD1522E), dp(c, 8));
        box.addView(label(c, "如果你是花钱买来的，你被骗了——本应用永久免费开源。\n"
                + "任何修改/再分发必须依据 GPL-3.0 保留原作者署名并同样开源；"
                + "闭源售卖即侵权。发现倒卖请到官方仓库举报。", 13, false, 0), dp(c, 4));

        // ---- 打赏 ----
        addSep(c, box);
        box.addView(label(c, "☕ 请作者喝杯奶茶（自愿，不影响任何功能）", 15, true, 0xFF26A6A6), dp(c, 8));
        try {
            android.widget.ImageView iv = new android.widget.ImageView(c);
            iv.setImageResource(R.drawable.donate_wechat);
            iv.setAdjustViewBounds(true);
            iv.setMaxWidth(dp(c, 260));
            box.addView(iv, dp(c, 6));
            box.addView(label(c, "微信扫码 · 谢谢支持 ♡", 12, false, 0), dp(c, 2));
        } catch (Throwable ignore) {
            box.addView(label(c, "打赏码资源缺失（此为社区编译包的特征之一）", 12, false, 0xFFD1522E));
        }

        // ---- 许可证 ----
        addSep(c, box);
        box.addView(label(c, "本应用基于 GPL-3.0 开源，源码见官方仓库。", 12, false, 0), dp(c, 6));

        new android.app.AlertDialog.Builder(c)
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
    }

    private static String versionLine(android.content.Context c) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0);
            return "版本 " + pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "版本未知";
        }
    }

    /** 当前安装包签名证书 SHA-256（与 apksigner print-certs 同源）。失败返回 null。 */
    private static String sigSha256(android.content.Context c) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(
                    c.getPackageName(), android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            android.content.pm.SigningInfo si = pi.signingInfo;
            android.content.pm.Signature[] sigs = si.hasMultipleSigners()
                    ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
            if (sigs == null || sigs.length == 0) {
                return null;
            }
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(sigs[0].toByteArray())) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void openRepo(android.content.Context c) {
        try {
            c.startActivity(android.content.Intent.createChooser(
                    new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(REPO)), "打开官方仓库"));
        } catch (Throwable t) {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) c.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("repo", REPO));
                AppCore.toast("无可用浏览器，仓库地址已复制到剪贴板");
            }
        }
    }

    private static TextView label(android.content.Context c, String s, int sp,
                                  boolean bold, int color) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setLineSpacing(0, 1.15f);
        if (bold) {
            tv.getPaint().setFakeBoldText(true);
        }
        if (color != 0) {
            tv.setTextColor(color);
        }
        return tv;
    }

    private static void addSep(android.content.Context c, LinearLayout box) {
        android.view.View sep = new android.view.View(c);
        sep.setBackgroundColor(0x1F888888);
        box.addView(sep, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 1)));
    }

    private static int dp(android.content.Context c, int v) {
        return (int) (c.getResources().getDisplayMetrics().density * v);
    }
}
