package com.example.vehiclespeed;

import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v3.48 关于页 → v3.51 改为 App 内导航页（pageAbout/llAbout，零对话框零闪退）：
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
    /** v3.62：官方交流群（哪吒开源交流群；docs/qq-group.jpg 与 README 同源） */
    public static final String QQ_GROUP = "1073716388";

    private AboutPage() {
    }

    /**
     * v3.50：关于改为 App 内导航页（不再用 AlertDialog）。
     * v3.51 修复闪退：之前用 box.addView(view, dp值) 当「间距」——实际上
     * addView(View, int) 的 int 是插入位置索引，越界即 IndexOutOfBoundsException
     * （v3.48~v3.50 一直闪退的真正原因）。现在统一用带 topMargin 的 LayoutParams。
     */
    public static void render(final MainActivity act) {
        LinearLayout box = (LinearLayout) act.findViewById(R.id.llAbout);
        if (box == null) {
            return;
        }
        box.removeAllViews();
        try {
            build(act, box);
        } catch (Throwable t) {
            // 防御：任何渲染异常都不允许带崩 App（页面降级为基础信息）
            box.removeAllViews();
            box.addView(label(act, "车控工作台 CarWorkbench", 20, true, 0xFF26A6A6));
            box.addView(label(act, AUTHOR + "　" + CONTACT, 14, false, 0));
            box.addView(label(act, "官方仓库: " + REPO, 13, false, 0xFF4A9ED6));
            box.addView(label(act, "（页面渲染异常: " + t.getMessage() + "）", 12, false,
                    0xFFD1522E));
        }
    }

    private static void build(final MainActivity act, LinearLayout box) {
        final android.content.Context c = act;
        int pad = dp(c, 20);
        box.setPadding(pad, pad, pad, pad);

        // ---- 标题区 ----
        box.addView(label(c, "车控工作台 CarWorkbench", 20, true, 0xFF26A6A6));
        box.addView(label(c, versionLine(c), 13, false, 0), spacing(c, 4));

        // ---- 签名防伪徽章 ----
        String sig = sigSha256(c);
        boolean official = OFFICIAL_SIG_SHA256.equals(sig);
        box.addView(label(c, official
                        ? "✓ 官方签名版（作者信息可信）"
                        : "⚠ 非官方编译版：签名与官方不符，作者信息可能已被篡改，请从官方仓库获取",
                13, true, official ? 0xFF2E9E5B : 0xFFD1522E), spacing(c, 10));

        // ---- 作者与官方渠道 ----
        addSep(c, box);
        box.addView(label(c, "作者 / 联系", 15, true, 0xFF26A6A6), spacing(c, 8));
        box.addView(label(c, AUTHOR + "　" + CONTACT, 14, false, 0));
        TextView repo = label(c, "官方开源仓库（唯一发布渠道 · 永久免费）\n" + REPO,
                14, false, 0xFF4A9ED6);
        repo.setOnClickListener(v -> openRepo(c));
        box.addView(repo, spacing(c, 4));

        // ---- 官方交流群（v3.62：QQ 群号点击复制 + 扫码入群） ----
        addSep(c, box);
        box.addView(label(c, "官方交流群（哪吒开源交流群）", 15, true, 0xFF26A6A6), spacing(c, 8));
        TextView grp = label(c, "QQ 群： " + QQ_GROUP + "（点按复制群号）", 14, false, 0xFF4A9ED6);
        grp.setOnClickListener(v -> copyGroup(c));
        box.addView(grp, spacing(c, 2));
        try {
            android.widget.ImageView ivG = new android.widget.ImageView(c);
            ivG.setImageResource(R.drawable.qq_group);
            ivG.setAdjustViewBounds(true);
            ivG.setMaxWidth(dp(c, 220));
            box.addView(ivG, spacing(c, 6));
            box.addView(label(c, "QQ 扫一扫 · 加入交流群", 12, false, 0), spacing(c, 2));
        } catch (Throwable ignore) {
            box.addView(label(c, "群二维码资源缺失（此为社区编译包的特征之一）", 12, false,
                    0xFFD1522E));
        }

        // ---- 反倒卖声明 ----
        addSep(c, box);
        box.addView(label(c, "⚠ 反倒卖声明", 15, true, 0xFFD1522E), spacing(c, 8));
        box.addView(label(c, "如果你是花钱买来的，你被骗了——本应用永久免费开源。\n"
                + "任何修改/再分发必须依据 GPL-3.0 保留原作者署名并同样开源；"
                + "闭源售卖即侵权。发现倒卖请到官方仓库举报。", 13, false, 0), spacing(c, 4));

        // ---- 打赏 ----
        addSep(c, box);
        box.addView(label(c, "☕ 请作者喝杯奶茶（自愿，不影响任何功能）", 15, true,
                0xFF26A6A6), spacing(c, 8));
        try {
            android.widget.ImageView iv = new android.widget.ImageView(c);
            iv.setImageResource(R.drawable.donate_wechat);
            iv.setAdjustViewBounds(true);
            iv.setMaxWidth(dp(c, 260));
            box.addView(iv, spacing(c, 6));
            box.addView(label(c, "微信扫码 · 谢谢支持 ♡", 12, false, 0), spacing(c, 2));
        } catch (Throwable ignore) {
            box.addView(label(c, "打赏码资源缺失（此为社区编译包的特征之一）", 12, false,
                    0xFFD1522E));
        }

        // ---- 许可证 ----
        addSep(c, box);
        box.addView(label(c, "本应用基于 GPL-3.0 开源，源码见官方仓库。", 12, false, 0),
                spacing(c, 6));

        // ---- 软件更新（v3.52：清单多源兜底 / 镜像下载 / sha256 校验 / 引擎静默安装） ----
        addSep(c, box);
        box.addView(label(c, "软件更新", 15, true, 0xFF26A6A6), spacing(c, 8));
        tvUpdState = label(c, UpdateChecker.statusText(), 13, false, 0xFF667788);
        box.addView(tvUpdState, spacing(c, 2));
        LinearLayout uRow = new LinearLayout(c);
        uRow.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.Button bChk = new android.widget.Button(c);
        bChk.setText("检查更新");
        bChk.setOnClickListener(v -> UpdateChecker.check(c));
        uRow.addView(bChk);
        final android.widget.TextView bSrc = new android.widget.TextView(c);
        bSrc.setText("更新源: " + UpdateChecker.srcLabel(c));
        bSrc.setTextSize(13);
        bSrc.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        bSrc.setGravity(android.view.Gravity.CENTER_VERTICAL);
        bSrc.setOnClickListener(v -> {
            UpdateChecker.cycleSrc(act, bSrc);
            bSrc.setText("更新源: " + UpdateChecker.srcLabel(act));
        });
        uRow.addView(bSrc);
        box.addView(uRow, spacing(c, 4));
        UpdateChecker.uiHook = AboutPage::refreshUpdateUi;
        refreshUpdateUi();
    }

    /** 更新状态行刷新（UpdateChecker 回调，ui 线程） */
    private static void refreshUpdateUi() {
        TextView tv = tvUpdState;
        if (tv == null) {
            return;
        }
        try {
            tv.setText(UpdateChecker.statusText());
            int st = UpdateChecker.state;
            boolean clickable = st == UpdateChecker.ST_AVAILABLE;
            tv.setOnClickListener(clickable
                    ? v -> {
                        MainActivity a = AppCore.liveActivity() instanceof MainActivity
                                ? (MainActivity) AppCore.liveActivity() : null;
                        if (a != null) {
                            UpdateChecker.downloadAndInstall(a);
                        }
                    } : null);
            tv.setTextColor(clickable ? 0xFF4A9ED6
                    : (st == UpdateChecker.ST_ERROR ? 0xFFD1522E : 0xFF667788));
        } catch (Throwable ignore) {
        }
    }

    private static TextView tvUpdState;

    /** 垂直间距（v3.51：正确做法——topMargin，替代误用的 addView 索引参数） */
    private static LinearLayout.LayoutParams spacing(android.content.Context c, int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, dp);
        return lp;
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
                    c.getPackageName(),
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            android.content.pm.SigningInfo si = pi.signingInfo;
            if (si == null) {
                return null;
            }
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

    /** v3.62：复制 QQ 群号到剪贴板（扫码不便时直接搜群号） */
    private static void copyGroup(android.content.Context c) {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) c.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(
                        android.content.ClipData.newPlainText("qq_group", QQ_GROUP));
                AppCore.toast("QQ 群号已复制：" + QQ_GROUP);
            }
        } catch (Throwable t) {
            AppCore.toast("复制失败，群号：" + QQ_GROUP);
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
