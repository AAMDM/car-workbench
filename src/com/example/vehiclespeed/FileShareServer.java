package com.example.vehiclespeed;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * v2.54 局域网互传（P12a）：极简 HTTP server，手机扫码浏览器访问。
 *
 * 端点（全部要求 /<token>/ 前缀）：
 *   GET  /<token>/            → 重定向到首个授权根
 *   GET  /<token>/list?p=路径 → 目录浏览（引擎 fsFind root 枚举，dir+file）
 *   GET  /<token>/dl?path=    → 下载（流式，已知路径读）
 *   GET  /<token>/del?path=   → 删除（引擎 fsRm，授权根校验）
 *   PUT  /<token>/up?path=&name= → 上传（body 直存，已知路径写）
 *   PUT  /<token>/wallup?name=   → 上传壁纸（v3.145：固定落盘 Download/Bizhi，
 *                                   目录自动新建，重名自动加序号，仅图片）
 *
 * 安全：随机 token 路径 + 所有 path 规范化后必须在授权根内。
 * 枚举走引擎 root 进程（无视 readdir 禁令），传输走已知路径读写（一直通）。
 */
public final class FileShareServer {

    /** 引擎桥（由 MainActivity 注入 () -> bridge，处理列目录/删除/root 命令） */
    public interface Fs {
        String fsFind(String rootsJson, int maxDepth, String extsJson);

        String fsRm(String path, String rootsJson);

        /** root 命令执行（引擎 shell 优先，实现方负责回退），返回输出或 null */
        String shell(String cmd);
    }

    /** v2.56 手机发来的文本（车机侧：入列表 + 前台时自动进剪贴板） */
    public interface TextSink {
        void onText(String text);
    }

    private static final int PORT = 18753;
    private static final long MAX_UPLOAD = 8L * 1024 * 1024 * 1024; // 8GB 上限
    private static final long MAX_WALLPAPER = 64L * 1024 * 1024; // 壁纸单张 64MB 上限

    public static int port() {
        return PORT;
    }

    private final String token;
    private final String[] allowedRoots; // 规范化后的授权根
    private final Fs fs;
    private final TextSink sink;
    private final String fallbackFindCmdPrefix; // 引擎不可用时的 adb 回退（可空）
    private ServerSocket server;
    private volatile boolean running;
    private String lastError;

    public FileShareServer(String token, String[] allowedRoots, Fs fs, TextSink sink,
                           String fallbackFindCmdPrefix) {
        this.token = token;
        this.allowedRoots = allowedRoots;
        this.fs = fs;
        this.sink = sink;
        this.fallbackFindCmdPrefix = fallbackFindCmdPrefix;
    }

    public boolean start() {
        try {
            server = new ServerSocket(PORT);
            running = true;
            Executors.newSingleThreadExecutor().execute(() -> {
                while (running) {
                    try {
                        Socket s = server.accept();
                        Executors.newCachedThreadPool().execute(() -> handle(s));
                    } catch (Throwable t) {
                        if (running) {
                            lastError = t.getMessage();
                        }
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            lastError = t.getMessage();
            return false;
        }
    }

    public void stop() {
        running = false;
        try {
            if (server != null) {
                server.close();
            }
        } catch (Throwable ignore) {
        }
    }

    public boolean isRunning() {
        return running;
    }

    public String getLastError() {
        return lastError;
    }

    // ---------------- 请求处理 ----------------

    private void handle(Socket s) {
        try {
            s.setSoTimeout(30_000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) {
                return;
            }
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            String method = parts[0];
            String uri = parts[1];

            // 吃掉头部（含 Content-Length）
            long contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                String low = line.toLowerCase();
                if (low.startsWith("content-length:")) {
                    try {
                        contentLength = Long.parseLong(line.substring(15).trim());
                    } catch (Exception ignore) {
                    }
                }
            }

            if (!uri.startsWith("/" + token + "/") && !uri.equals("/" + token)) {
                resp(out, 404, "text/plain; charset=utf-8", "not found");
                return;
            }
            String qs = uri.contains("?") ? uri.substring(uri.indexOf('?') + 1) : "";
            String action = uri.substring(uri.indexOf('/', 1) + 1);
            if (action.contains("?")) {
                action = action.substring(0, action.indexOf('?'));
            }

            if ("PUT".equals(method) && "up".equals(action)) {
                doUpload(out, in, qs, contentLength);
            } else if ("PUT".equals(method) && "wallup".equals(action)) {
                doWallUpload(out, in, qs, contentLength);
            } else if ("GET".equals(method) && ("list".equals(action) || action.isEmpty())) {
                doList(out, param(qs, "p"), param(qs, "s"));
            } else if ("GET".equals(method) && "dl".equals(action)) {
                doDownload(out, param(qs, "path"));
            } else if ("GET".equals(method) && "del".equals(action)) {
                doDelete(out, param(qs, "path"));
            } else if ("GET".equals(method) && "install".equals(action)) {
                doInstall(out, param(qs, "path"));
            } else if ("POST".equals(method) && "text".equals(action)) {
                doText(out, in, contentLength);
            } else {
                resp(out, 404, "text/plain; charset=utf-8", "unknown action");
            }
        } catch (Throwable ignore) {
        } finally {
            try {
                s.close();
            } catch (Throwable ignore) {
            }
        }
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                sb.append((char) c);
            }
            if (sb.length() > 8192) {
                break;
            }
        }
        return sb.toString();
    }

    private static String param(String qs, String key) {
        for (String kv : qs.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && key.equals(kv.substring(0, eq))) {
                try {
                    return URLDecoder.decode(kv.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** path 规范化后必须落在某个授权根内（v2.87：授权根 "/" = 全盘放行） */
    private boolean allowed(String path) {
        try {
            String abs = new File(path).getCanonicalPath();
            for (String r : allowedRoots) {
                String root = new File(r).getCanonicalPath();
                if (root.equals("/")) {
                    return true; // 根目录授权：一切绝对路径均在内（否则 root+"/"+sep="//" 判空）
                }
                if (abs.equals(root) || abs.startsWith(root + File.separator)) {
                    return true;
                }
            }
        } catch (Exception ignore) {
        }
        return false;
    }

    // ---------------- 列目录 ----------------

    private void doList(OutputStream out, String path, String sortParam) throws Exception {
        if (path == null || path.isEmpty()) {
            path = allowedRoots[0];
        }
        if (!allowed(path)) {
            resp(out, 403, "text/plain; charset=utf-8", "路径不在授权范围");
            return;
        }
        // v2.87 排序：文件夹始终在前；s=name（默认，名称 asc）/ s=time（修改时间倒序）
        final boolean byTime = "time".equals(sortParam);
        StringBuilder rows = new StringBuilder();
        // 引擎 root 枚举（depth 0 = 单层：文件 + 直接子目录）
        JSONArray items = listViaEngine(path);
        if (items == null && fallbackFindCmdPrefix != null) {
            items = listViaAdb(path);
        }
        if (items == null) {
            rows.append("<p class='dim'>枚举失败（引擎/adb 均不可用）</p>");
        } else if (items.length() == 0) {
            rows.append("<p class='dim'>（空目录）</p>");
        } else {
            // v2.87：排序后再渲染（原顺序 = readdir 顺序，文件夹/文件穿插）
            java.text.Collator coll = java.text.Collator.getInstance(java.util.Locale.CHINA);
            java.util.List<JSONObject> arr = new java.util.ArrayList<>();
            for (int i = 0; i < items.length(); i++) {
                arr.add(items.getJSONObject(i));
            }
            arr.sort((a, b) -> {
                boolean da = a.optBoolean("dir");
                boolean db = b.optBoolean("dir");
                if (da != db) {
                    return da ? -1 : 1;
                }
                if (byTime) {
                    return Long.compare(b.optLong("m", 0), a.optLong("m", 0));
                }
                String na = a.optString("p");
                String nb = b.optString("p");
                na = na.substring(na.lastIndexOf('/') + 1);
                nb = nb.substring(nb.lastIndexOf('/') + 1);
                return coll.compare(na, nb);
            });
            for (JSONObject o : arr) {
                String p = o.optString("p");
                String name = p.substring(p.lastIndexOf('/') + 1);
                boolean dir = o.optBoolean("dir");
                if (dir) {
                    rows.append("<tr><td colspan='2'>📁 <a href='list?p=")
                            .append(ue(p)).append("'>").append(esc(name))
                            .append("</a></td><td class='dim'>目录</td>")
                            .append("<td></td></tr>");
                } else {
                    long sz = o.optLong("s", 0);
                    boolean apk = name.toLowerCase().endsWith(".apk");
                    rows.append("<tr><td>📄 <a href='dl?path=").append(ue(p))
                            .append("'>").append(esc(name)).append("</a></td><td>")
                            .append(human(sz)).append("</td>")
                            .append("<td class='dim'>").append(esc(o.optString("ch", "")))
                            .append("</td>")
                            .append("<td>");
                    if (apk) {
                        rows.append("<a class='ins' href='install?path=").append(ue(p))
                                .append("' onclick=\"return confirm('静默安装 ").append(esc(name))
                                .append("?')\">装</a> ");
                    }
                    rows.append("<a class='del' href='del?path=").append(ue(p))
                            .append("' onclick=\"return confirm('删除 ").append(esc(name))
                            .append("?')\">删</a></td></tr>");
                }
            }
        }
        String parent = new File(path).getParent();
        String toggle = byTime ? "name" : "time";
        String sortLink = "<a href='list?p=" + ue(path) + "&s=" + toggle + "'>排序: "
                + (byTime ? "时间（点切名称）" : "名称（点切时间）") + "</a>";
        StringBuilder nav = new StringBuilder();
        nav.append("<p><a href='list?p=").append(ue(path)).append("&s=").append(sortParam == null ? "name" : sortParam)
                .append("'>🔄 刷新</a> ")
                .append(sortLink).append(" ");
        if (parent != null && allowed(parent)) {
            nav.append("<a href='list?p=").append(ue(parent)).append("&s=")
                    .append(sortParam == null ? "name" : sortParam).append("'>⬆ 上级</a>");
        }
        nav.append("</p>");
        StringBuilder roots = new StringBuilder();
        for (String r : allowedRoots) {
            roots.append("<a href='list?p=").append(ue(r)).append("'>")
                    .append(esc(rootLabel(r))).append("</a> ");
        }
        String html = page(esc(path),
                roots + "<hr>" + nav
                        + "<table><tr><th>名称</th><th>大小</th><th></th><th></th></tr>"
                        + rows + "</table>"
                        + uploadForm(path)
                        + wallForm()
                        + textForm());
        resp(out, 200, "text/html; charset=utf-8", html);
    }

    /** 引擎 fsFind（root 枚举，深度 0 = 单层） */
    private JSONArray listViaEngine(String path) {
        try {
            JSONObject r = new JSONObject(fs.fsFind(
                    new JSONArray().put(path).toString(), 0, "[]"));
            if (r.optBoolean("ok")) {
                return r.optJSONArray("files");
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    /** adb 回退：find 单层（仅文件，目录丢失——兜底可用性优先） */
    private JSONArray listViaAdb(String path) {
        try {
            String cmd = fallbackFindCmdPrefix + "find '" + path
                    + "' -maxdepth 1 \\( -type f -o -type d \\) 2>/dev/null";
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            JSONArray out = new JSONArray();
            String l;
            while ((l = br.readLine()) != null) {
                l = l.trim();
                if (l.isEmpty() || l.equals(path)) {
                    continue;
                }
                JSONObject o = new JSONObject();
                o.put("p", l);
                File f = new File(l);
                if (f.isDirectory()) {
                    o.put("dir", true);
                } else {
                    o.put("s", f.length());
                }
                out.put(o);
            }
            p.waitFor();
            br.close();
            return out;
        } catch (Throwable ignore) {
            return null;
        }
    }

    // ---------------- 下载 / 删除 / 上传 ----------------

    private void doDownload(OutputStream out, String path) throws Exception {
        if (path == null || !allowed(path)) {
            resp(out, 403, "text/plain; charset=utf-8", "路径不在授权范围");
            return;
        }
        File f = new File(path);
        if (!f.isFile() || f.length() <= 0) {
            resp(out, 404, "text/plain; charset=utf-8", "文件不存在");
            return;
        }
        String name = f.getName();
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "Content-Length: " + f.length() + "\r\n"
                + "Content-Disposition: attachment; filename*=UTF-8''"
                + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
                + "\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        FileInputStream fin = new FileInputStream(f);
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = fin.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        fin.close();
        out.flush();
    }

    /** v2.55：静默安装 APK（pm install -r，root 无弹窗；大包可能 10~30s，浏览器等待出结果） */
    private void doInstall(OutputStream out, String path) throws Exception {
        if (path == null || !allowed(path)) {
            resp(out, 403, "text/plain; charset=utf-8", "路径不在授权范围");
            return;
        }
        if (!path.toLowerCase().endsWith(".apk")) {
            resp(out, 400, "text/plain; charset=utf-8", "不是 APK 文件");
            return;
        }
        String name = new File(path).getName();
        String outText = fs.shell("pm install -r '" + path + "' 2>&1");
        boolean ok = outText != null && outText.contains("Success");
        String msg = ok ? "✓ 安装成功"
                : "✗ 安装失败: " + (outText == null ? "引擎不可用" : outText.trim());
        resp(out, 200, "text/html; charset=utf-8",
                page(esc(name), "<p>" + esc(name) + "</p><p><b>" + esc(msg) + "</b></p>"
                        + "<p><a href='list?p=" + ue(new File(path).getParent())
                        + "'>← 返回</a></p>"));
    }

    private void doDelete(OutputStream out, String path) throws Exception {
        if (path == null || !allowed(path)) {
            resp(out, 403, "text/plain; charset=utf-8", "路径不在授权范围");
            return;
        }
        String r = fs.fsRm(path, new JSONArray(allowedRoots).toString());
        JSONObject o = new JSONObject(r);
        String parent = new File(path).getParent();
        resp(out, 200, "text/html; charset=utf-8",
                o.optBoolean("ok") ? "<script>location='list?p=" + ue(parent) + "'</script>"
                        : "删除失败: " + esc(o.optString("error"))
                                + " <a href='list?p=" + ue(parent) + "'>返回</a>");
    }

    private void doUpload(OutputStream out, InputStream in, String qs, long contentLength)
            throws Exception {
        String dir = param(qs, "path");
        String name = param(qs, "name");
        if (dir == null || name == null || name.isEmpty()
                || name.contains("/") || name.contains("\\") || name.contains("..")) {
            resp(out, 400, "text/plain; charset=utf-8", "参数非法");
            return;
        }
        if (!allowed(dir)) {
            resp(out, 403, "text/plain; charset=utf-8", "路径不在授权范围");
            return;
        }
        if (contentLength <= 0 || contentLength > MAX_UPLOAD) {
            resp(out, 400, "text/plain; charset=utf-8", "文件大小超限");
            return;
        }
        File dst = new File(dir, name);
        File tmp = new File(dir, name + ".uploading");
        FileOutputStream fo = new FileOutputStream(tmp);
        long left = contentLength;
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while (left > 0 && (n = in.read(buf, 0,
                    (int) Math.min(buf.length, left))) > 0) {
                fo.write(buf, 0, n);
                left -= n;
            }
        } finally {
            fo.close();
        }
        if (left != 0) {
            tmp.delete();
            resp(out, 400, "text/plain; charset=utf-8", "传输不完整");
            return;
        }
        if (dst.exists()) {
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            resp(out, 500, "text/plain; charset=utf-8", "落盘失败");
            return;
        }
        resp(out, 200, "text/plain; charset=utf-8", "OK " + dst.length());
    }

    /**
     * v3.145：手机上传壁纸。固定落盘 /sdcard/Download/Bizhi：
     *  - 目录不存在自动递归创建（mkdirs）
     *  - 仅图片扩展名 jpg/jpeg/png/webp/gif，单张 ≤64MB
     *  - 重名自动加序号 name.jpg → name(1).jpg → name(2).jpg（同步块保证并发下不互相覆盖）
     *  - 先写随机临时文件，接收完整后再改名落盘，避免半截文件占用正式名
     * 成功响应 "OK <实际文件名>"，便于手机端展示重名后的名字。
     */
    private void doWallUpload(OutputStream out, InputStream in, String qs, long contentLength)
            throws Exception {
        String name = WallpaperUpload.sanitize(param(qs, "name"));
        if (name == null) {
            resp(out, 400, "text/plain; charset=utf-8", "缺少文件名");
            return;
        }
        if (!WallpaperUpload.isImage(name)) {
            resp(out, 400, "text/plain; charset=utf-8", "仅支持图片: jpg/jpeg/png/webp/gif");
            return;
        }
        if (contentLength <= 0 || contentLength > MAX_WALLPAPER) {
            resp(out, 400, "text/plain; charset=utf-8", "壁纸大小非法（上限 64MB）");
            return;
        }
        File dir = new File(WallpaperUpload.DIR);
        if (!allowed(dir.getPath())) {
            resp(out, 403, "text/plain; charset=utf-8", "路径不在授权范围");
            return;
        }
        if (!WallpaperUpload.ensureDir(dir)) {
            resp(out, 500, "text/plain; charset=utf-8", "壁纸目录创建失败");
            return;
        }
        File tmp = new File(dir, ".wall-" + System.nanoTime() + "-"
                + Thread.currentThread().getId() + ".part");
        long left = contentLength;
        FileOutputStream fo = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while (left > 0 && (n = in.read(buf, 0,
                    (int) Math.min(buf.length, left))) > 0) {
                fo.write(buf, 0, n);
                left -= n;
            }
        } finally {
            fo.close();
        }
        if (left != 0) {
            tmp.delete();
            resp(out, 400, "text/plain; charset=utf-8", "传输不完整");
            return;
        }
        File dst;
        synchronized (WallpaperUpload.class) {
            dst = WallpaperUpload.resolveUnique(dir, name);
            if (dst == null || !tmp.renameTo(dst)) {
                tmp.delete();
                resp(out, 500, "text/plain; charset=utf-8", "落盘失败");
                return;
            }
        }
        resp(out, 200, "text/plain; charset=utf-8", "OK " + dst.getName());
    }

    /** v2.56：接收手机发来的文本（≤1MB），交车机侧入列表+剪贴板 */
    private void doText(OutputStream out, InputStream in, long contentLength) throws Exception {
        if (contentLength <= 0 || contentLength > 1024 * 1024) {
            resp(out, 400, "text/plain; charset=utf-8", "文本长度非法");
            return;
        }
        byte[] buf = new byte[(int) contentLength];
        int got = 0, n;
        while (got < contentLength && (n = in.read(buf, got, (int) (contentLength - got))) > 0) {
            got += n;
        }
        if (got < contentLength) {
            resp(out, 400, "text/plain; charset=utf-8", "传输不完整");
            return;
        }
        String text = new String(buf, 0, got, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            resp(out, 400, "text/plain; charset=utf-8", "文本为空");
            return;
        }
        if (sink != null) {
            try {
                sink.onText(text);
            } catch (Throwable ignore) {
            }
        }
        resp(out, 200, "text/plain; charset=utf-8", "OK");
    }

    // ---------------- HTML ----------------

    /** v3.145：手机 → 车机 上传壁纸（固定存 Download/Bizhi，重名自动加序号） */
    private static String wallForm() {
        return "<hr><p>🖼 上传壁纸到车机（存入 Download/Bizhi，目录自动新建，重名自动加序号）</p>"
                + "<input type='file' id='wf' accept='image/*' multiple onchange='upWall(this)'>"
                + "<div id='wprog' class='dim' style='white-space:pre-line'></div>"
                + "<script>"
                + "function upWall(input){var ps=document.getElementById('wprog');"
                + "for(var i=0;i<input.files.length;i++){(function(file){"
                + "var xhr=new XMLHttpRequest();"
                + "xhr.open('PUT','wallup?name='+encodeURIComponent(file.name));"
                + "xhr.upload.onprogress=function(e){if(e.lengthComputable){"
                + "ps.textContent=file.name+' '+Math.round(e.loaded*100/e.total)+'%';}};"
                + "xhr.onload=function(){var ok=xhr.status==200;"
                + "var t=(xhr.responseText||'').replace(/^OK\\s*/,'').trim();"
                + "ps.textContent+=(ps.textContent?'\\n':'')+file.name"
                + "+(ok?(' ✓已存入 Download/Bizhi/'+t):(' ✗失败 '+(xhr.responseText||xhr.status)));};"
                + "xhr.send(file);})(input.files[i]);}"
                + "input.value='';}"
                + "</script>";
    }

    /** v2.56：手机 → 车机 发文本 */
    private static String textForm() {
        return "<hr><p>📋 发文本到车机（车机前台时自动进剪贴板）</p>"
                + "<textarea id='tx' style='width:98%;height:60px;font-size:14px'></textarea>"
                + "<p><button onclick='sendTx()' style='font-size:15px'>发送</button> "
                + "<span id='txr' class='dim'></span></p>"
                + "<script>"
                + "function sendTx(){var t=document.getElementById('tx').value;"
                + "if(!t.trim())return;"
                + "var x=new XMLHttpRequest();x.open('POST','text');"
                + "x.onload=function(){var r=document.getElementById('txr');"
                + "r.textContent=x.status==200?'✓ 已送达':'✗ 失败('+x.status+')';"
                + "if(x.status==200)document.getElementById('tx').value='';};"
                + "x.send(t);}"
                + "</script>";
    }

    private static String rootLabel(String r) {        if (r.startsWith("/storage/usb")) {
            return "U盘 " + r.replace("/storage/", "");
        }
        if (r.startsWith("/sdcard") || r.startsWith("/storage/emulated")) {
            return "内置存储";
        }
        return r;
    }

    private static String uploadForm(String path) {
        return "<hr><p>⬆ 上传到当前目录</p>"
                + "<input type='file' id='f' multiple onchange='up(this)'>"
                + "<div id='prog' class='dim'></div>"
                + "<script>"
                + "function up(input){var ps=document.getElementById('prog');"
                + "ps.textContent='';"
                + "for(var i=0;i<input.files.length;i++){(function(file){"
                + "var xhr=new XMLHttpRequest();"
                + "xhr.open('PUT','up?path=" + ue(path) + "&name='+encodeURIComponent(file.name));"
                + "xhr.upload.onprogress=function(e){if(e.lengthComputable){"
                + "ps.textContent=file.name+' '+Math.round(e.loaded*100/e.total)+'%';}};"
                + "xhr.onload=function(){ps.textContent=file.name+(xhr.status==200?' ✓完成':' ✗失败');"
                + "if(xhr.status==200){setTimeout(function(){location='list?p=" + ue(path) + "'},600);}};"
                + "xhr.send(file);})(input.files[i]);}"
                + "input.value='';}"
                + "</script>";
    }

    private static String page(String title, String body) {
        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>车机互传 · " + title + "</title><style>"
                + "body{font-family:sans-serif;background:#111;color:#ddd;margin:12px;}"
                + "a{color:#6cf;text-decoration:none;word-break:break-all;}"
                + "table{width:100%;border-collapse:collapse;font-size:14px;}"
                + "td,th{padding:6px 4px;border-bottom:1px solid #333;text-align:left;}"
                + "th{color:#999;font-size:12px;}"
                + ".dim{color:#777;font-size:12px;}"
                + ".del{color:#f66;}"
                + ".ins{color:#6d6;}"
                + "</style></head><body><h3>🚗 车机互传</h3>" + body + "</body></html>";
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String ue(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static String human(long b) {
        if (b >= 1L << 30) {
            return String.format(java.util.Locale.US, "%.1f GB", b / 1073741824f);
        }
        if (b >= 1L << 20) {
            return String.format(java.util.Locale.US, "%.1f MB", b / 1048576f);
        }
        if (b >= 1L << 10) {
            return String.format(java.util.Locale.US, "%.1f KB", b / 1024f);
        }
        return b + " B";
    }

    private static void resp(OutputStream out, int code, String type, String body)
            throws Exception {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        out.write(("HTTP/1.1 " + code + " OK\r\nContent-Type: " + type
                + "\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(b);
        out.flush();
    }
}
