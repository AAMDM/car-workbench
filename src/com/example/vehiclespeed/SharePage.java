package com.example.vehiclespeed;

import android.content.Context;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * v2.90 互传页（自 MainActivity 机械迁出，逻辑零改动）。
 */
public final class SharePage {

    private SharePage() {
    }

// ---- 互传页（v2.54：局域网 HTTP + 二维码，手机浏览器访问车机文件） ----
    static Button btnShareToggle;
    static Button btnShareWallpaper;
    static ImageView ivShareQr;
    static TextView tvShareUrl, tvShareStatus, tvShareTextHead;
    static android.view.View svShareTexts;
    static android.widget.LinearLayout llShareTexts;
    static FileShareServer shareServer;
    static java.util.List<String> shareTexts = new ArrayList<>();

    /** v2.54：互传页初始化 */
    static void initShare(MainActivity act) {
        act.navShare = (TextView) act.findViewById(R.id.navShare);
        act.pageShare = act.findViewById(R.id.pageShare);
        btnShareToggle = (Button) act.findViewById(R.id.btnShareToggle);
        btnShareWallpaper = (Button) act.findViewById(R.id.btnShareWallpaper);
        ivShareQr = (ImageView) act.findViewById(R.id.ivShareQr);
        tvShareUrl = (TextView) act.findViewById(R.id.tvShareUrl);
        tvShareStatus = (TextView) act.findViewById(R.id.tvShareStatus);
        tvShareTextHead = (TextView) act.findViewById(R.id.tvShareTextHead);
        svShareTexts = act.findViewById(R.id.svShareTexts);
        llShareTexts = (android.widget.LinearLayout) act.findViewById(R.id.llShareTexts);
        act.navShare.setOnClickListener(v -> act.showPage("share"));
        btnShareToggle.setOnClickListener(v -> toggleShare(act));
        btnShareWallpaper.setOnClickListener(v -> shareWallpaper(act));
        loadShareTexts(act);
    }

    /** v2.56：持久化最近 5 条收到的文本 */
    static void loadShareTexts(MainActivity act) {
        shareTexts.clear();
        try {
            org.json.JSONArray a = new org.json.JSONArray(act.getSharedPreferences(
                    "share", android.content.Context.MODE_PRIVATE).getString("texts", "[]"));
            for (int i = 0; i < a.length(); i++) {
                shareTexts.add(a.getString(i));
            }
        } catch (Exception ignore) {
        }
        renderShareTexts(act);
    }

    static void saveShareTexts(MainActivity act) {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (String t : shareTexts) {
                a.put(t);
            }
            act.getSharedPreferences("share", android.content.Context.MODE_PRIVATE).edit()
                    .putString("texts", a.toString()).apply();
        } catch (Exception ignore) {
        }
    }

    /** FileShareServer.TextSink：server 线程回调 → 存列表 + 前台时自动进剪贴板 */
    static void receiveText(MainActivity act, String text) {
        shareTexts.add(0, text);
        while (shareTexts.size() > 5) {
            shareTexts.remove(shareTexts.size() - 1);
        }
        saveShareTexts(act);
        act.ui.post(() -> {
            renderShareTexts(act);
            // v2.94：后台可写——无焦点时 copyShareText 内部走瞬时焦点悬浮窗
            copyShareText(act, text); // v2.95：复制结果一条 toast 搞定，不再叠加「收到文本」
        });
    }

    static android.view.WindowManager clipWm;
    static android.view.View clipFocusView;

    /** v2.94：剪贴板写入（Android 10+ 仅焦点应用/默认输入法可写）。
     *  有焦点直写；后台（手机互传文本过来时 App 不在前台）自动创建
     *  1px 可聚焦悬浮窗抢焦点 → 延时写入 → 立即移除，全程 <300ms。 */
    static void copyShareText(MainActivity act, String text) {
        if (act.hasWindowFocus()) {
            writeClip(act, text, true);
            return;
        }
        try {
            if (clipWm == null) {
                clipWm = (android.view.WindowManager) act.getSystemService(Context.WINDOW_SERVICE);
            }
            if (!android.provider.Settings.canDrawOverlays(act)) {
                act.toast("无悬浮窗权限：回车机界面后点文本条目即可复制");
                return;
            }
            final android.view.View fv = new android.view.View(act);
            android.view.WindowManager.LayoutParams lp =
                    new android.view.WindowManager.LayoutParams(
                            1, 1,
                            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            0, // 注意：不加 FLAG_NOT_FOCUSABLE —— 可聚焦是本 hack 的关键
                            android.graphics.PixelFormat.TRANSLUCENT);
            clipFocusView = fv;
            clipWm.addView(fv, lp);
            // 焦点派发是异步的：给 WMS 一小段时间把焦点落到悬浮窗上
            fv.postDelayed(() -> {
                try {
                    writeClip(act, text, false);
                } finally {
                    try {
                        clipWm.removeView(fv);
                    } catch (Throwable ignore) {
                    }
                    if (clipFocusView == fv) {
                        clipFocusView = null;
                    }
                }
            }, 150);
        } catch (Throwable t) {
            act.toast("剪贴板写入失败: " + t.getMessage());
        }
    }

    static void writeClip(MainActivity act, String text, boolean foreground) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("share", text));
            act.toast(foreground ? "已复制" : "已复制（后台）");
        } catch (Throwable t) {
            act.toast("剪贴板写入失败: " + t.getMessage());
        }
    }

    static void renderShareTexts(MainActivity act) {
        llShareTexts.removeAllViews();
        boolean empty = shareTexts.isEmpty();
        tvShareTextHead.setVisibility(empty ? View.GONE : View.VISIBLE);
        svShareTexts.setVisibility(empty ? View.GONE : View.VISIBLE);
        for (String t : shareTexts) {
            android.widget.LinearLayout row = new android.widget.LinearLayout(act);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setPadding(0, 8, 0, 8);
            TextView tv = new TextView(act);
            tv.setText(t.length() > 120 ? t.substring(0, 120) + "…" : t);
            tv.setTextSize(13);
            tv.setTextColor(0xFFDDDDDD);
            android.widget.LinearLayout.LayoutParams lp =
                    new android.widget.LinearLayout.LayoutParams(0,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(tv, lp);
            Button cp = new Button(act);
            cp.setText("复制");
            cp.setTextSize(11);
            cp.setPadding(12, 4, 12, 4);
            row.addView(cp);
            cp.setOnClickListener(v -> copyShareText(act, t));
            llShareTexts.addView(row);
        }
    }

    /** v3.145：互传壁纸——确保互传已开启，引导手机在互传页「上传壁纸」区选图，
     *  图片存入车机 /sdcard/Download/Bizhi（目录自动新建，重名自动加序号）。 */
    static void shareWallpaper(MainActivity act) {
        if (shareServer == null || !shareServer.isRunning()) {
            toggleShare(act);
        }
        if (shareServer == null || !shareServer.isRunning()) {
            return; // 启动失败：toggleShare 内部已 toast
        }
        act.toast("手机扫码后点页面「上传壁纸」→ 存入车机 Download/Bizhi（重名自动加序号）");
        act.log("壁纸互传：手机上传落盘 " + WallpaperUpload.DIR);
    }

    /** v2.87 互传授权根定案（用户定案）：去掉动态 U 盘根与哨兵历史根，
     *  固定 3 个 = 内置存储 + U盘 usb1/Android/Sentry + 根目录（全盘浏览） */
    static String[] shareRoots() {
        return new String[]{"/sdcard", "/storage/usb1/Android/Sentry", "/"};
    }

    static void toggleShare(MainActivity act) {
        if (shareServer != null && shareServer.isRunning()) {
            shareServer.stop();
            shareServer = null;
            btnShareToggle.setText("开启互传");
            ivShareQr.setVisibility(View.GONE);
            tvShareUrl.setVisibility(View.GONE);
            tvShareStatus.setText("未开启");
            act.log("互传已关闭");
            return;
        }
        String ip = null;
        java.util.List<String[]> ips = detectShareIps();
        if (ips.isEmpty()) {
            act.toast("未检测到局域网 IP，请确认车机已连上热点/Wi-Fi");
            return;
        }
        ip = ips.get(0)[0];
        // v2.58：token 持久化——首次随机生成后永久复用，手机浏览器历史/书签长期有效
        String token = act.getSharedPreferences("share", android.content.Context.MODE_PRIVATE).getString("token", null);
        if (token == null || token.isEmpty()) {
            token = Long.toHexString(java.util.UUID.randomUUID().getLeastSignificantBits())
                    + Long.toHexString(java.util.UUID.randomUUID().getLeastSignificantBits());
            act.getSharedPreferences("share", android.content.Context.MODE_PRIVATE).edit()
                    .putString("token", token).apply();
        }
        String[] roots = shareRoots();
        shareServer = new FileShareServer(token, roots,
                new FileShareServer.Fs() {
                    @Override
                    public String fsFind(String rootsJson, int maxDepth, String extsJson) {
                        IVehicleBridge b = act.bridge;
                        if (b == null) {
                            return "{\"error\":\"引擎未连接\"}";
                        }
                        try {
                            return b.fsFind(rootsJson, maxDepth, extsJson);
                        } catch (Exception e) {
                            return "{\"error\":\"" + e.getMessage() + "\"}";
                        }
                    }

                    @Override
                    public String fsRm(String path, String rootsJson) {
                        IVehicleBridge b = act.bridge;
                        if (b == null) {
                            return "{\"error\":\"引擎未连接\"}";
                        }
                        try {
                            return b.fsRm(path, rootsJson);
                        } catch (Exception e) {
                            return "{\"error\":\"" + e.getMessage() + "\"}";
                        }
                    }

                    @Override
                    public String shell(String cmd) {
                        return act.execAdbOrEngine(cmd); // 双通道：引擎优先，adb 回退
                    }
                }, text -> receiveText(act, text), null);
        if (!shareServer.start()) {
            act.toast("互传服务启动失败: " + shareServer.getLastError());
            shareServer = null;
            return;
        }
        String url = "http://" + ip + ":" + FileShareServer.port() + "/" + token + "/";
        android.graphics.Bitmap qr = makeQr(act, url);
        if (qr != null) {
            ivShareQr.setImageBitmap(qr);
            ivShareQr.setVisibility(View.VISIBLE);
        }
        tvShareUrl.setText(url + shareAltUrls(ips, token));
        tvShareUrl.setVisibility(View.VISIBLE);
        tvShareStatus.setText("已开启 · 手机连同一 Wi-Fi 扫码访问");
        btnShareToggle.setText("关闭互传");
        act.log("互传已开启: " + url + "（授权根 " + roots.length + " 处）");
    }

    /** v2.65：互传候选 IP——默认路由接口优先（「真正联网的口」，手机热点场景的关键判据），
     *  其余接口按名打分排后；排除模组(rmnet/ccmni)/虚拟口。返回 {ip, iface, score} 列表 */
    static java.util.List<String[]> detectShareIps() {
        java.util.List<String[]> out = new ArrayList<>();
        java.util.Set<String> defIface = new java.util.HashSet<>();
        int bestMetric = Integer.MAX_VALUE;
        String best = null;
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.FileReader("/proc/net/route"));
            String l;
            while ((l = br.readLine()) != null) {
                String[] f = l.trim().split("\\s+");
                if (f.length >= 8 && "00000000".equals(f[1])) {
                    try {
                        int metric = Integer.parseInt(f[6]);
                        if (metric < bestMetric) {
                            bestMetric = metric;
                            best = f[0];
                        }
                    } catch (Exception ignore) {
                    }
                }
            }
            br.close();
        } catch (Throwable ignore) {
        }
        if (best != null) {
            defIface.add(best);
        }
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                String name = ni.getName().toLowerCase();
                if (name.contains("rmnet") || name.contains("ccmni")
                        || name.contains("dummy") || name.contains("tun")
                        || name.startsWith("lo")) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (!a.isSiteLocalAddress() || a.getHostAddress().indexOf(':') >= 0) {
                        continue;
                    }
                    int score = 0;
                    if (defIface.contains(name)) {
                        score += 10; // 默认路由 = 真正联网的口（手机热点场景的关键）
                    }
                    if (name.contains("sta")) {
                        score += 3;
                    }
                    if (name.contains("wlan")) {
                        score += 2;
                    }
                    if (name.contains("eth")) {
                        score += 1;
                    }
                    out.add(new String[]{a.getHostAddress(), name, String.valueOf(score)});
                }
            }
        } catch (Throwable ignore) {
        }
        out.sort((x, y) -> Integer.compare(Integer.parseInt(y[2]), Integer.parseInt(x[2])));
        return out;
    }

    /** v2.65：备选 URL 文本（主 IP 扫不出来时手动输） */
    static String shareAltUrls(java.util.List<String[]> ips, String token) {
        if (ips.size() <= 1) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < ips.size(); i++) {
            sb.append("\n备选: http://").append(ips.get(i)[0]).append(':')
                    .append(FileShareServer.port()).append('/').append(token)
                    .append("/（").append(ips.get(i)[1]).append("）");
        }
        return sb.toString();
    }

    /** zxing 生成二维码 Bitmap */
    static android.graphics.Bitmap makeQr(MainActivity act, String text) {
        try {
            java.util.Map<com.google.zxing.EncodeHintType, Object> hints =
                    new java.util.HashMap<>();
            hints.put(com.google.zxing.EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(com.google.zxing.EncodeHintType.MARGIN, 1);
            com.google.zxing.qrcode.QRCodeWriter w = new com.google.zxing.qrcode.QRCodeWriter();
            com.google.zxing.common.BitMatrix m =
                    w.encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 520, 520, hints);
            android.graphics.Bitmap bmp = android.graphics.Bitmap
                    .createBitmap(m.getWidth(), m.getHeight(),
                            android.graphics.Bitmap.Config.RGB_565);
            for (int x = 0; x < m.getWidth(); x++) {
                for (int y = 0; y < m.getHeight(); y++) {
                    bmp.setPixel(x, y, m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF);
                }
            }
            return bmp;
        } catch (Throwable t) {
            act.log("二维码生成失败: " + t.getMessage());
            return null;
        }
    }

    /** onDestroy：停互传服务（幂等） */
    static void stopServer() {
        if (shareServer != null) {
            shareServer.stop();
            shareServer = null;
        }
    }
}
