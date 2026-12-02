package com.example.vehiclespeed.adb;

import android.content.Context;

import com.example.vehiclespeed.LineSocket;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * v1.49 内置 ADB 自提权编排（v1.48 路径 + TLS/STLS 支持，对齐 carhelper 量产验证路径）：
 *
 *   端口发现(service.adb.tls.port/service.adb.tcp.port/persist.adb.tcp.port/5555)
 *   -> 连接本机 adbd + STLS 升级（secure 模式）+ AUTH 握手（新密钥首次需车机屏授权）
 *   -> adb root 提权（"root:" 服务 -> setprop 兜底，重连验证 id -u = 0；
 *      adbd 重启后 TLS 端口可能变化，每轮重连都重新枚举端口）
 *   -> 引擎令牌读写（/data/local/tmp/.vs_token，App 重启可复用免重启引擎）
 *   -> 探活/拉起 root 引擎进程（app_process + EngineMain，127.0.0.1:15730）
 *   -> 返回已完成 hello 认证的引擎 socket，交给 SocketBridge 做直调通道。
 */
public final class LocalAdbManager {

    private static final int ENGINE_PORT = 15730;
    private static final String TOKEN_FILE = "/data/local/tmp/.vs_token";
    private static final String ENGINE_LOG = "/data/local/tmp/vs_engine.log";
    private static final String PREFS = "vs_engine";
    private static final String KEY_TOKEN = "engine_token";

    private LocalAdbManager() {
    }

    /** App 侧 token 缓存（/data/local/tmp 文件真源的镜像，普通 uid 可读写） */
    private static String tokenCache(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_TOKEN, null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void saveTokenCache(Context ctx, String token) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_TOKEN, token).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * pkill 防自匹配：adbd fork 的 sh -c 命令行里含有 pattern 字面量，
     * pkill -f 会把执行命令的 shell 自己一起杀掉（会话瞬间 CLSE）。
     * 经典正则技巧：把 pattern 首字符包成字符类——
     * 正则 "[c]om.example" 匹配进程名 "com.example"，但不匹配自身命令行里的字面 "[c]om.example"。
     */
    private static String safe(String plain) {
        return "[" + plain.charAt(0) + "]" + plain.substring(1);
    }

    public static LineSocket ensureEngineRunning(Context ctx, AdbClient.Log log) throws Exception {
        final String pkg = ctx.getPackageName();
        final String mainClass = pkg + ".EngineMain";
        final String engineMark = pkg + ":vs_engine";

        // v1.62 快速路径：引擎进程独立于 App 存活，App 重启不影响它——先用缓存 token
        // 直探 15730（本地 TCP，毫秒级），命中则整段 ADB 链路（TLS 握手/认证/root 提权/
        // 自举点火）全部跳过。缓存 token 失效（引擎死/不匹配）自动回退慢路径并刷新。
        LineSocket fast = probeCached(ctx, log);
        if (fast != null) {
            return fast;
        }

        // 1+2. 端口发现（含 TLS 端口） + 连接 + root 提权
        log.log("模式：内置 ADB 自提权（TLS/STLS 支持）");
        AdbClient adb = connectRooted(log);

        try {
            // 3. 清理 v1.47 遗留的 Shizuku 引擎进程（:vehicle_root）——否则新旧两个引擎
            //    同时监听 evdev/订阅属性，动作会重复执行。未在运行时自动忽略。
            //    pkill 属防御性清理，即使被 adbd 拒绝也不应中断主流程。
            try {
                // 尾部 sleep 让 shell 不要瞬间退出：adbd 对秒退的命令存在
                // 「关闭先于就绪」竞态，只发 CLSE 不发 OKAY（v1.53 实测定位）
                adb.shell("pkill -f '" + safe(pkg + ":vehicle_root")
                        + "' 2>/dev/null; sleep 0.3; true", 6000);
                log.log("已清理 Shizuku 旧引擎进程（如无残留则忽略）");
            } catch (IOException e) {
                log.log("跳过 Shizuku 残留清理（不影响主流程）: " + e.getMessage());
            }

            // 4. 引擎令牌：落盘复用（App 重启无需重启引擎）
            String token = adb.shell("cat " + TOKEN_FILE + " 2>/dev/null", 6000).trim();
            if (token.length() < 16) {
                token = UUID.randomUUID().toString().replace("-", "");
                adb.shell("echo -n " + token + " > " + TOKEN_FILE
                        + "; chmod 600 " + TOKEN_FILE, 6000);
                log.log("已生成新的引擎令牌并落盘");
            }
            saveTokenCache(ctx, token); // v1.62: 同步镜像到 App 侧，下次快速路径直连

            // 5. 探活（令牌不符的残留引擎会在 launchAndWait 里被 pkill 重建）
            LineSocket ls = probe(token, log);
            if (ls == null) {
                ls = launchAndWait(adb, pkg, token, mainClass, engineMark, log);
                if (ls == null) {
                    // 第二次机会：彻底清理后再拉一次
                    log.log("再次尝试：彻底清理旧进程后重启引擎…");
                    killEngine(adb, engineMark, log);
                    ls = launchAndWait(adb, pkg, token, mainClass, engineMark, log);
                }
                if (ls == null) {
                    throw new Exception("引擎进程未就绪（详见上方引擎日志尾部）");
                }
            }
            return ls;
        } finally {
            try {
                adb.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 枚举候选端口逐一尝试连接；全部失败返回 null（异常记入日志）。
     * 每次调用都重新枚举——adbd 重启后 TLS 端口可能重新分配。
     */
    private static AdbClient connectAny(AdbClient.Log log, long authTimeoutMs) {
        List<Integer> ports = candidatePorts();
        String lastErr = "无候选端口";
        for (int port : ports) {
            try {
                return AdbClient.connect("127.0.0.1", port, log, authTimeoutMs);
            } catch (Exception e) {
                lastErr = e.getMessage();
                log.log("端口 " + port + " 失败: " + lastErr);
            }
        }
        log.log("全部候选端口连接失败: " + lastErr);
        return null;
    }

    /** 连接 adbd 并确保 adbd 以 root 运行（等价 adb root）；重连轮询每轮重新枚举端口 */
    private static AdbClient connectRooted(AdbClient.Log log) throws Exception {
        log.log("候选 ADB 端口: " + candidatePorts());
        AdbClient adb = connectAny(log, 90_000);
        if (adb == null) {
            // v1.58 自举：全部候选失败 = 冷启动（车机重启后一切调试归零）。
            // 零权限点火 TLS adbd，无需 root/授权弹窗/应用管家。
            adb = bootstrapAndConnect(log);
        }
        if (adb == null) {
            throw new Exception("无法连接车机 adbd（自举点火两轮后仍失败）。"
                    + "请用工具页 SETPROP 实验复测属性通道是否仍被放行"
                    + "（固件 OTA 可能收紧 SELinux 规则）；或临时打开应用管家后重试");
        }
        // v1.59: 解锁 shell 认证门（TLS adbd 的 shell 在认证前拒绝一切命令：
        // id -u 返回 "error: authorization code is error,please use correct password"）
        authenticate(adb, log);
        String uid = adb.shell("id -u", 6000).trim();
        if (!uid.matches("\\d+")) {
            throw new Exception("shell 认证门未解除: id -u 返回 '" + uid + "'。"
                    + "请用工具页 GETPROP 检查 ro.hozon.car.vin 是否可读（认证口令 = VIN 后 8 位）");
        }
        if ("0".equals(uid)) {
            log.log("adbd 已是 root（uid=0）");
            return adb;
        }
        log.log("adbd uid=" + uid + "，执行 adb root 提权…");
        try {
            String resp = adb.service("root:", 6000).trim();
            log.log("root: -> " + resp);
        } catch (IOException e) {
            log.log("连接按预期中断（adbd 正在以 root 重启）");
        }
        try {
            adb.close();
        } catch (IOException ignored) {
        }
        // 轮询重连验证（adbd 重启通常 1~3s；TLS 端口可能变化，每轮重新枚举）
        long deadline = System.currentTimeMillis() + 20_000;
        int attempt = 0;
        while (System.currentTimeMillis() < deadline) {
            attempt++;
            Thread.sleep(1200);
            AdbClient c2 = connectAny(log, 15_000);
            if (c2 != null) {
                try {
                    authenticate(c2, log); // v1.59: 重连后补认证（幂等）
                    uid = c2.shell("id -u", 6000).trim();
                    if (!uid.matches("\\d+")) {
                        log.log("重连后 id -u 异常响应: " + uid + "（认证门未解除，跳过本轮）");
                    } else if ("0".equals(uid)) {
                        log.log("✓ adbd 已提权为 root（重连 " + attempt + " 次）");
                        return c2;
                    } else {
                        // 仍是 shell：setprop 兜底（个别 ROM 裁剪了 root: 服务）
                        log.log("重连后 uid 仍为 " + uid + "，setprop 兜底…");
                        try {
                            c2.shell("setprop service.adb.root 1; setprop ctl.restart adbd", 6000);
                        } catch (IOException ignored) {
                        }
                    }
                } catch (IOException e) {
                    log.log("重连探测失败(" + attempt + "): " + e.getMessage());
                }
                try {
                    c2.close();
                } catch (IOException ignored) {
                }
            }
        }
        throw new Exception("adbd 提权失败（20s 内未成为 root；确认固件为 userdebug 且 adb root 可用）");
    }

    /**
     * v1.61 shell 认证（单形式定案，2026-10-06 实测）：
     *   auth #*<VIN后8位>  →  "Success: authorization ok"
     * 校验发生在 adbd 魔改 shell 的原始命令行字符串层（"auth #*" 前缀模式匹配）：
     * 带引号形式 auth "#*..." 不匹配前缀，落入普通命令被认证门拦截（v1.59 教训）。
     * 无引号形式口令中的 #* 不会被 sh 当注释——拦截器先于 sh argv 解析生效。
     * VIN 自读 ro.hozon.car.vin（零配置）。认证状态是 adbd 进程内存态：
     * adbd 每次重启（含 root 提权重启）后重新上锁，故每次连接成功后都要调本方法。
     * 成功与否最终由调用方的 id -u 数字校验兜底。
     */
    private static void authenticate(AdbClient adb, AdbClient.Log log) {
        try {
            String vin = getprop("ro.hozon.car.vin").trim();
            if (vin.length() < 8) {
                log.log("shell 认证: 无法读取 VIN（ro.hozon.car.vin = '"
                        + (vin.isEmpty() ? "（空）" : vin) + "'），跳过——"
                        + "后续命令将报 authorization code error");
                return;
            }
            String code = vin.substring(vin.length() - 8);
            String resp = adb.shell("auth #*" + code, 6000).trim();
            log.log("shell 认证: auth #*" + code + " -> "
                    + (resp.isEmpty() ? "（无输出）" : resp));
        } catch (Exception e) {
            log.log("shell 认证异常（继续主流程，由 id -u 校验兜底）: " + e.getMessage());
        }
    }

    /**
     * v1.58 无线 ADB 自举（零权限冷启动点火，2026-10-04 实测定案）：
     *   - 哪吒固件 SELinux 放行 app 域写 persist.adb.tls_server.enable，
     *     写 1 触发 init 拉起 TLS adbd，随机端口写入 service.adb.tls.port；
     *   - persist 值重启归零（厂商安全设计：每次开机调试全关），故冷启动必须重新点火；
     *   - 点火成功后 adbd 持久授权密钥（/data/misc/adb/adb_keys）仍在，AUTH 无弹窗。
     * 两轮点火循环（每轮轮询端口 16s），抗 boot 时序抖动。
     * 返回 null = 两轮均失败（后门可能被 OTA 堵塞）。
     */
    private static AdbClient bootstrapAndConnect(AdbClient.Log log) throws Exception {
        for (int round = 1; round <= 2; round++) {
            log.log("自举: setprop persist.adb.tls_server.enable 1（第 " + round + " 轮）…");
            try {
                ensureTlsSwitchOn();
                log.log("自举: 已写入并回读确认，等待 TLS adbd 拉起…");
            } catch (Throwable t) {
                log.log("自举点火异常: " + t.getMessage());
            }
            long deadline = System.currentTimeMillis() + 16_000;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(2000);
                int p = 0;
                try {
                    p = Integer.parseInt(getprop("service.adb.tls.port").trim());
                } catch (Exception ignored) {
                }
                if (p > 0 && p < 65536) {
                    log.log("自举: TLS adbd 已拉起（端口 " + p + "），重新连接…");
                    AdbClient adb = connectAny(log, 30_000);
                    if (adb != null) {
                        log.log("✓ 自举成功（冷启动恢复无线 ADB）");
                        return adb;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 双路径写入 + 回读验证：setprop 被拒时经常静默假成功，回读是唯一可信判据。
     * 路径1 直接 exec setprop；路径2 反射 SystemProperties.set（进程内直调）。
     * 只写 1 永不写 0——属性可能同时被系统服务当运行开关监听，写 0 有误杀风险；
     * 复位靠重启（persist 值重启归零）。
     */
    private static void ensureTlsSwitchOn() throws Exception {
        final String name = "persist.adb.tls_server.enable";
        if ("1".equals(getprop(name).trim())) {
            return; // 已是 1，无需写入（幂等）
        }
        Process p = Runtime.getRuntime().exec(new String[]{"setprop", name, "1"});
        boolean fin = p.waitFor(3, TimeUnit.SECONDS);
        if (!fin) {
            p.destroy();
            throw new IOException("setprop 执行超时");
        }
        if (!"1".equals(getprop(name).trim())) {
            // 路径1 回读不符（可能被静默拒绝），换路径2
            Class<?> sp = Class.forName("android.os.SystemProperties");
            sp.getMethod("set", String.class, String.class).invoke(null, name, "1");
            if (!"1".equals(getprop(name).trim())) {
                throw new IOException("两条写入路径回读均不符（疑 SELinux 拒绝，avc denied 见 logcat）");
            }
        }
    }

    /** v1.62 快速路径：用 App 侧缓存的 token 直探引擎；null = 不在线，转慢路径。
     *  v3.56：引擎忙（另一客户端活跃）时抛 EngineBusyException，向上退避。 */
    private static LineSocket probeCached(Context ctx, AdbClient.Log log)
            throws EngineBusyException {
        String cached = tokenCache(ctx);
        if (cached == null) {
            return null;
        }
        long t0 = System.currentTimeMillis();
        LineSocket ls = probe(cached, log);
        if (ls != null) {
            log.log("✓ 引擎直连命中（15730，" + (System.currentTimeMillis() - t0)
                    + "ms，ADB 链路已跳过）");
        } else {
            log.log("缓存 token 直探未命中（引擎未运行/令牌不符），转入 ADB 链路…");
        }
        return ls;
    }

    /** v3.56：引擎活跃保护拒绝专用异常（区别于普通连接失败——后者必须返回 null
     *  走自举/重建路径，本异常则必须向上退避重试、绝不能触发 pkill） */
    static final class EngineBusyException extends java.io.IOException {
        EngineBusyException(String m) {
            super(m);
        }
    }

    /** 连接引擎 socket + hello 认证；null = 引擎不可用（未运行/令牌不符/超时）。
     *  v3.56：引擎活跃保护拒绝（bye）时抛 EngineBusyException —— 引擎活着、
     *  被另一客户端占用，上层必须退避重试；绝不能返回 null 走 pkill 重建
     *  （重建会杀死现役客户端的连接，把「拒绝」变成新的互踢循环）。 */
    private static LineSocket probe(String token, AdbClient.Log log)
            throws EngineBusyException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", ENGINE_PORT), 1500);
            s.setTcpNoDelay(true);
            LineSocket ls = new LineSocket(s);
            JSONObject h = new JSONObject();
            h.put("t", "hello");
            h.put("token", token);
            h.put("pid", android.os.Process.myPid()); // v3.55：引擎 trace 记录连接方，便于定位多连接互踢
            ls.writeLine(h.toString());
            s.setSoTimeout(4000);
            String line = ls.readLine();
            if (line == null) {
                s.close();
                return null;
            }
            JSONObject w = new JSONObject(line);
            if ("bye".equals(w.optString("t"))) {
                // v3.56：引擎活跃保护拒绝（见方法注释），向调用方标记 engine_busy
                log.log("引擎忙（现有客户端活跃），本端退避重试");
                s.close();
                throw new EngineBusyException(
                        "engine_busy: " + w.optString("e"));
            }
            if (!"welcome".equals(w.optString("t"))) {
                log.log("引擎令牌不符（残留旧引擎），将清理重建");
                s.close();
                return null;
            }
            s.setSoTimeout(0);
            log.log("✓ 引擎 socket 已连接 uid=" + w.optInt("uid") + " pid=" + w.optInt("pid")
                    + " 引擎v" + w.optInt("v"));
            return ls;
        } catch (EngineBusyException busy) {
            // engine_busy 透传（绝不能吞成 null 触发 pkill 重建）
            try {
                s.close();
            } catch (Exception ignored) {
            }
            throw busy;
        } catch (Exception e) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
            return null;
        }
    }

    /** pkill 旧实例 -> app_process 拉起 EngineMain -> 轮询 hello（12s） */
    /** pkill 旧引擎（软失败：被 adbd 拒绝时仅记日志，不影响拉起流程） */
    private static void killEngine(AdbClient adb, String engineMark, AdbClient.Log log) {
        try {
            adb.shell("pkill -9 -f '" + safe(engineMark) + "' 2>/dev/null; sleep 0.3; true", 6000);
        } catch (IOException e) {
            log.log("跳过旧引擎清理（不影响主流程）: " + e.getMessage());
        }
    }

    private static LineSocket launchAndWait(AdbClient adb, String pkg, String token,
                                            String mainClass, String engineMark, AdbClient.Log log)
            throws Exception {
        log.log("拉起 root 引擎进程（app_process）…");
        String apk = adb.shell("pm path " + pkg + " 2>/dev/null | head -n1", 6000).trim();
        if (apk.startsWith("package:")) {
            apk = apk.substring(8).trim();
        }
        if (!apk.endsWith(".apk")) {
            throw new Exception("无法定位 APK 路径: " + apk);
        }
        // 清旧实例（软失败）+ Java 侧等待，启动命令保持独立——
        // 复合命令里混入 pkill 会在个别 adbd 上连带拒掉关键的启动命令
        killEngine(adb, engineMark, log);
        try {
            Thread.sleep(500);
        } catch (InterruptedException ignored) {
        }
        // ( ... & ) 子壳 + nohup + 输出重定向：会话关闭后进程存活（与 carhelper 同款）。
        // & 之后的 sleep 让 shell 存活 0.3s——后台命令秒退会触发 adbd「只发 CLSE 不发 OKAY」竞态
        adb.shell("VS_TOKEN=" + token + " CLASSPATH=" + apk + " nohup app_process /system/bin"
                + " --nice-name=" + engineMark + " " + mainClass
                + " >" + ENGINE_LOG + " 2>&1 & sleep 0.3", 10_000);
        long deadline = System.currentTimeMillis() + 12_000;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(800);
            LineSocket ls = probe(token, log);
            if (ls != null) {
                return ls;
            }
        }
        String tail = adb.shell("tail -n 6 " + ENGINE_LOG + " 2>/dev/null", 6000).trim();
        log.log("引擎日志尾部: " + (tail.isEmpty() ? "（空）" : tail));
        return null;
    }

    /**
     * 候选端口（v1.62 定稿）：
     *   service.adb.tls.port —— TLS adbd 随机端口（自举点火后由 adbd 写入，权威信源）
     *   service.adb.tcp.port —— 运行时 TCP 端口（兼容保留）
     * 已移除：persist.adb.tcp.port（应用管家写入的历史残留 5555，这台车永无 TCP adbd，
     * 每次冷启动白试一次）；5555 硬编码（v1.58 已删）。
     */
    private static List<Integer> candidatePorts() {
        LinkedHashSet<Integer> set = new LinkedHashSet<>();
        for (String p : new String[]{"service.adb.tls.port", "service.adb.tcp.port"}) {
            try {
                int v = Integer.parseInt(getprop(p).trim());
                if (v > 0 && v < 65536) {
                    set.add(v);
                }
            } catch (Exception ignored) {
            }
        }
        return new ArrayList<>(set);
    }

    /** App 进程内直接读系统属性（getprop 无需任何权限；v1.57 开放给属性实验复用） */
    public static String getprop(String name) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", name});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line = r.readLine();
            p.waitFor(2, TimeUnit.SECONDS);
            p.destroy();
            return line == null ? "" : line;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * v1.78 P4b：一次性 root shell 执行（独立 ADB 连接，用完即断）。
     * 低频命令专用（如哨兵 set-uid-state 相机后台保险），不走引擎通道——
     * 引擎 TCP 协议无 shell op，而此命令必须 shell/root 身份。
     * 每次完整走 TLS+auth+root 提权（秒级），调用方须放后台线程。
     */
    public static String runShellOnce(String cmd, AdbClient.Log log) throws Exception {
        // v2.16：连接过程日志（候选端口/TLS/握手/认证）缓冲收集——
        // 成功即丢弃（避免每次 root ls/清理刷一串重复连接日志），仅失败时整体输出
        final java.util.List<String> buf = new java.util.ArrayList<>();
        AdbClient.Log quiet = msg -> {
            if (msg != null) {
                synchronized (buf) {
                    buf.add(msg);
                }
            }
        };
        AdbClient adb;
        try {
            adb = connectRooted(quiet);
        } catch (Exception e) {
            if (log != null) {
                synchronized (buf) {
                    for (String s : buf) {
                        log.log(s);
                    }
                }
                log.log("✗ ADB 连接失败: " + e.getMessage());
            }
            throw e;
        }
        try {
            return adb.shell(cmd, 8000);
        } catch (Exception e) {
            if (log != null) {
                synchronized (buf) {
                    for (String s : buf) {
                        log.log(s);
                    }
                }
                log.log("✗ shell 执行失败: " + e.getMessage());
            }
            throw e;
        } finally {
            try {
                adb.close();
            } catch (Throwable ignore) {
            }
        }
    }
}
