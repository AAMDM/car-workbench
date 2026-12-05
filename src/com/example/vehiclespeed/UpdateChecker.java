package com.example.vehiclespeed;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * v3.52 在线更新（About 页调用）：
 *  - v3.107 更新源迁移 Gitee（国内直连秒回）：首选广场仓库 releases/update.json，
 *    jsdelivr → ghproxy → GitHub raw 三连降为兜底（老链路对老版本仍有效）；
 *  - APK 下载支持镜像前缀（直链套 ghproxy/ghfast/自定义），sha256 校验后落盘；
 *    v3.107 起 update.json 的 apk 字段直接填 Gitee 直链，下载无需任何代理；
 *  - 安装走引擎 root shell `pm install -r`（静默、无弹窗），失败回传引擎回包；
 *    v3.107 安装成功后引擎自毁（pkill 守护进程）——pm install 只杀 App 进程，
 *    root app_process 引擎覆盖安装杀不掉，不清理则一直跑旧引擎代码；引擎死亡后
 *    看门狗自动用新 APK 拉新（App 活着）或用户点开 App 时拉新（App 已被杀）。
 *
 * 与引擎/哨兵/录制零耦合：只借用 AppCore 线程池与引擎 shell 通道。
 */
public final class UpdateChecker {

    // ---- 更新源状态 ----
    public static final int SRC_AUTO = 0;   // 自动：多源依次尝试
    public static final int SRC_DIRECT = 1; // 直连
    public static final int SRC_GHPROXY = 2;
    public static final int SRC_GHFAST = 3;
    public static final int SRC_CUSTOM = 4;
    public static final String[] SRC_NAMES = {"自动", "直连", "ghproxy.net", "ghfast.top", "自定义"};

    private static final String REPO_RAW =
            "https://raw.githubusercontent.com/AAMDM/car-workbench/main/update.json";
    private static final String JSDELIVR =
            "https://cdn.jsdelivr.net/gh/AAMDM/car-workbench@main/update.json";
    /** v3.107 首选源：Gitee 广场仓库（国内直连，匿名可读，raw 302 跳 CDN 已开跟随） */
    private static final String GITEE_RAW =
            "https://gitee.com/ma-dongmei520/workflow-plaza/raw/master/releases/update.json";
    private static final String P_GHPROXY = "https://ghproxy.net/";
    private static final String P_GHFAST = "https://ghfast.top/";

    // ---- 运行状态（About 页渲染用） ----
    public static final int ST_IDLE = 0;
    public static final int ST_CHECKING = 1;
    public static final int ST_UP_TO_DATE = 2;
    public static final int ST_AVAILABLE = 3;
    public static final int ST_DOWNLOADING = 4;
    public static final int ST_INSTALLING = 5;
    public static final int ST_DONE = 6;
    public static final int ST_ERROR = 7;

    public static volatile int state = ST_IDLE;
    public static volatile String status = "";
    public static volatile String newVersion = "";
    public static volatile String newChangelog = "";
    public static volatile long gotBytes, totalBytes;
    private static volatile boolean busy;
    private static volatile String apkUrl, apkSha;
    /** About 页注册的 UI 刷新钩子（ui 线程执行） */
    public static volatile Runnable uiHook;

    private UpdateChecker() {
    }

    // ================= 更新源设置 =================

    private static int src(android.content.Context c) {
        return c.getSharedPreferences("update", android.content.Context.MODE_PRIVATE)
                .getInt("src", SRC_AUTO);
    }

    public static String srcLabel(android.content.Context c) {
        return SRC_NAMES[src(c)];
    }

    /** 循环切换更新源；切到「自定义」时弹输入框（挂 Activity，安全）。返回新序号。 */
    public static int cycleSrc(final MainActivity act, final android.widget.TextView label) {
        int cur = src(act);
        int next = (cur + 1) % SRC_NAMES.length;
        setSrc(act, next);
        if (next == SRC_CUSTOM) {
            final android.widget.EditText et = new android.widget.EditText(act);
            et.setSingleLine(true);
            et.setHint("https://mirror.example.com/（尾部带 /）");
            et.setText(act.getSharedPreferences("update", android.content.Context.MODE_PRIVATE)
                    .getString("custom", ""));
            new android.app.AlertDialog.Builder(act)
                    .setTitle("自定义镜像前缀")
                    .setMessage("前缀会直接拼在 GitHub 直链前，例如：\nhttps://mirror.example.com/https://github.com/...")
                    .setView(et)
                    .setPositiveButton("保存", (d, w) -> {
                        act.getSharedPreferences("update", android.content.Context.MODE_PRIVATE)
                                .edit().putString("custom",
                                        et.getText().toString().trim()).apply();
                        if (label != null) {
                            label.setText("更新源: " + srcLabel(act));
                        }
                    })
                    .setNegativeButton("取消", (d, w) -> {
                        setSrc(act, SRC_AUTO); // 取消则回自动
                        if (label != null) {
                            label.setText("更新源: " + srcLabel(act));
                        }
                    })
                    .show();
        }
        return next;
    }

    private static void setSrc(android.content.Context c, int v) {
        c.getSharedPreferences("update", android.content.Context.MODE_PRIVATE)
                .edit().putInt("src", v).apply();
    }

    /** 版本清单候选 URL（按当前更新源排序，逐个尝试） */
    private static java.util.List<String> checkUrls(android.content.Context c) {
        java.util.List<String> l = new java.util.ArrayList<>();
        int s = src(c);
        String custom = c.getSharedPreferences("update", android.content.Context.MODE_PRIVATE)
                .getString("custom", "");
        switch (s) {
            case SRC_DIRECT:
                l.add(JSDELIVR);
                l.add(REPO_RAW);
                break;
            case SRC_GHPROXY:
                l.add(P_GHPROXY + REPO_RAW);
                l.add(JSDELIVR);
                break;
            case SRC_GHFAST:
                l.add(P_GHFAST + REPO_RAW);
                l.add(JSDELIVR);
                break;
            case SRC_CUSTOM:
                if (custom.length() > 0) {
                    l.add(custom + REPO_RAW);
                }
                l.add(JSDELIVR);
                break;
            default: // AUTO：Gitee 首选（国内直连），GitHub 三连降为兜底
                l.add(GITEE_RAW);
                l.add(JSDELIVR);
                l.add(P_GHPROXY + REPO_RAW);
                l.add(REPO_RAW);
        }
        return l;
    }

    /** APK 下载候选 URL（直链套镜像前缀，逐个尝试直到 sha256 通过） */
    private static java.util.List<String> dlUrls(android.content.Context c, String url) {
        java.util.List<String> l = new java.util.ArrayList<>();
        int s = src(c);
        String custom = c.getSharedPreferences("update", android.content.Context.MODE_PRIVATE)
                .getString("custom", "");
        switch (s) {
            case SRC_DIRECT:
                l.add(url);
                break;
            case SRC_GHPROXY:
                l.add(P_GHPROXY + url);
                l.add(url);
                break;
            case SRC_GHFAST:
                l.add(P_GHFAST + url);
                l.add(url);
                break;
            case SRC_CUSTOM:
                if (custom.length() > 0) {
                    l.add(custom + url);
                }
                l.add(url);
                break;
            default:
                l.add(url);
                l.add(P_GHPROXY + url);
                l.add(P_GHFAST + url);
        }
        return l;
    }

    // ================= 状态文案 =================

    public static String statusText() {
        switch (state) {
            case ST_CHECKING:
                return "检查中…";
            case ST_AVAILABLE:
                return status + "\n" + newChangelog + "\n▶ 点击本行开始下载并安装";
            case ST_DOWNLOADING:
                long pct = totalBytes > 0 ? gotBytes * 100 / totalBytes : 0;
                return String.format("下载中 %d%%（%.1fMB/%.1fMB）",
                        pct, gotBytes / 1048576f, totalBytes / 1048576f);
            default:
                return status;
        }
    }

    private static void notifyUi() {
        Runnable r = uiHook;
        if (r != null) {
            AppCore.ui.post(r);
        }
    }

    // ================= 检查更新 =================

    public static void check(final android.content.Context c0) {
        if (busy) {
            return;
        }
        busy = true;
        state = ST_CHECKING;
        status = "";
        notifyUi();
        AppCore.exe.execute(() -> {
            try {
                int cur = versionCode(c0);
                JSONObject j = null;
                String usedHost = null;
                IOException last = null;
                for (String u : checkUrls(c0)) {
                    try {
                        String body = httpGet(u, 12000);
                        JSONObject tmp = new JSONObject(body);
                        if (tmp.optInt("versionCode", 0) <= 0
                                || tmp.optString("apk", "").length() == 0) {
                            throw new IOException("清单内容无效");
                        }
                        j = tmp;
                        usedHost = host(u);
                        break;
                    } catch (IOException e) {
                        last = e;
                    }
                }
                if (j == null) {
                    throw last != null ? last : new IOException("所有更新源均不可达");
                }
                int latest = j.optInt("versionCode", 0);
                newVersion = j.optString("versionName", "v" + latest);
                newChangelog = j.optString("changelog", "");
                apkUrl = j.optString("apk", "");
                apkSha = j.optString("sha256", "");
                if (latest <= cur) {
                    state = ST_UP_TO_DATE;
                    status = "已是最新版（versionCode " + cur + "）· 源: " + usedHost;
                } else {
                    state = ST_AVAILABLE;
                    status = "发现新版本 " + newVersion + "（" + cur + " → " + latest + "）"
                            + " · 源: " + usedHost;
                }
            } catch (Throwable t) {
                state = ST_ERROR;
                status = "✗ 检查失败: " + t.getMessage();
            } finally {
                busy = false;
                notifyUi();
            }
        });
    }

    // ================= 下载 + 校验 + 安装 =================

    public static void downloadAndInstall(final android.content.Context c0) {
        if (busy || state != ST_AVAILABLE || apkUrl == null) {
            return;
        }
        busy = true;
        state = ST_DOWNLOADING;
        gotBytes = totalBytes = 0;
        notifyUi();
        AppCore.exe.execute(() -> {
            try {
                File out = new File(c0.getExternalFilesDir(null), "update.apk");
                IOException last = null;
                boolean shaOk = false;
                for (String u : dlUrls(c0, apkUrl)) {
                    try {
                        gotBytes = totalBytes = 0;
                        download(u, out);
                        if (apkSha.length() == 64
                                && !apkSha.equalsIgnoreCase(sha256(out))) {
                            throw new IOException("sha256 校验不符（下载不完整或被篡改）");
                        }
                        shaOk = true;
                        break;
                    } catch (IOException e) {
                        last = e;
                    }
                }
                if (!shaOk) {
                    out.delete();
                    throw last != null ? last : new IOException("下载失败");
                }
                state = ST_INSTALLING;
                status = "";
                notifyUi();
                install(c0, out);
            } catch (Throwable t) {
                state = ST_ERROR;
                status = "✗ 更新失败: " + t.getMessage();
            } finally {
                busy = false;
                notifyUi();
            }
        });
    }

    private static void install(android.content.Context c0, File apk) throws Exception {
        MainActivity act = AppCore.liveActivity() instanceof MainActivity
                ? (MainActivity) AppCore.liveActivity() : null;
        IVehicleBridge b = act != null ? act.bridge : null;
        if (b == null) {
            throw new IOException("引擎未连接，无法静默安装（请连接引擎后重试，"
                    + "APK 已保存在 " + apk.getParent() + "）");
        }
        state = ST_INSTALLING;
        notifyUi();
        String r = b.shell("pm install -r '" + apk.getAbsolutePath() + "' 2>&1");
        boolean ok = r != null && r.contains("Success");
        if (ok) {
            // v3.107c 引擎自毁 v2：v3.107 的 pkill -f 按 nice-name 匹配在这台车机
            // 上杀不中（引擎 cmdline 可能不含 nice-name，v3.67 toybox 同款教训）。
            // 改 kill -9 $PPID 直杀——引擎 shell 是 ProcessBuilder("/system/bin/sh","-c")
            // 从引擎进程直接 fork（BridgeBinder.shell），sh 的 $PPID 就是引擎 pid，
            // 零名字匹配必然命中；pkill 仅作兜底。回包随引擎死亡丢失，超时忽略。
            try {
                String pkg = c0.getPackageName();
                String mark = "[" + pkg.charAt(0) + "]" + pkg.substring(1)
                        + ":vs_engine";
                b.shell("sleep 1; kill -9 $PPID 2>/dev/null; pkill -9 -f '" + mark
                        + "' 2>/dev/null; true");
            } catch (Throwable ignore) {
            }
            // v3.107c App 自杀：1.5s 后杀自己进程（等 kill 发出、引擎死亡），确保
            // 看门狗来不及把引擎拉起——App/引擎全部退出，用户手动点开图标即
            // 全新 App + 全新引擎。pm install 也可能已经杀了 App（两种时序都收敛）；
            // 若引擎 kill 失败残留旧引擎，重开 App 时协议版本校验兜底清理。
            AppCore.ui.postDelayed(() -> {
                try {
                    android.os.Process.killProcess(android.os.Process.myPid());
                } catch (Throwable ignore) {
                }
            }, 1500);
        }
        state = ok ? ST_DONE : ST_ERROR;
        status = ok
                ? "✓ 已安装 " + newVersion + "（引擎已自清理，请点开 App 使用新版）"
                : "✗ 安装失败: " + (r == null ? "引擎无回包" : r.trim());
    }

    // ================= 网络工具 =================

    private static void download(String url, File out) throws IOException {
        HttpURLConnection hc = open(url, 15000, 30000);
        long len = hc.getContentLength();
        totalBytes = len > 0 ? len : 0;
        InputStream in = hc.getInputStream();
        FileOutputStream fo = new FileOutputStream(out);
        byte[] buf = new byte[65536];
        long nTotal = 0;
        long lastPost = 0;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
                nTotal += n;
                gotBytes = nTotal;
                long now = System.currentTimeMillis();
                if (now - lastPost > 200) {
                    lastPost = now;
                    notifyUi();
                }
            }
        } finally {
            try {
                in.close();
            } catch (Throwable ignore) {
            }
            fo.close();
            hc.disconnect();
        }
        if (totalBytes > 0 && nTotal != totalBytes) {
            throw new IOException("下载不完整（" + nTotal + "/" + totalBytes + "）");
        }
    }

    private static String httpGet(String url, int timeoutMs) throws IOException {
        HttpURLConnection hc = open(url, timeoutMs, timeoutMs);
        InputStream in = hc.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (Throwable ignore) {
            }
            hc.disconnect();
        }
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static HttpURLConnection open(String url, int connMs, int readMs)
            throws IOException {
        HttpURLConnection hc = (HttpURLConnection) new URL(url).openConnection();
        hc.setConnectTimeout(connMs);
        hc.setReadTimeout(readMs);
        hc.setRequestProperty("User-Agent", "CarWorkbench-Updater");
        hc.setInstanceFollowRedirects(true);
        return hc;
    }

    private static String host(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        FileInputStream fi = new FileInputStream(f);
        byte[] buf = new byte[65536];
        try {
            int n;
            while ((n = fi.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        } finally {
            fi.close();
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static int versionCode(android.content.Context c) {
        try {
            return c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }
}
