package com.example.vehiclespeed;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v1.48 root 引擎入口（app_process 拉起，经内置 ADB 自提权，等价 Shizuku root UserService）：
 *
 *   1. 构造 RootVehicleService（HAL 三级策略 + 规则引擎自动启动 + 播放/播报 sink 齐活，
 *      规则从 /data/local/tmp/vehicle_rules.json 磁盘恢复——与 Shizuku 通道完全同一套）；
 *   2. 监听 127.0.0.1:15730，JSON 行协议承载 IVehicleBridge 全部方法（String 进出不变，
 *      BridgeBinder/RootVehicleService 零改动）；
 *   3. 回调方向：属性/按键事件 fire-and-forget 推送；播放/播报走同步请求-响应
 *      （引擎动作线程在 SockCb.onPlay/onTts 内等 App 回 ret，语义与 binder 直调一致）。
 *
 * 进程生命周期独立于 App（daemon=true 常驻语义）；hello 令牌来自环境变量
 * VS_TOKEN（拉起命令注入，不在 ps/cmdline 暴露），防止其他 App 抢连控制车机。
 */
public final class EngineMain {

    static final int PORT = 15730;
    /** 引擎协议版本（对应 Shizuku 通道 buildUserServiceArgs().version=25 的等位自增） */
    public static final int ENGINE_VERSION = 26;
    /** v3.56 活跃宽限：现有客户端空闲低于该值视为存活，拒绝新连接而非顶掉。
     *  活跃客户端 v3.54 起每 30s 必有一次探活 info + 事件流量，40s 取足余量。 */
    static final long ACTIVE_GRACE_MS = 40_000L;

    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
                Trace.write("EngineMain 未捕获异常(" + t.getName() + "): " + e));
        String token = System.getenv("VS_TOKEN");
        Trace.write("EngineMain 启动 uid=" + android.os.Process.myUid()
                + " pid=" + android.os.Process.myPid()
                + " token=" + (token != null && token.length() >= 16 ? "就绪" : "缺失"));
        if (token == null || token.length() < 16) {
            System.exit(2);
            return;
        }
        final RootVehicleService svc;
        try {
            svc = new RootVehicleService();
        } catch (Throwable t) {
            Trace.write("RootVehicleService 构造失败: " + t);
            System.exit(3);
            return;
        }
        try {
            new EngineServer(token, svc).run();
        } catch (Throwable t) {
            Trace.write("EngineServer 异常退出: " + t);
            System.exit(4);
        }
    }

    // ---------------- 引擎侧 socket 服务 ----------------

    static final class EngineServer {

        private final String token;
        private final RootVehicleService svc;
        private final SockCb cb = new SockCb(this);
        private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
            Thread t = new Thread(r, "vs-dispatch");
            t.setDaemon(true);
            return t;
        });
        private final AtomicLong reqSeq = new AtomicLong();
        private final ConcurrentHashMap<Long, PendingBool> reqPend = new ConcurrentHashMap<>();
        private volatile LineSocket active;
        /** v3.56：active 槽最近一次收到数据的时刻（ uptime 无关，用墙钟） */
        private volatile long activeLastData;
        private volatile boolean running = true;

        EngineServer(String token, RootVehicleService svc) {
            this.token = token;
            this.svc = svc;
        }

        void run() throws Exception {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("127.0.0.1", PORT), 2);
            Trace.write("引擎监听 127.0.0.1:" + PORT + "（协议 v" + ENGINE_VERSION + "）");
            while (running) {
                Socket s;
                try {
                    s = ss.accept();
                } catch (Exception e) {
                    break;
                }
                final Socket sock = s;
                new Thread(() -> handle(sock), "vs-client").start();
            }
        }

        private void handle(Socket s) {
            LineSocket ls = null;
            boolean welcomed = false;
            try {
                s.setTcpNoDelay(true);
                ls = new LineSocket(s);
                s.setSoTimeout(5000);
                String hello = ls.readLine();
                if (hello == null) {
                    return;
                }
                JSONObject h = new JSONObject(hello);
                if (!token.equals(h.optString("token"))) {
                    Trace.write("引擎：连接令牌校验失败，拒绝");
                    try {
                        ls.writeLine("{\"t\":\"bye\",\"e\":\"bad token\"}");
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                // 认证通过：接管 active 槽（App 重开场景顶掉旧连接）
                LineSocket old = active;
                long idle = old == null || old == ls
                        ? Long.MAX_VALUE
                        : System.currentTimeMillis() - activeLastData;
                if (old != null && old != ls && idle < ACTIVE_GRACE_MS) {
                    // v3.56 防互踢：现有客户端仍在活跃期（v3.54 起每 ≤30s 有探活流量），
                    // 新连接一律拒绝而非顶掉——双进程/残留实例从此无法互踢成死循环，
                    // 新连接方收到 bye 后由其看门狗退避重试，待现役方真正死亡再接管。
                    Trace.write("引擎：拒绝新客户端(pid=" + h.optInt("pid")
                            + ")，现有客户端活跃（空闲 " + idle + "ms）");
                    try {
                        ls.writeLine("{\"t\":\"bye\",\"e\":\"engine busy: another client active\"}");
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                active = ls;
                activeLastData = System.currentTimeMillis();
                if (old != null && old != ls) {
                    // 空闲超宽限期 = 半开死链，正常接管
                    Trace.write("引擎：新客户端(pid=" + h.optInt("pid") + ")接入，旧连接空闲 "
                            + idle + "ms（超宽限，判定死链），顶掉");
                    try {
                        old.close();
                    } catch (Throwable ignored) {
                    }
                }
                JSONObject w = new JSONObject();
                w.put("t", "welcome");
                w.put("v", ENGINE_VERSION);
                w.put("uid", android.os.Process.myUid());
                w.put("pid", android.os.Process.myPid());
                ls.writeLine(w.toString());
                s.setSoTimeout(0);
                welcomed = true;
                // welcome 后自动挂载事件回调通道（BridgeBinder.appCb）——
                // 按键捕获等引擎功能依赖该回调；不再依赖 App 侧 subscribe 的时序
                try {
                    String sr = svc.subscribe("[]", cb);
                    Trace.write("事件通道自动挂载: " + sr);
                } catch (Throwable t) {
                    Trace.write("事件通道自动挂载失败: " + t);
                }
                Trace.write("App 已连接（引擎通道就绪，客户端 pid="
                        + h.optInt("pid") + "）");
                while (running) {
                    String line = ls.readLine();
                    if (line == null) {
                        break;
                    }
                    activeLastData = System.currentTimeMillis(); // v3.56：活跃度打点
                    handleLine(ls, line);
                }
            } catch (Throwable t) {
                // 连接断开/异常：等下一次 accept
            } finally {
                if (active == ls) {
                    active = null;
                }
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
                if (welcomed) {
                    Trace.write("App 连接断开（引擎继续运行）");
                }
            }
        }

        private void handleLine(final LineSocket ls, String line) {
            try {
                JSONObject o = new JSONObject(line);
                String t = o.optString("t");
                if ("call".equals(t)) {
                    final long id = o.optLong("id");
                    final String m = o.optString("m");
                    final JSONArray a = o.optJSONArray("a");
                    pool.execute(() -> {
                        String resp;
                        try {
                            JSONObject r = new JSONObject();
                            r.put("t", "ret");
                            r.put("id", id);
                            r.put("r", dispatch(m, a));
                            resp = r.toString();
                        } catch (Throwable e) {
                            String emsg = String.valueOf(e.getMessage());
                            try {
                                JSONObject r = new JSONObject();
                                r.put("t", "ret");
                                r.put("id", id);
                                r.put("e", emsg);
                                resp = r.toString();
                            } catch (Throwable t2) {
                                resp = "{\"t\":\"ret\",\"id\":" + id + ",\"e\":\"内部错误\"}";
                            }
                        }
                        try {
                            ls.writeLine(resp);
                        } catch (Throwable ignored) {
                        }
                    });
                } else if ("ret".equals(t)) {
                    // App 对引擎 req（onPlay/onTts）的响应
                    PendingBool p = reqPend.remove(o.optLong("id"));
                    if (p != null) {
                        p.complete(o.optBoolean("r"));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        /** IVehicleBridge 方法分发（与 BridgeBinder 语义 1:1；callback 参数注入 SockCb） */
        private String dispatch(String m, JSONArray a) throws Exception {
            if ("getMode".equals(m)) return svc.getMode();
            if ("setMode".equals(m)) return svc.setMode((int) a.getLong(0));
            if ("getRawProp".equals(m)) return svc.getRawProp(a.getLong(0), (int) a.getLong(1));
            if ("info".equals(m)) return svc.info();
            if ("subscribe".equals(m)) return svc.subscribe(a.getString(0), cb);
            if ("unsubscribe".equals(m)) return svc.unsubscribe();
            if ("writeProp".equals(m)) return svc.writeProp(a.getLong(0), (int) a.getLong(1), a.getString(2));
            if ("audioExec".equals(m)) return svc.audioExec(a.getString(0), a.getString(1));
            if ("startEngine".equals(m)) return svc.startEngine();
            if ("stopEngine".equals(m)) return svc.stopEngine();
            if ("engineStatus".equals(m)) return svc.engineStatus();
            if ("addRule".equals(m)) return svc.addRule(a.getString(0));
            if ("removeRule".equals(m)) return svc.removeRule(a.getString(0));
            if ("setRuleEnabled".equals(m)) return svc.setRuleEnabled(a.getString(0), a.getBoolean(1));
            if ("listRules".equals(m)) return svc.listRules();
            if ("triggerRule".equals(m)) return svc.triggerRule(a.getString(0));
            if ("startKeyCapture".equals(m)) return svc.startKeyCapture();
            if ("stopKeyCapture".equals(m)) return svc.stopKeyCapture();
            // v2.51 文件服务：引擎 root 进程直读文件系统（回放列表/删除，免 adb）
            if ("fsFind".equals(m)) {
                return svc.fsFind(a.getString(0), (int) a.getLong(1), a.getString(2));
            }
            if ("fsRm".equals(m)) return svc.fsRm(a.getString(0), a.getString(1));
            if ("shell".equals(m)) return svc.shell(a.getString(0));
            // v3.59 工具页测试功能：AVAS 限速解除（引擎侧循环，纯手动不持久）。
            // start 带循环间隔毫秒参数（App 解除时传一次，循环内零读取）
            if ("avasLimiterStart".equals(m)) {
                long itv = (a != null && a.length() > 0) ? a.optLong(0, 1000L) : 1000L;
                return AvasLimiter.start(itv);
            }
            if ("avasLimiterStop".equals(m)) return AvasLimiter.stop();
            if ("avasLimiterStatus".equals(m)) return AvasLimiter.status();
            // v3.73 PAVAS 真值：tinymix Avas_Speaker_Source 读/写（快捷卡对齐硬件状态）
            if ("pavasGet".equals(m)) return PavasCtl.status();
            // v3.96 全局变量管理（App 经 rawCall 调；规则执行侧直接读写 VarStore）
            if ("varList".equals(m)) return RuleEngine.VarStore.listJson();
            if ("varSet".equals(m)) {
                String nm = (a != null && a.length() > 0) ? a.optString(0, "") : "";
                int vv = (a != null && a.length() > 1) ? (int) a.optLong(1, 0) : 0;
                return RuleEngine.VarStore.set(nm, vv);
            }
            if ("varDel".equals(m)) {
                String nm = (a != null && a.length() > 0) ? a.optString(0, "") : "";
                return RuleEngine.VarStore.del(nm);
            }
            if ("pavasSet".equals(m)) {
                int v = (a != null && a.length() > 0) ? (int) a.optLong(0, 0) : 0;
                return PavasCtl.write(v);
            }
            if ("destroy".equals(m)) {
                // 先回包再退场（System.exit 会直接断流）
                new Thread(() -> {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException ignored) {
                    }
                    Trace.write("destroy() -> 引擎进程退出");
                    System.exit(0);
                }, "vs-exit").start();
                return "{}";
            }
            throw new Exception("未知方法: " + m);
        }

        // ---- 引擎 -> App 同步请求（SockCb 调入） ----

        boolean requestFromApp(String m, Object[] a, long timeoutMs) {
            LineSocket ls = active;
            if (ls == null) {
                return false;
            }
            long id = reqSeq.incrementAndGet();
            PendingBool p = new PendingBool();
            reqPend.put(id, p);
            try {
                JSONObject o = new JSONObject();
                o.put("t", "req");
                o.put("id", id);
                o.put("m", m);
                JSONArray arr = new JSONArray();
                for (Object x : a) {
                    arr.put(x == null ? JSONObject.NULL : x);
                }
                o.put("a", arr);
                ls.writeLine(o.toString());
            } catch (Throwable t) {
                reqPend.remove(id);
                return false;
            }
            boolean ok = p.await(timeoutMs);
            reqPend.remove(id);
            return ok && p.value;
        }

        void pushEvent(String json) {
            LineSocket ls = active;
            if (ls == null) {
                return;
            }
            try {
                ls.writeLine(json);
            } catch (Throwable ignored) {
            }
        }

        /** 引擎等 App 响应的同步闸门 */
        static final class PendingBool {
            boolean value;
            private boolean done;

            synchronized void complete(boolean v) {
                value = v;
                done = true;
                notifyAll();
            }

            synchronized boolean await(long timeoutMs) {
                long end = System.currentTimeMillis() + timeoutMs;
                while (!done) {
                    long remain = end - System.currentTimeMillis();
                    if (remain <= 0) {
                        break;
                    }
                    try {
                        wait(remain);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                return done;
            }
        }
    }

    /** 引擎侧 IVehicleEventCallback 适配器：事件推送 + 播放/播报同步请求 */
    static final class SockCb extends IVehicleEventCallback.Stub {

        private final EngineServer srv;

        SockCb(EngineServer srv) {
            this.srv = srv;
        }

        @Override
        public void onEvent(String json) {
            if (json == null) {
                return;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("t", "ev");
                o.put("d", json);
                srv.pushEvent(o.toString());
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean onPlay(String path, int usage) {
            boolean r = srv.requestFromApp("onPlay", new Object[]{path, usage}, 20_000);
            Trace.write("onPlay(" + path + "," + usage + ") -> " + r);
            return r;
        }

        @Override
        public boolean onTts(String text, int priority) {
            boolean r = srv.requestFromApp("onTts", new Object[]{text, priority}, 20_000);
            Trace.write("onTts(" + text + ",P" + priority + ") -> " + r);
            return r;
        }
    }
}
