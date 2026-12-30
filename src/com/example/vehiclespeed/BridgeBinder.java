package com.example.vehiclespeed;

import android.os.IBinder;
import android.os.RemoteException;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// 可复用的 AIDL 桥接实现：本地 Service 与 Shizuku root Service 共用同一套 HAL 逻辑，
// 内部把 VehicleHal 的调用结果以 JSON(String) 回传（驾驶模式 + 通用原始属性）。
public class BridgeBinder extends IVehicleBridge.Stub {

    protected final VehicleHal hal;

    // 音频域 HAL（IHzAudioControl）：与车控域平行共存于同一进程
    protected final AudioHal audioHal;

    // 规则引擎（v1.26 P1）：由宿主 Service 创建并 attach，生命周期独立于 App 连接
    protected RuleEngine engine;

    // 订阅事件转发：HAL 回调线程（HIDL binder 线程池）不直接 transact 回 App，
    // 先丢进单线程 executor，避免 App 处理慢时阻塞 HAL 回调线程。
    private volatile ExecutorService evExec;
    private volatile IVehicleEventCallback appCb;
    private volatile IBinder.DeathRecipient appDeath;
    // App 侧 HAL 监听句柄（v1.26 多路订阅：listener 即退订 key，与引擎订阅互不干扰）
    private volatile HalEventListener appListener;

    public BridgeBinder(VehicleHal hal) {
        this(hal, null);
    }

    public BridgeBinder(VehicleHal hal, AudioHal audioHal) {
        this.hal = hal;
        this.audioHal = audioHal;
    }

    @Override
    public String getMode() {
        try {
            int m = hal.getDriveMode();
            return "{\"mode\":" + m + ",\"label\":" + label(m) + "}";
        } catch (Exception e) {
            return err(e);
        }
    }

    @Override
    public String setMode(int mode) {
        try {
            hal.setDriveMode(mode);
            return "{\"set\":" + mode + ",\"label\":" + label(mode) + "}";
        } catch (Exception e) {
            return err(e);
        }
    }

    @Override
    public String getRawProp(long propId, int areaId) {
        try {
            return hal.getRawProp(propId, areaId);
        } catch (Exception e) {
            return err(e);
        }
    }

    @Override
    public String writeProp(long propId, int areaId, String valuesJson) {
        try {
            String r = hal.writeProp(propId, areaId, valuesJson);
            if (r != null && r.contains("\"ok\":true")) {
                // v3.63：登记供规则「开关取反」判断（int32 写入才登记；解析失败静默跳过）
                try {
                    String v = RuleEngine.firstArrVal(
                            valuesJson == null ? "" : valuesJson, "int32");
                    if (v != null) {
                        WriteRegistry.veh(propId, areaId,
                                (int) Double.parseDouble(v));
                    }
                } catch (Throwable ignored) {
                }
            }
            return r;
        } catch (Exception e) {
            return err(e);
        }
    }

    // Shizuku server 的销毁约定：空实现（root 进程子类会 override 成 System.exit）
    @Override
    public void destroy() {
    }

    // 环境探测：hal 类型在服务端进程内判断
    // real=真实 HIDL 已连接；mock=无 HAL 用模拟数据；failing=HAL 初始化失败（调用会报错）
    @Override
    public String info() {
        String type;
        if (hal instanceof RealVehicleHal) {
            type = "real";
        } else if (hal instanceof MockVehicleHal) {
            type = "mock";
        } else {
            type = "failing";
        }
        String audio = audioHal == null ? "none" : audioHal.status();
        return "{\"hal\":\"" + type + "\",\"audio\":\"" + audio
                + "\",\"pid\":" + android.os.Process.myPid() + "}";
    }

    // 音频域（IHzAudioControl DSP HAL）读写分发，协议见 AudioHal.exec 注释
    @Override
    public String audioExec(String op, String arg) {
        try {
            if (audioHal == null) {
                return "{\"error\":\"音频域不可用\"}";
            }
            String r = audioHal.exec(op, arg);
            // v3.63：登记 audio set 写入（供规则「开关取反」判断；解析失败静默跳过）
            if ("set".equals(op) && r != null && r.contains("\"ok\":true")) {
                try {
                    int colon = arg == null ? -1 : arg.indexOf(':');
                    if (colon > 0) {
                        WriteRegistry.audio(arg.substring(0, colon).trim(),
                                (int) Double.parseDouble(arg.substring(colon + 1).trim()));
                    }
                } catch (Throwable ignored) {
                }
            }
            return r;
        } catch (Exception e) {
            return err(e);
        }
    }

    // ---------------- 规则引擎（v1.26 P1） ----------------

    /** 宿主 Service 在构造后挂载引擎（可随后 start；也可只挂载由 App 显式启动） */
    public void attachEngine(RuleEngine e) {
        this.engine = e;
    }

    @Override
    public String startEngine() {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.start();
    }

    @Override
    public String stopEngine() {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.stop();
    }

    @Override
    public String engineStatus() {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.status();
    }

    // ---------------- 规则管理（v1.27 P2：自建工作流） ----------------

    @Override
    public String addRule(String ruleJson) {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.addRule(ruleJson);
    }

    @Override
    public String removeRule(String name) {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.removeRule(name);
    }

    @Override
    public String setRuleEnabled(String name, boolean enabled) {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.setRuleEnabled(name, enabled);
    }

    @Override
    public String listRules() {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.listRules();
    }

    // v1.37 手动触发（快捷任务卡）
    @Override
    public String triggerRule(String name) {
        return engine == null
                ? "{\"error\":\"引擎未挂载（此通道不支持自动化）\"}"
                : engine.triggerRule(name);
    }

    /**
     * 引擎 → App 异步推送（RuleEngine.setNotifySink 注入点）。
     * 复用 evExec 单线程转发，避免阻塞引擎动作线程与 HAL 回调线程；
     * 用于开关取反状态同步、外放真值同步与 stopplay 通知。App 回调未注册时静默跳过。
     */
    public void pushToApp(String json) {
        if (json == null) {
            return;
        }
        final IVehicleEventCallback cb = appCb;
        final ExecutorService ex = evExec;
        if (cb == null || ex == null || ex.isShutdown()) {
            return;
        }
        try {
            ex.execute(() -> {
                try {
                    cb.onEvent(json);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 按键捕获（v1.45：引擎 evdev 直读） ----------------

    /**
     * 开启按键捕获：引擎把下一个按下事件的扫描码经 appCb.onEvent 推送
     * {"t":"keycap","code":N}。App 侧 handleEvent 的捕获态分支消费。
     */
    @Override
    public String startKeyCapture() {
        if (engine == null) {
            return "{\"error\":\"引擎未挂载\"}";
        }
        final IVehicleEventCallback cb = appCb;
        if (cb == null) {
            return "{\"error\":\"App 回调未注册\"}";
        }
        try {
            String r = engine.startKeyCapture(code -> {
                try {
                    IVehicleEventCallback c = appCb;
                    if (c != null) {
                        c.onEvent("{\"t\":\"keycap\",\"code\":" + code + "}");
                    }
                } catch (Throwable ignored) {
                }
            });
            return r == null ? "{\"ok\":true}" : "{\"error\":\"" + r + "\"}";
        } catch (Throwable t) {
            return "{\"error\":\"" + t.getMessage() + "\"}";
        }
    }

    @Override
    public String stopKeyCapture() {
        if (engine != null) {
            try {
                engine.stopKeyCapture();
            } catch (Throwable ignored) {
            }
        }
        return "{\"ok\":true}";
    }

    // ---------------- 播放（v1.40：App 进程代播） ----------------

    /**
     * v1.40：引擎的本地播放动作经此转发给 App 进程执行。
     * root 引擎进程不再直接碰 MediaPlayer——它对 /storage/emulated/0 的 FUSE
     * 视图无读权限（prepare 必失败），且受限上下文操作媒体栈可把进程搞崩
     * （表现为「执行后没声音、再点提示服务未连接」）。App 进程有正常存储权限
     * 与媒体栈，由它播放并同步返回结果。引擎在动作线程内同步等待本方法。
     */
    public String requestAppPlaySink(String path, int usage) {
        IVehicleEventCallback cb = appCb;
        if (cb == null) {
            return "{\"error\":\"App 播放回调未就绪（保持 App 打开）\"}";
        }
        try {
            boolean ok = cb.onPlay(path, usage);
            return ok ? "{\"ok\":true,\"play\":\"started\",\"via\":\"app\"}"
                      : "{\"error\":\"App 端播放失败（文件/权限/通道）\"}";
        } catch (Throwable t) {
            return "{\"error\":\"播放回调异常: " + t.getMessage() + "\"}";
        }
    }

    /**
     * v1.47：引擎的 TTS 播报动作经此转发给 App 进程执行（App 绑定车机语音服务
     * com.aispeech.lyra.adapter/AISpeechServices，思必驰 SDK 发起播报）。
     * root 引擎进程自己 bind：无正常应用上下文/主 Looper，风险不可控；
     * App 进程是 SDK 的设计目标环境。引擎动作线程内同步等待本方法返回。
     */
    public String requestAppTtsSink(String text, int priority) {
        IVehicleEventCallback cb = appCb;
        if (cb == null) {
            return "{\"error\":\"App 播报回调未就绪（保持 App 打开）\"}";
        }
        try {
            boolean ok = cb.onTts(text, priority);
            return ok ? "{\"ok\":true,\"tts\":\"spoken\",\"via\":\"app\"}"
                      : "{\"error\":\"App 端 TTS 失败（语音服务/通道）\"}";
        } catch (Throwable t) {
            return "{\"error\":\"TTS 回调异常: " + t.getMessage() + "\"}";
        }
    }

    static String label(int m) {
        switch (m) {
            case 1: return "\"节能\"";
            case 2: return "\"运动\"";
            case 3: return "\"舒适\"";
            default: return "\"" + m + "\"";
        }
    }

    // ---------------- 订阅：HAL 事件 -> IVehicleEventCallback 反向回调 ----------------

    @Override
    public synchronized String subscribe(String propsJson, final IVehicleEventCallback cb) {
        try {
            if (cb == null) {
                return "{\"error\":\"callback 为空\"}";
            }
            stopForwarding();
            cleanupCallback();
            appCb = cb;
            evExec = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ev-forward");
                t.setDaemon(true);
                return t;
            });
            // App 进程退出/崩溃 -> binder 死亡 -> 自动退订，防止 HAL 侧订阅泄漏
            final IBinder b = cb.asBinder();
            IBinder.DeathRecipient dr = () -> {
                try {
                    HalEventListener l = appListener;
                    if (l != null) {
                        hal.unsubscribe(l);
                    }
                } catch (Throwable ignored) {
                }
                stopForwarding();
            };
            appDeath = dr;
            try {
                b.linkToDeath(dr, 0);
            } catch (Throwable ignored) {
            }
            // v1.40：空属性列表 = 仅注册回调不订阅 HAL（App 连上即挂播放/事件通道，
            // 手动触发规则不订阅属性也需要这条回调通道来代播音频）
            if (propsJson != null && propsJson.trim().equals("[]")) {
                return "{\"ok\":true,\"count\":0,\"idle\":true}";
            }
            final HalEventListener listener = json -> {
                ExecutorService ex = evExec;
                if (ex == null || ex.isShutdown()) {
                    return;
                }
                try {
                    ex.execute(() -> {
                        try {
                            cb.onEvent(json);
                        } catch (Throwable ignored) {
                        }
                    });
                } catch (Throwable ignored) {
                }
            };
            // v3.23：覆盖前先退订旧 listener——此前旧 listener 泄漏在 hal.subs 里
            // 持续转发（事件重复/订阅累积）。hal 自身支持多订阅，这里只保证
            // "App 槽唯一"：空订阅（[]）不退旧（重连挂通道场景，保留续命语义）
            HalEventListener old = appListener;
            appListener = listener;
            if (old != null) {
                try {
                    hal.unsubscribe(old);
                } catch (Throwable ignored) {
                }
            }
            return hal.subscribe(propsJson, listener);
        } catch (Exception e) {
            return err(e);
        }
    }

    @Override
    public synchronized String unsubscribe() {
        try {
            cleanupCallback();
            stopForwarding();
            HalEventListener l = appListener;
            appListener = null;
            return l == null
                    ? "{\"ok\":true,\"msg\":\"no-sub\"}"
                    : hal.unsubscribe(l);
        } catch (Exception e) {
            return err(e);
        }
    }

    private void cleanupCallback() {
        IVehicleEventCallback cb = appCb;
        IBinder.DeathRecipient dr = appDeath;
        appCb = null;
        appDeath = null;
        if (cb != null && dr != null) {
            try {
                cb.asBinder().unlinkToDeath(dr, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    private void stopForwarding() {
        ExecutorService ex = evExec;
        evExec = null;
        if (ex != null) {
            ex.shutdownNow();
        }
    }

    private String err(Exception e) {
        return "{\"error\":\"" + e.getMessage() + "\"}";
    }

    // ---- v2.51 引擎文件服务（回放列表/删除）：root 进程不受 sdcardfs readdir 拦截 ----

    @Override
    public String fsFind(String rootsJson, int maxDepth, String extsJson) {
        try {
            org.json.JSONArray roots = new org.json.JSONArray(rootsJson);
            org.json.JSONArray exts = new org.json.JSONArray(extsJson);
            org.json.JSONArray out = new org.json.JSONArray();
            for (int i = 0; i < roots.length(); i++) {
                walk(new java.io.File(roots.getString(i)), 0, maxDepth, exts, out);
            }
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("ok", true);
            o.put("files", out);
            return o.toString();
        } catch (Exception e) {
            return err(e);
        }
    }

    /** 递归枚举（含扩展名过滤与零长文件排除；listFiles 为 null 静默跳过） */
    private void walk(java.io.File f, int depth, int maxDepth,
                      org.json.JSONArray exts, org.json.JSONArray out) {
        if (f == null || depth > maxDepth) {
            return;
        }
        java.io.File[] kids = f.listFiles();
        if (kids == null) {
            return; // 目录不存在/readdir 被拒（非 root 环境）
        }
        for (java.io.File k : kids) {
            if (k.isDirectory()) {
                // v2.54：目录也输出（dir:true）——互传/终端浏览需要子目录名；
                // 回放侧用 isFile() 过滤，目录条目自动忽略，兼容无损
                try {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("p", k.getAbsolutePath());
                    o.put("dir", true);
                    o.put("m", k.lastModified());
                    out.put(o);
                } catch (Exception ignored) {
                }
                if (depth + 1 <= maxDepth) {
                    walk(k, depth + 1, maxDepth, exts, out);
                }
                continue;
            }
            if (k.length() <= 0) {
                continue;
            }
            if (exts.length() > 0) {
                String n = k.getName();
                boolean hit = false;
                for (int i = 0; i < exts.length(); i++) {
                    if (n.endsWith(exts.optString(i))) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    continue;
                }
            }
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("p", k.getAbsolutePath());
                o.put("s", k.length());
                o.put("m", k.lastModified());
                out.put(o);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public String fsRm(String path, String rootsJson) {
        try {
            java.io.File f = new java.io.File(path);
            String abs = f.getCanonicalPath();
            org.json.JSONArray roots = new org.json.JSONArray(rootsJson);
            boolean allowed = false;
            for (int i = 0; i < roots.length(); i++) {
                String root = new java.io.File(roots.getString(i)).getCanonicalPath();
                if (root.equals("/")) {
                    allowed = true; // v2.87：根目录授权（否则 root+"/"+sep="//" 永不匹配）
                    break;
                }
                if (abs.equals(root) || abs.startsWith(root + java.io.File.separator)) {
                    allowed = true;
                    break;
                }
            }
            if (!allowed) {
                return "{\"error\":\"路径不在授权根内\"}";
            }
            if (f.isDirectory()) {
                deleteRecursive(f);
            } else if (!f.delete()) {
                return "{\"error\":\"删除失败\"}";
            }
            return "{\"ok\":true}";
        } catch (Exception e) {
            return err(e);
        }
    }

    private void deleteRecursive(java.io.File f) {
        java.io.File[] kids = f.listFiles();
        if (kids != null) {
            for (java.io.File k : kids) {
                if (k.isDirectory()) {
                    deleteRecursive(k);
                } else {
                    k.delete();
                }
            }
        }
        f.delete();
    }

    // ---- v2.52 引擎通用 shell（收编 adb 依赖：相机 uid 保险/媒体暂停等）----

    @Override
    public String shell(String cmd) {
        try {
            Trace.write("bridge shell: " + cmd); // 每条留痕，出问题可溯
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = p.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 64 * 1024) {
                    break; // 输出异常保护
                }
            }
            boolean done = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return "{\"error\":\"shell 超时(30s)\"}";
            }
            String out = bos.toString("UTF-8");
            if (out.length() > 4000) {
                out = out.substring(0, 4000);
            }
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("ok", true);
            o.put("exit", p.exitValue());
            o.put("out", out);
            return o.toString();
        } catch (Exception e) {
            return err(e);
        }
    }
}
