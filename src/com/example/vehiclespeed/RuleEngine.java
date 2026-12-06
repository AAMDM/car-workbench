package com.example.vehiclespeed;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 规则引擎（P5，运行在 root UserService 进程内）。
 *
 * 相对 P4 的变化：
 *   - 防乒乓环（P5）：引擎写动作成功后登记 (prop,area,value)，
 *     由此写入产生的事件回声在 2s 窗口内被吞掉、不再触发规则评估
 *     （否则「A=1 → 写A=2」「A=2 → 写A=1」这类规则会无限乒乓）；
 *   - 规则冷却（P5）：规则级 cooldownMs，触发后窗口内重复满足的事件静默跳过
 *     （防高频属性把执行队列刷爆）。
 *
 * P4 特性（不变）：
 *   - 动作序列：Action 三形态——vehicle 写 / audio 写 / delay 延时，
 *     规则的 actions[] 按序串行执行（v3.94 编辑器动态行不限步数；引擎上限 32 步防呆）；
 *   - 失败重试：规则级 retry（0~5），写动作失败后间隔 500ms 重试至多 N 次；
 *   - 动作执行独立串行队列（单线程 actExec）：多步+延时不再占用 HAL 回调线程，
 *     多规则同时触发也不会交错写入；条件评估随动作一起进队列（边缘触发语义不变）。
 *
 * 更早的不变特性：
 *   - 触发比较符 eq/ne/gt/lt/range；条件 eq/ne/gt/lt 全 AND；
 *   - 订阅按启用规则触发属性并集自动重建；磁盘持久化自动恢复；
 *   - daemon 常驻：App 被杀不影响引擎。
 */
public class RuleEngine {

    // ---------------- v1.43 方向盘按键触发 ----------------

    /**
     * VehicleProperty.HW_KEY_INPUT（0x11410a10）。
     * INT32_VEC|GLOBAL|ON_CHANGE，int32Values = [action, keycode, display, repeat]：
     *   action: 0=按下(ACTION_DOWN) 1=抬起(ACTION_UP)
     *   keycode: Android KeyEvent keycode（车机方向盘多为厂商自定义码段）
     *   display / repeat: 忽略（repeat>0 为长按自动重复，不重复触发）
     * InputHalService 侧多订阅不冲突（HIDL 属性允许多 client 并行订阅，旁路不拦截）。
     */
    public static final long PROP_HW_KEY_INPUT = 289475088L;

    // ---------------- v1.45 方向盘按键 evdev 直读 ----------------

    // evdev 监听（懒创建，start 幂等；失败不影响引擎，错误见引擎记录）
    private EvdevKeyMonitor keyMonitor;
    // 一次性按键捕获 sink（App 编辑器捕获请求；收到第一个按下事件即消费并清空）
    private volatile java.util.function.IntConsumer keyCaptureSink;

    /**
     * App 编辑器捕获请求：把下一个按下事件的扫描码经 sink 回调（evdev 线程）。
     * @return null=成功；非 null=错误描述（evdev 不可用）
     */
    public synchronized String startKeyCapture(java.util.function.IntConsumer sink) {
        if (keyMonitor == null) {
            keyMonitor = new EvdevKeyMonitor();
        }
        String r = keyMonitor.start(this::onEvdevKey);
        if (r != null) {
            return r;
        }
        this.keyCaptureSink = sink;
        return null;
    }

    /** 取消捕获 */
    public synchronized void stopKeyCapture() {
        keyCaptureSink = null;
    }

    /** evdev 按下沿入口：先转发捕获，再合成 HW_KEY_INPUT 事件走完整规则链（零迁移） */
    private void onEvdevKey(int code) {
        java.util.function.IntConsumer sink = keyCaptureSink;
        if (sink != null) {
            keyCaptureSink = null;
            try {
                sink.accept(code);
            } catch (Throwable ignored) {
            }
        }
        onEvent("{\"t\":\"ev\",\"prop\":" + PROP_HW_KEY_INPUT + ",\"areaId\":0,"
                + "\"int32\":[0," + code + ",0,0],\"float\":[]}");
    }

    /**
     * v3.68 按键屏蔽状态刷新：存在「已启用的按键触发规则且勾选屏蔽」→ EVIOCGRAB；
     * 否则释放。规则增删/启停/引擎启停后调用（调用方须持锁）。
     */
    private void refreshKeyGrab() {
        // v3.74 按键屏蔽功能下线（实测原车按键被独占后注入媒体键依然无效，
        // 与媒体控制一并移除；保留方法骨架避免调用点连锁改动，恒不抓取并主动释放）
        if (keyMonitor == null) {
            return;
        }
        String err = keyMonitor.setGrab(false);
        record("按键屏蔽: 功能已下线" + (err == null ? "（已释放）" : "，释放失败 " + err));
    }

    // ---------------- 规则模型 ----------------

    /** 条件：某车控属性当前值与 value 按 op 比较，全部通过才放行 */
    static final class Cond {
        final String label;
        final long prop;
        final String op;    // eq/ne/gt/lt
        final int value;
        final int value2;
        /** v3.96 变量引用：非空时比较「属性值 与 变量当前值」（value 忽略；区间= 变量值~value2） */
        final String ref;
        /** v3.99 左值变量：非空时比较「变量当前值 与 右值」（prop 忽略），即直接判断变量本身 */
        final String lv;

        Cond(String label, long prop, String op, int value, int value2) {
            this(label, prop, op, value, value2, null);
        }

        Cond(String label, long prop, String op, int value, int value2, String ref) {
            this(label, prop, op, value, value2, ref, null);
        }

        Cond(String label, long prop, String op, int value, int value2, String ref, String lv) {
            this.label = label;
            this.prop = prop;
            this.op = op;
            this.value = value;
            this.value2 = value2;
            this.ref = ref;
            this.lv = lv == null || lv.isEmpty() ? null : lv;
        }
    }

    /** v3.99 条件左值读取：lv 非空取变量当前值（无该变量按 0），否则实时读属性 */
    private int condLhs(Cond c) throws Exception {
        if (c.lv != null) {
            return VarStore.get(c.lv);
        }
        return readIntProp(c.prop);
    }

    /** v3.96 条件比较右值：带 ref 取变量当前值（无该变量按 0），否则用条件常量 */
    private static int condRhs(Cond c) {
        if (c.ref != null && c.ref.length() > 1) {
            return VarStore.get(c.ref.substring(1));
        }
        return c.value;
    }

    /**
     * 动作四形态：vehicle 写 / audio 写 / delay 延时 / play 本地播放音频（v1.37）
     * play 用安卓原生 MediaPlayer（root 进程内），usage 选路由通道：
     * 1=媒体(USAGE_MEDIA) 5=提示(USAGE_NOTIFICATION)——车机按 usage 音量组混音。
     */
    static final class Action {
        static final String T_VEHICLE = "vehicle";
        static final String T_AUDIO = "audio";
        static final String T_DELAY = "delay";
        static final String T_PLAY = "play";
        static final String T_SPEAK = "speak";
        /** v3.63 开关取反：method 字段存目标 id（见 TOGGLES 表），ms 字段复用存限速解除间隔 */
        static final String T_TOGGLE = "toggle";
        /** v3.64 停止播放：停掉 App 侧循环播放与单次播放（场景退出收尾用） */
        static final String T_STOP = "stopplay";
        /** v3.68 媒体控制：method=next/prev/playpause，root 注入标准媒体键（路由当前媒体会话） */
        static final String T_MEDIA = "media";
        /** v3.96 全局变量：name=变量名，method 存 op（set/add/sub），value=操作数 */
        static final String T_VAR = "var";
        /** v3.106 打开应用：method=包名，root 引擎 monkey LAUNCHER 直启（悬浮球常用应用同款） */
        static final String T_APP = "app";
        /** v3.109 关闭应用：method=包名，root 引擎 am force-stop 强杀（悬浮球退出应用同款） */
        static final String T_KILL = "killapp";

        final String type;
        final long propId;   // vehicle
        final int area;      // vehicle
        final String method; // audio / var:op（set/add/sub）/ toggle:目标 id
        final int value;     // 写入值 / var:操作数
        final int ms;        // delay
        final String path;   // play：音频文件完整路径
        final int usage;     // play：AudioAttributes usage（1=媒体 5=提示）
        /** v3.96 var 动作的变量名；vehicle/audio 写入带 ref 时 null */
        final String name;
        /** v3.96 vehicle/audio 写入值引用变量：变量名（不含 @ 前缀），null=用 value */
        final String ref;

        private Action(String type, long propId, int area, String method, int value, int ms,
                       String path, int usage) {
            this(type, propId, area, method, value, ms, path, usage, null, null);
        }

        private Action(String type, long propId, int area, String method, int value, int ms,
                       String path, int usage, String name, String ref) {
            this.type = type;
            this.propId = propId;
            this.area = area;
            this.method = method;
            this.value = value;
            this.ms = ms;
            this.path = path;
            this.usage = usage;
            this.name = name;
            this.ref = ref;
        }

        static Action vehicle(long propId, int area, int value) {
            return new Action(T_VEHICLE, propId, area, null, value, 0, null, 0);
        }

        static Action audio(String method, int value) {
            return new Action(T_AUDIO, 0, 0, method, value, 0, null, 0);
        }

        static Action delay(int ms) {
            return new Action(T_DELAY, 0, 0, null, 0, Math.max(1, ms), null, 0);
        }

        static Action play(String path, int usage) {
            return play(path, usage, false);
        }

        /** v3.64：loop=true 循环播放（App 侧独立循环播放器，停止播放动作才停） */
        static Action play(String path, int usage, boolean loop) {
            return new Action(T_PLAY, 0, 0, null, 0, loop ? 1 : 0, path, usage);
        }

        /**
         * v1.47 TTS 语音播报：path 字段复用存播报文本，usage 字段复用存优先级
         * （0=P0 最高 ~ 3=P3，与车机语音 PrioritySpeakInfo.PRIORITY_V2_* 对应）。
         * 播报由 App 进程绑定车机语音服务（思必驰）执行，与 play 同一条 App 回调通道。
         */
        static Action speak(String text, int prio) {
            return new Action(T_SPEAK, 0, 0, null, 0, 0, text, prio);
        }

        /** v3.63 开关取反：method=目标 id，ms=限速解除时的循环间隔（其余目标忽略） */
        static Action toggle(String target, int intervalMs) {            return new Action(T_TOGGLE, 0, 0, target, 0, Math.max(1, intervalMs), null, 0);
        }

        /** v3.64 停止播放（stopplay）：无参数 */
        static Action stop() {
            return new Action(T_STOP, 0, 0, null, 0, 0, null, 0);
        }

        /** v3.68 媒体控制（media）：method 存动作名 next/prev/playpause */
        static Action media(String method) {
            return new Action(T_MEDIA, 0, 0, method, 0, 0, null, 0);
        }

        /** v3.96 全局变量动作：name=变量名，op=set/add/sub，value=操作数 */
        static Action var(String name, String op, int value) {
            return new Action(T_VAR, 0, 0, op, value, 0, null, 0, name, null);
        }

        /** v3.106 打开应用：method=包名 */
        static Action app(String pkg) {
            return new Action(T_APP, 0, 0, pkg, 0, 0, null, 0);
        }

        /** v3.109 关闭应用：method=包名 */
        static Action killApp(String pkg) {
            return new Action(T_KILL, 0, 0, pkg, 0, 0, null, 0);
        }

        /** v3.96 vehicle 写入但值取变量当前值（ref=变量名，不含 @） */
        static Action vehicleRef(long propId, int area, String ref) {
            return new Action(T_VEHICLE, propId, area, null, 0, 0, null, 0, null, ref);
        }

        /** v3.96 audio 写入值取变量当前值 */
        static Action audioRef(String method, String ref) {
            return new Action(T_AUDIO, 0, 0, method, 0, 0, null, 0, null, ref);
        }
    }

    // ---------------- v3.96 全局变量（跨规则、持久化，引擎侧单点存储） ----------------

    /**
     * 全局变量表：工作流动作「设变量/加/减」与条件/写入值 @引用 的数据源。
     * 存引擎 root 进程内存 + 落盘 /data/local/tmp/vehicle_vars.json（规则文件同目录），
     * 引擎重启自动加载。全部访问 synchronized（动作串行队列与管理命令并发到达）。
     */
    public static final class VarStore {
        static final String FILE = "/data/local/tmp/vehicle_vars.json";
        private static final java.util.concurrent.ConcurrentHashMap<String, Integer> VARS =
                new java.util.concurrent.ConcurrentHashMap<>();
        private static boolean loaded = false;

        private static synchronized void ensureLoaded() {
            if (loaded) {
                return;
            }
            loaded = true;
            try {
                java.io.File f = new java.io.File(FILE);
                if (!f.exists()) {
                    return;
                }
                byte[] buf = new byte[(int) f.length() + 1];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                int n = in.read(buf);
                in.close();
                org.json.JSONObject o = new org.json.JSONObject(
                        new String(buf, 0, Math.max(0, n), "UTF-8"));
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    VARS.put(k, o.optInt(k, 0));
                }
            } catch (Throwable ignored) {
                // 损坏文件不阻断启动（视为空表，下次保存覆盖）
            }
        }

        private static synchronized void save() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                for (java.util.Map.Entry<String, Integer> e : VARS.entrySet()) {
                    o.put(e.getKey(), e.getValue().intValue());
                }
                java.io.Writer w = new java.io.OutputStreamWriter(
                        new java.io.FileOutputStream(FILE), "UTF-8");
                w.write(o.toString());
                w.close();
            } catch (Throwable ignored) {
            }
        }

        /** 读变量（不存在按 0） */
        public static int get(String name) {
            ensureLoaded();
            Integer v = VARS.get(name);
            return v == null ? 0 : v;
        }

        /** 新建/改值。返回 {"ok":true,...} 或 {"error":..} */
        public static String set(String name, int value) {
            String err = checkName(name);
            if (err != null) {
                return "{\"error\":\"" + esc(err) + "\"}";
            }
            ensureLoaded();
            VARS.put(name.trim(), value);
            save();
            return "{\"ok\":true,\"name\":\"" + esc(name.trim()) + "\",\"value\":" + value + "}";
        }

        public static String del(String name) {
            ensureLoaded();
            VARS.remove(name);
            save();
            return "{\"ok\":true}";
        }

        /** 列表：{"ok":true,"vars":{"x":10,...}} */
        public static String listJson() {
            ensureLoaded();
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                for (java.util.Map.Entry<String, Integer> e : VARS.entrySet()) {
                    o.put(e.getKey(), e.getValue().intValue());
                }
                return "{\"ok\":true,\"vars\":" + o + "}";
            } catch (Throwable t) {
                return "{\"error\":\"" + esc(String.valueOf(t)) + "\"}";
            }
        }

        private static String checkName(String name) {
            if (name == null || name.trim().isEmpty()) {
                return "变量名不能为空";
            }
            name = name.trim();
            if (name.length() > 24) {
                return "变量名过长（不超过 24 字符）";
            }
            if (name.startsWith("@")) {
                return "变量名不能以 @ 开头（@ 是引用前缀）";
            }
            return null;
        }
    }

    // ---------------- v3.63 开关取反（toggle）目标表 ----------------

    /**
     * 取反目标：id/label 供编辑器与执行共用；kind=vehicle（回读真值+登记兜底）/
     * audio（无回读，登记判断）/ limiter（AvasLimiter 状态查询）。
     */
    public static final class ToggleTarget {
        public final String id;
        public final String label;
        public final String kind;   // vehicle / audio / limiter
        public final long prop;     // vehicle
        public final int area;      // vehicle
        public final String method; // audio
        public final int on;        // 「开」值
        public final int off;       // 「关」值

        ToggleTarget(String id, String label, String kind,
                     long prop, int area, String method, int on, int off) {
            this.id = id;
            this.label = label;
            this.kind = kind;
            this.prop = prop;
            this.area = area;
            this.method = method;
            this.on = on;
            this.off = off;
        }
    }

    /** 目标表顺序即编辑器显示顺序（档位含义：0=关 1=媒体外放 2=提示音外放 3=麦克风外放） */
    public static final ToggleTarget[] TOGGLES = {
            new ToggleTarget("avas", "大喇叭（媒体外放）", "audio", 0, 0, "setPersonalAVAS", 1, 0),
            new ToggleTarget("loud", "大嗓门（麦克风外放）", "audio", 0, 0, "setPersonalAVAS", 3, 0),
            new ToggleTarget("mirror", "后视镜 折叠/展开", "vehicle", 557843779L, 0, null, 1, 0),
            new ToggleTarget("trunk", "后备箱 开/关", "vehicle", 557843800L, 0, null, 1, 0),
            new ToggleTarget("fog", "后雾灯 开/关", "vehicle", 557843759L, 0, null, 1, 0),
            new ToggleTarget("wless", "无线充电 开/关", "vehicle", 557846273L, 0, null, 1, 0),
            new ToggleTarget("limiter", "限速 解除/恢复", "limiter", 0, 0, null, 0, 0),
    };

    public static ToggleTarget findToggle(String id) {
        if (id == null) {
            return null;
        }
        for (ToggleTarget t : TOGGLES) {
            if (t.id.equals(id)) {
                return t;
            }
        }
        return null;
    }

    /** 同目标最小间隔（防连按；规则冷却之外的引擎级兜底） */
    private static final long TOGGLE_DEBOUNCE_MS = 1000L;
    private final HashMap<String, Long> lastToggleAt = new HashMap<>();

    static final class Rule {
        final String name;
        final long trigProp;
        final String trigOp;      // eq/ne/gt/lt/range
        final int trigValue;
        final int trigValue2;     // range 上限
        final Cond[] conds;       // 全 AND
        final Action[] actions;   // 串行执行
        /** v3.64 场景规则：条件变假时自动执行（退出动作）。空数组=普通规则 */
        final Action[] exitActions;
        /** v3.98 单层分支：bConds 全满足走 bThen，否则走 bElse（均可空数组=什么都不做）。
         *  null=无分支（主干 actions 生效）。场景进入/手动触发同样按分支选路 */
        final Cond[] bConds;
        final Action[] bThen;
        final Action[] bElse;
        final int retry;          // 写动作失败重试次数（0~5），间隔 500ms
        final int cooldownMs;     // 触发后冷却窗口（ms），0=不冷却（P5）
        boolean enabled;
        // ---- v1.37 手动触发：manual=true 不订阅属性（trigProp 恒 0），仅从快捷任务卡触发；
        //      pinned=true 显示在 App 状态面板「快捷任务」卡 ----
        boolean manual;
        boolean pinned;
        /** v3.68 按键屏蔽：仅按键触发规则有效——引擎对该按键所在 evdev 设备 EVIOCGRAB
         *  独占抓取，原车不再收到按键（按键只走规则动作）。落盘 */
        boolean shieldKey;
        /** v3.64 场景运行态：触发条件当前为真（进入动作已执行）。仅引擎内存态，不落盘 */
        boolean sceneActive;

        /** v3.88 场景进入前的外放值（value=4 恢复用；-1=无记录）。仅内存态，不落盘 */
        int scenePavasPrev = -1;
        long lastFiredMs;         // 上次触发时刻（elapsedRealtime 单调时钟）
        int cooldownSkips;        // 冷却期内被静默跳过的次数（诊断统计）
        // ---- P6 状态回显：listRules 附带输出，仅 App 解析展示用，不落盘 ----
        long lastAgoMs = -1;      // 距上次触发的 ms（-1=从未触发）
        int listSkips = 0;        // 该规则冷却跳过次数

        Rule(String name, long trigProp, String trigOp, int trigValue, int trigValue2,
             Cond[] conds, Action[] actions, int retry, int cooldownMs, boolean enabled) {
            this(name, trigProp, trigOp, trigValue, trigValue2, conds, actions,
                    new Action[0], retry, cooldownMs, enabled);
        }

        Rule(String name, long trigProp, String trigOp, int trigValue, int trigValue2,
             Cond[] conds, Action[] actions, Action[] exitActions,
             int retry, int cooldownMs, boolean enabled) {
            this(name, trigProp, trigOp, trigValue, trigValue2, conds, actions,
                    exitActions, retry, cooldownMs, enabled, false);
        }

        Rule(String name, long trigProp, String trigOp, int trigValue, int trigValue2,
             Cond[] conds, Action[] actions, Action[] exitActions,
             int retry, int cooldownMs, boolean enabled, boolean shieldKey) {
            this(name, trigProp, trigOp, trigValue, trigValue2, conds, actions,
                    exitActions, retry, cooldownMs, enabled, shieldKey,
                    null, null, null);
        }

        /** v3.98 带分支构造器（bConds=null 表示无分支） */
        Rule(String name, long trigProp, String trigOp, int trigValue, int trigValue2,
             Cond[] conds, Action[] actions, Action[] exitActions,
             int retry, int cooldownMs, boolean enabled, boolean shieldKey,
             Cond[] bConds, Action[] bThen, Action[] bElse) {
            this.name = name;
            this.trigProp = trigProp;
            this.trigOp = normOp(trigOp);
            this.trigValue = trigValue;
            this.trigValue2 = trigValue2;
            this.conds = conds;
            this.actions = actions;
            this.exitActions = exitActions == null ? new Action[0] : exitActions;
            this.retry = Math.max(0, Math.min(5, retry));
            this.cooldownMs = Math.max(0, cooldownMs);
            this.enabled = enabled;
            this.shieldKey = shieldKey;
            this.bConds = bConds == null || bConds.length == 0 ? null : bConds;
            this.bThen = bThen == null ? new Action[0] : bThen;
            this.bElse = bElse == null ? new Action[0] : bElse;
        }
    }

    /** 统一比较入口：val 与 v1(/v2) 按 op 比较 */
    static boolean match(int val, String op, int v1, int v2) {
        String o = normOp(op);
        switch (o) {
            case "ne": return val != v1;
            case "gt": return val > v1;
            case "lt": return val < v1;
            case "range": return val >= Math.min(v1, v2) && val <= Math.max(v1, v2);
            case "eq":
            default: return val == v1;
        }
    }

    /** op 规范化：空/未知一律按 eq（兼容旧规则 JSON） */
    static String normOp(String op) {
        if (op == null) return "eq";
        switch (op) {
            case "eq": case "ne": case "gt": case "lt": case "range":
                return op;
            default:
                return "eq";
        }
    }

    /** op 的日志/描述符号 */
    static String opSym(String op, int v1, int v2) {
        String o = normOp(op);
        switch (o) {
            case "ne": return "≠" + v1;
            case "gt": return "＞" + v1;
            case "lt": return "＜" + v1;
            case "range": return "∈[" + v1 + "~" + v2 + "]";
            default: return "=" + v1;
        }
    }

    // ---------------- 状态 ----------------

    private static final int MAX_ACTIONS = 32;   // 单规则动作步数上限（防呆，v3.94 编辑器动态行同步）
    private static final long RETRY_GAP_MS = 500;
    // P5 防环：自写回声窗口与记录上限
    private static final long ECHO_WINDOW_MS = 2000;
    private static final int SELF_WRITE_MAX = 32;

    /** 引擎自己写入的属性登记（防乒乓环：由此产生的事件回声不再触发评估） */
    private static final class SelfWrite {
        final long prop;
        final int area;
        final int value;
        final long at; // elapsedRealtime

        SelfWrite(long prop, int area, int value, long at) {
            this.prop = prop;
            this.area = area;
            this.value = value;
            this.at = at;
        }
    }

    private final VehicleHal hal;
    private final AudioHal audio;
    private final String storePath;
    private final ArrayList<Rule> rules = new ArrayList<>();
    private final ArrayDeque<SelfWrite> selfWrites = new ArrayDeque<>();
    /** v3.64 当前活跃场景（同一时刻仅一个；场景互斥与自动交接由 sceneEnter 保证） */
    private Rule activeScene;

    private volatile String state = "stopped";
    private volatile String errInfo = null;
    private int hits = 0;
    private int evals = 0;
    private final ArrayDeque<String> recent = new ArrayDeque<>(8);
    private final HalEventListener engineListener = this::onEvent;

    /** 动作执行串行队列：条件评估 + 多步动作都丢这里，不阻塞 HAL 回调线程 */
    private final ExecutorService actExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rule-exec");
        t.setDaemon(true);
        return t;
    });

    public RuleEngine(VehicleHal hal, AudioHal audio, String storePath) {
        this.hal = hal;
        this.audio = audio;
        this.storePath = storePath != null ? storePath : DEFAULT_STORE;
    }

    static final String DEFAULT_STORE = "/data/local/tmp/vehicle_rules.json";

    // ---------------- 生命周期 ----------------

    /** 启动引擎：从磁盘加载规则（无则空表运行）并按并集订阅。不抛异常，结果走返回 JSON */
    public synchronized String start() {
        try {
            try {
                hal.unsubscribe(engineListener);
            } catch (Throwable ignored) {
            }
            loadRules();
            String r = resubscribeLocked();
            if (r != null) {
                state = "error";
                errInfo = r;
                return "{\"ok\":false,\"state\":\"error\",\"err\":\"订阅失败 " + esc(r) + "\"}";
            }
            state = "running";
            errInfo = null;
            record("引擎启动：规则 " + enabledCount() + "/" + rules.size() + " 条生效");
            // v3.73：启动后读一次 tinymix PAVAS 真值推送 App——快捷卡与硬件状态对齐
            //（此前 App 只靠本地记忆，原车改过 AVAS/引擎重启后状态漂移）
            try {
                int pt = PavasCtl.read();
                record("PAVAS 初始真值(tinymix): " + (pt >= 0 ? pt : "读取失败"));
                if (pt >= 0 && notifySink != null) {
                    notifySink.accept("{\"t\":\"qk\",\"pavas\":" + pt + "}");
                }
            } catch (Throwable ignored) {
            }
            // v3.64 场景规则静默初始化：条件已为真的场景标记为活跃但不重放进入动作
            //（防引擎重启重播提示音）；此后条件变假会正常执行退出动作收尾
            for (Rule sr : rules) {
                if (!sr.enabled || sr.exitActions.length == 0 || sr.manual || sr.trigProp == 0) {
                    continue;
                }
                try {
                    int cur = readIntProp(sr.trigProp);
                    if (cur != 255 && cur >= 0 && match(cur, sr.trigOp, sr.trigValue, sr.trigValue2)) {
                        sr.sceneActive = true;
                        if (activeScene == null) {
                            activeScene = sr;
                        }
                        // v3.88：静默激活也登记外放占用（prev 记当前真值，value=4 恢复可用）
                        if (hasPavas(sr.actions) || hasPavas(sr.exitActions)) {
                            sr.scenePavasPrev = PavasCtl.read();
                            pushPavasCtl(true, sr);
                        }
                        record("场景「" + sr.name + "」启动时已处于条件内，静默标记活跃");
                    }
                } catch (Throwable t) {
                    record("场景「" + sr.name + "」启动初始化读取失败: " + t.getMessage());
                }
            }
            // v1.45 方向盘按键 evdev 监听（幂等；失败只记录不影响引擎运行）
            if (keyMonitor == null) {
                keyMonitor = new EvdevKeyMonitor();
            }
            String ke = keyMonitor.start(this::onEvdevKey);
            record("按键 evdev 监听: " + (ke == null ? "已启动" : ke));
            refreshKeyGrab(); // v3.68：按规则集恢复按键屏蔽状态
            return "{\"ok\":true,\"state\":\"running\",\"rules\":" + rules.size() + "}";
        } catch (Throwable t) {
            state = "error";
            errInfo = String.valueOf(t);
            return "{\"ok\":false,\"state\":\"error\",\"err\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    /** 停止引擎：活跃场景先收尾（执行退出动作）→ 退订阅 + 清规则，进程保留（可再次 start 秒级恢复） */
    public synchronized String stop() {
        try {
            // v3.64：活跃场景退出动作收尾（防循环播放/外放状态悬挂）
            for (Rule r : rules) {
                if (r.sceneActive) {
                    r.sceneActive = false;
                    final Rule fr = r;
                actExec.execute(() -> {
                    try {
                        runActionList(fr, fr.exitActions, "退出");
                        pushPavasCtl(false, fr); // v3.88：占用态解除
                        record(fr.name + " 场景退出（引擎停止收尾）");
                    } catch (Throwable ignored) {
                    }
                });
                }
            }
            activeScene = null;
            hal.unsubscribe(engineListener);
        } catch (Throwable ignored) {
        }
        rules.clear();
        state = "stopped";
        refreshKeyGrab(); // v3.68：规则表已清 → 释放按键屏蔽（原车恢复）
        record("引擎已停止");
        return "{\"ok\":true,\"state\":\"stopped\"}";
    }

    /** 冷却期内被跳过的总次数（诊断用；stop 后随规则表清零） */
    private int totalSkips() {
        int n = 0;
        for (Rule r : rules) {
            n += r.cooldownSkips;
        }
        return n;
    }

    /** 状态与最近记录（App 监视用） */
    public synchronized String status() {
        return "{\"state\":\"" + state + "\",\"rules\":" + rules.size()
                + ",\"evals\":" + evals + ",\"hits\":" + hits
                + ",\"skips\":" + totalSkips()
                + (errInfo != null ? ",\"err\":\"" + esc(errInfo) + "\"" : "")
                + ",\"recent\":" + recentJson() + "}";
    }

    // ---------------- 规则管理（AIDL 入口，全部返回 JSON） ----------------

    /**
     * 新增/更新规则（同名即整体替换）。ruleJson 格式：
     * {"name":"..","enabled":true,"trigProp":N,"trigOp":"eq","trigVal":N,"trigVal2":N,"retry":N,
     *  "conds":[{"label":"..","prop":N,"op":"eq","value":N}..],
     *  "actions":[{"type":"vehicle","prop":N,"area":N,"value":N}
     *            |{"type":"audio","method":"..","value":N}
     *            |{"type":"delay","ms":N}..]}
     */
    public synchronized String addRule(String ruleJson) {
        try {
            Rule r = parseRule(ruleJson);
            if (r == null) {
                return "{\"error\":\"规则 JSON 解析失败或字段缺失\"}";
            }
            if (r.name == null || r.name.trim().isEmpty()) {
                return "{\"error\":\"规则名不能为空\"}";
            }
            if ("range".equals(r.trigOp) && r.trigValue == r.trigValue2) {
                return "{\"error\":\"区间触发需要两个不同的值\"}";
            }
            Rule old = findLocked(r.name);
            if (old != null) {
                rules.set(rules.indexOf(old), r);
            } else {
                rules.add(r);
            }
            String warn = resubscribeIfTriggersChangedLocked();
            saveRules();
            refreshKeyGrab(); // v3.68：规则集变化刷新按键屏蔽
            record((old != null ? "更新规则: " : "新增规则: ") + r.name);
            return "{\"ok\":true,\"name\":\"" + esc(r.name) + "\",\"total\":" + rules.size()
                    + (warn != null ? ",\"warn\":\"" + esc(warn) + "\"" : "") + "}";
        } catch (Throwable t) {
            return "{\"error\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    public synchronized String removeRule(String name) {
        try {
            Rule r = findLocked(name);
            if (r == null) {
                return "{\"error\":\"规则不存在: " + esc(name) + "\"}";
            }
            rules.remove(r);
            // v3.64：删除活跃场景规则前先收尾（执行退出动作）
            if (r.sceneActive) {
                r.sceneActive = false;
                if (activeScene == r) {
                    activeScene = null;
                }
                final Rule fr = r;
                actExec.execute(() -> {
                    try {
                        runActionList(fr, fr.exitActions, "退出");
                        pushPavasCtl(false, fr); // v3.88：占用态解除
                        record(fr.name + " 场景退出（规则删除收尾）");
                    } catch (Throwable ignored) {
                    }
                });
            }
            String warn = resubscribeIfTriggersChangedLocked();
            saveRules();
            refreshKeyGrab(); // v3.68
            record("删除规则: " + name);
            return "{\"ok\":true,\"total\":" + rules.size()
                    + (warn != null ? ",\"warn\":\"" + esc(warn) + "\"" : "") + "}";
        } catch (Throwable t) {
            return "{\"error\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    public synchronized String setRuleEnabled(String name, boolean en) {
        try {
            Rule r = findLocked(name);
            if (r == null) {
                return "{\"error\":\"规则不存在: " + esc(name) + "\"}";
            }
            r.enabled = en;
            // v3.64：禁用活跃场景规则时先收尾（执行退出动作）
            if (!en && r.sceneActive) {
                r.sceneActive = false;
                if (activeScene == r) {
                    activeScene = null;
                }
                final Rule fr = r;
                actExec.execute(() -> {
                    try {
                        runActionList(fr, fr.exitActions, "退出");
                        pushPavasCtl(false, fr); // v3.88：占用态解除
                        record(fr.name + " 场景退出（规则禁用收尾）");
                    } catch (Throwable ignored) {
                    }
                });
            }
            String warn = resubscribeIfTriggersChangedLocked();
            saveRules();
            refreshKeyGrab(); // v3.68：启停影响屏蔽条件
            record((en ? "启用规则: " : "禁用规则: ") + name);
            return "{\"ok\":true,\"enabled\":" + en
                    + (warn != null ? ",\"warn\":\"" + esc(warn) + "\"" : "") + "}";
        } catch (Throwable t) {
            return "{\"error\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    /** 全部规则 JSON（编辑器列表用；P6 附带回显字段 lastAgoMs/skips，不落盘） */
    public synchronized String listRules() {
        long now = android.os.SystemClock.elapsedRealtime();
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rules.size(); i++) {
            if (i > 0) sb.append(',');
            Rule r = rules.get(i);
            try {
                String j = ruleToJson(r);
                long ago = r.lastFiredMs == 0 ? -1 : Math.max(0, now - r.lastFiredMs);
                // ruleToJson 尾字符必为 '}'，在此基础上去尾追加回显字段
                sb.append(j, 0, j.length() - 1)
                        .append(",\"lastAgoMs\":").append(ago)
                        .append(",\"skips\":").append(r.cooldownSkips)
                        .append(",\"scene\":").append(r.exitActions.length > 0)
                        .append(",\"active\":").append(r.sceneActive)
                        .append('}');
            } catch (Throwable t) {
                // v3.64b：单条序列化失败跳过该条，保住其余规则的列表展示
                record("规则回显序列化失败，本条未显示: " + r.name + " -> " + t);
            }
        }
        return sb.append(']').toString();
    }

    // ---------------- 事件处理 ----------------

    /**
     * v1.37 手动触发（快捷任务卡）：跳过触发匹配与条件评估、绕过冷却，直接执行动作序列。
     * 动作丢进与事件路径相同的串行队列（多规则不交错），同步等待执行完成（上限 15s，
     * 超时动作继续在后台跑）；写入动作照常登记防环。返回 JSON 供 App 气泡提示。
     * v1.38 修正：synchronized 只包查找/校验——动作线程会调 record()(拿同一把锁)，
     * 若持锁 Future.get 等待动作完成 = 死锁 15s（快捷卡点击卡死、引擎停摆）。
     */
    public String triggerRule(String name) {
        try {
            final Rule r;
            synchronized (this) {
                if (!"running".equals(state)) {
                    return "{\"error\":\"引擎未运行\"}";
                }
                r = findLocked(name);
                if (r == null) {
                    return "{\"error\":\"规则不存在: " + esc(name) + "\"}";
                }
                if (!r.enabled) {
                    return "{\"error\":\"规则已禁用，先在工作流列表启用\"}";
                }
            }
            // v3.89 场景规则手动执行 = 进出切换：未活跃走 sceneEnter（记恢复值/推占用/进动作），
            // 已活跃走 sceneExit（退动作/值4恢复/解除占用）。普通规则（无退出动作）行为不变
            if (r.exitActions.length > 0) {
                return triggerScene(r);
            }
            java.util.concurrent.Future<int[]> f = actExec.submit(() -> {
                int fails = 0;
                int step = 0;
                // v3.98 带分支的规则手动执行也按分支选路（分支判断是规则核心逻辑）
                for (Action a : pickBranch(r)) {
                    step++;
                    if (Action.T_DELAY.equals(a.type)) {
                        try {
                            Thread.sleep(a.ms);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            fails++;
                            break;
                        }
                        record(r.name + " 步" + step + " 延时 " + a.ms + "ms（手动）");
                        continue;
                    }
                    if (!execWithRetry(r, step, a, null)) {
                        fails++;
                    }
                }
                hits++;
                record(r.name + " 手动执行完毕：步" + step + "，失败" + fails);
                return new int[]{step, fails};
            });
            try {
                int[] res = f.get(15, java.util.concurrent.TimeUnit.SECONDS);
                int fails = res[1];
                return "{\"ok\":true,\"manual\":true,\"name\":\"" + esc(r.name)
                        + "\",\"fails\":" + fails
                        + (fails > 0 ? ",\"msg\":\"有 " + fails + " 步动作失败，详见引擎记录\"" : "")
                        + "}";
            } catch (java.util.concurrent.TimeoutException te) {
                return "{\"ok\":true,\"manual\":true,\"name\":\"" + esc(r.name)
                        + "\",\"timeout\":true,\"msg\":\"动作仍在后台执行（含长延时），结果见引擎记录\"}";
            }
        } catch (Throwable t) {
            return "{\"error\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    /**
     * v3.89 场景规则手动触发（actExec 串行队列内执行，与事件路径互斥不交错）：
     * 未活跃 -> sceneEnter；已活跃 -> sceneExit。返回 sceneMsg 给 App 气泡直显。
     * 同步等待上限 15s（场景动作含长延时时超时走后台，同 triggerRule 语义）。
     */
    private String triggerScene(final Rule r) {
        java.util.concurrent.Future<String> f = actExec.submit(() -> {
            if (r.sceneActive) {
                record(r.name + " 手动再点一次，退出场景");
                sceneExit(r);
                return "{\"ok\":true,\"manual\":true,\"name\":\"" + esc(r.name)
                        + "\",\"scene\":\"exit\",\"sceneMsg\":\"已退出场景「" + esc(r.name) + "」\"}";
            }
            record(r.name + " 手动触发，进入场景");
            sceneEnter(r);
            if (r.sceneActive) {
                return "{\"ok\":true,\"manual\":true,\"name\":\"" + esc(r.name)
                        + "\",\"scene\":\"enter\",\"sceneMsg\":\"已进入场景「" + esc(r.name)
                        + "」，再点一次退出\"}";
            }
            return "{\"ok\":true,\"manual\":true,\"name\":\"" + esc(r.name)
                    + "\",\"scene\":\"enter\",\"sceneMsg\":\"场景未进入（条件不满足，详见引擎记录）\"}";
        });
        try {
            return f.get(15, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            return "{\"ok\":true,\"manual\":true,\"name\":\"" + esc(r.name)
                    + "\",\"timeout\":true,\"msg\":\"场景动作仍在后台执行（含长延时），结果见引擎记录\"}";
        } catch (java.util.concurrent.ExecutionException ee) {
            return "{\"error\":\"" + esc(String.valueOf(ee.getCause())) + "\"}";
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return "{\"error\":\"手动触发被中断\"}";
        }
    }

    private void onEvent(String json) {
        try {
            if (json == null || json.contains("\"t\":\"err\"")) {
                if (json != null) {
                    record("HAL 错误事件: " + json);
                }
                return;
            }
            String propStr = jsonNum(json, "prop");
            if (propStr == null) {
                return;
            }
            long prop;
            try {
                prop = Long.parseLong(propStr.trim());
            } catch (Exception e) {
                return;
            }
            // v1.43 按键触发：HW_KEY_INPUT 的 int32[0] 是 action 不是值，
            // 匹配值取 int32[1]（keycode），且只在按下沿（action==0）触发
            int val;
            if (prop == PROP_HW_KEY_INPUT) {
                String actStr = arrValAt(json, "int32", 0);
                String kcStr = arrValAt(json, "int32", 1);
                String repStr = arrValAt(json, "int32", 3);
                if (actStr == null || kcStr == null) {
                    return;
                }
                try {
                    if ((int) Double.parseDouble(actStr) != 0) {
                        return; // 抬起沿不触发
                    }
                    if (repStr != null && (int) Double.parseDouble(repStr) > 0) {
                        return; // 长按自动重复不触发（需要连发用规则冷却控制）
                    }
                } catch (Exception e) {
                    return;
                }
                val = (int) Double.parseDouble(kcStr);
            } else {
                String valStr = firstArrVal(json, "int32");
                if (valStr == null) {
                    return;
                }
                val = (int) Double.parseDouble(valStr);
            }

            synchronized (this) {
                if (!"running".equals(state)) {
                    return;
                }
                // P5 防环：本引擎刚写入产生的回声事件，窗口内全部吞掉、放弃评估
                // （否则「触发属性 == 动作写入属性」的规则会自我触发无限乒乓）
                int area = parseIntOr(jsonNum(json, "areaId"), 0);
                if (isSelfEcho(prop, area, val)) {
                    return;
                }
                evals++;
                ArrayList<Rule> snapshot = new ArrayList<>(rules);
                long now = android.os.SystemClock.elapsedRealtime();
                for (Rule r : snapshot) {
                    if (!r.enabled || r.trigProp != prop) {
                        continue;
                    }
                    // v3.64 场景规则：按触发值真假沿驱动 进入/退出 动作（不走冷却/匹配路径）。
                    // 无效值（255=未定义/负数）直接忽略，防无效档位误触发退出
                    if (r.exitActions.length > 0) {
                        if (val == 255 || val < 0) {
                            continue;
                        }
                        boolean m = match(val, r.trigOp, r.trigValue, r.trigValue2);
                        if (m && !r.sceneActive) {
                            final Rule fr = r;
                            actExec.execute(() -> sceneEnter(fr));
                        } else if (!m && r.sceneActive) {
                            final Rule fr = r;
                            actExec.execute(() -> sceneExit(fr));
                        } else if (m && r.sceneActive && prop == PROP_HW_KEY_INPUT) {
                            // v3.89 按键触发的场景：同键再按一次=退出（按键切换语义）。
                            // 仅限按键触发（每次按下都是离散事件）；属性触发场景保持沿驱动，
                            // 重复满足的事件照旧忽略，避免 ON_CHANGE 回声把场景误退
                            final Rule fr = r;
                            actExec.execute(() -> {
                                record(fr.name + " 同键再按一次，退出场景");
                                sceneExit(fr);
                            });
                        }
                        continue;
                    }
                    if (!match(val, r.trigOp, r.trigValue, r.trigValue2)) {
                        continue;
                    }
                    // P5 冷却：触发后 cooldownMs 内重复满足的事件静默跳过
                    //（不进队列，防高频属性刷爆执行队列/日志）
                    if (r.cooldownMs > 0 && now - r.lastFiredMs < r.cooldownMs) {
                        r.cooldownSkips++;
                        continue;
                    }
                    r.lastFiredMs = now;
                    final Rule fr = r;
                    final int trigVal = val;
                    // 条件评估+动作序列丢到串行队列：不阻塞 HAL 回调线程，多规则不交错
                    actExec.execute(() -> evalRule(fr, trigVal));
                }
            }
        } catch (Throwable t) {
            record("引擎异常: " + t);
        }
    }

    /** 单规则执行（actExec 线程）：条件评估（实时 get）-> 全过则串行执行动作序列 */
    private void evalRule(Rule r, int trigVal) {
        try {
            for (Cond c : r.conds) {
                int cur;
                try {
                    cur = condLhs(c); // v3.99 支持变量作为判断主体
                } catch (Throwable t) {
                    record(r.name + " 跳过：条件[" + c.label + "]读取失败 " + t.getMessage());
                    return;
                }
                if (!match(cur, c.op, condRhs(c), c.value2)) {
                    record(r.name + " 跳过：条件不满足 " + c.label + "="
                            + gearName(cur) + " 不满足 " + c.label + opSym(c.op, condRhs(c), c.value2));
                    return;
                }
            }
            hits++;
            runActionList(r, pickBranch(r), null);
        } catch (Throwable t) {
            record(r.name + " 执行异常: " + t);
        }
    }

    /**
     * v3.98 分支选路：bConds 实时评估（属性实时 get + 变量当前值），全满足走 bThen，
     * 否则/读取失败走 bElse；无分支规则原样返回主 actions。事件/手动/场景进入共用。
     */
    private Action[] pickBranch(Rule r) {
        if (r.bConds == null) {
            return r.actions;
        }
        for (Cond c : r.bConds) {
            int cur;
            try {
                cur = condLhs(c); // v3.99 支持变量作为判断主体
            } catch (Throwable t) {
                record(r.name + " 分支条件[" + c.label + "]读取失败，走否则分支: "
                        + t.getMessage());
                return r.bElse;
            }
            if (!match(cur, c.op, condRhs(c), c.value2)) {
                record(r.name + " 分支判断：[" + c.label + "]不满足，走否则分支（"
                        + r.bElse.length + "步）");
                return r.bElse;
            }
        }
        record(r.name + " 分支判断：满足，走那么分支（" + r.bThen.length + "步）");
        return r.bThen;
    }

    // ---- v3.88 PAVAS 四态辅助 ----

    /** 外放四态名（0=关 1=媒体外放 2=提示音外放 3=麦克风外放） */
    private static final String[] PAVAS_MODES = {"关", "媒体外放", "提示音外放", "麦克风外放"};

    private static String pavasName(int v) {
        return v >= 0 && v < PAVAS_MODES.length ? PAVAS_MODES[v] : String.valueOf(v);
    }

    /** 动作列表里是否含外放写入 */
    private static boolean hasPavas(Action[] list) {
        for (Action a : list) {
            if (Action.T_AUDIO.equals(a.type) && "setPersonalAVAS".equals(a.method)) {
                return true;
            }
        }
        return false;
    }

    /** 推送外放占用态给 App（卡片角标/确认框用；restore=进入前值，-1=无记录） */
    private void pushPavasCtl(boolean on, Rule r) {
        if (notifySink == null) {
            return;
        }
        try {
            String s = "{\"t\":\"qk\",\"pavasCtl\":" + on;
            if (on) {
                s += ",\"scene\":\"" + esc(r.name) + "\",\"restore\":" + r.scenePavasPrev;
            }
            notifySink.accept(s + "}");
        } catch (Throwable ignored) {
        }
    }

    /**
     * v3.64 场景进入（actExec 线程）：条件评估 -> 场景互斥（退出旧场景）-> 执行进入动作。
     * 引擎启动时静默激活的场景不重放入口（防引擎重启重播），退出时照常收尾。
     */
    private void sceneEnter(Rule r) {
        try {
            if (r.sceneActive) {
                return; // 防抖：已激活（快速沿抖动/交接竞态）
            }
            for (Cond c : r.conds) {
                int cur;
                try {
                    cur = condLhs(c); // v3.99 支持变量作为判断主体
                } catch (Throwable t) {
                    record(r.name + " 场景进入跳过：条件[" + c.label + "]读取失败 " + t.getMessage());
                    return;
                }
                if (!match(cur, c.op, condRhs(c), c.value2)) {
                    record(r.name + " 场景进入跳过：条件不满足 " + c.label);
                    return;
                }
            }
            Rule old = activeScene;
            if (old != null && old != r) {
                record("场景切换：「" + old.name + "」→「" + r.name + "」，先退出旧场景");
                old.sceneActive = false;
                runActionList(old, old.exitActions, "退出");
                pushPavasCtl(false, old); // v3.88：旧场景占用解除（新场景随后重推）
                old.scenePavasPrev = -1;
            }
            hits++;
            record(r.name + " 场景进入");
            // v3.88 场景控制外放：进入前记录原值 + 推送占用态（App 卡片显示「场景控制」）
            if (hasPavas(r.actions) || hasPavas(r.exitActions)) {
                r.scenePavasPrev = PavasCtl.read();
                pushPavasCtl(true, r);
            }
            runActionList(r, pickBranch(r), "进入"); // v3.98 场景进入也按分支选路
            r.sceneActive = true;
            activeScene = r;
        } catch (Throwable t) {
            record(r.name + " 场景进入异常: " + t);
        }
    }

    /** v3.64 场景退出（actExec 线程）：执行退出动作并清活跃标记 */
    private void sceneExit(Rule r) {        try {
            if (!r.sceneActive) {
                return; // 防抖：已退出（交接竞态下 sceneEnter 可能已代为收尾）
            }
            r.sceneActive = false;
            if (activeScene == r) {
                activeScene = null;
            }
            record(r.name + " 场景退出");
            runActionList(r, r.exitActions, "退出");
            pushPavasCtl(false, r); // v3.88：占用态解除
            r.scenePavasPrev = -1;
        } catch (Throwable t) {
            record(r.name + " 场景退出异常: " + t);
        }
    }

    /** 动作序列执行（evalRule/sceneEnter/sceneExit 共用；tag=null 时不带场景前缀） */
    private void runActionList(Rule r, Action[] list, String tag) {
        int step = 0;
        for (Action a : list) {
            step++;
            // 延时动作
            if (Action.T_DELAY.equals(a.type)) {
                try {
                    Thread.sleep(a.ms);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                record(r.name + (tag == null ? "" : " " + tag) + " 步" + step + " 延时 " + a.ms + "ms");
                continue;
            }
            // 写动作（带重试）
            execWithRetry(r, step, a, tag);
        }
    }

    /**
     * 单个写动作 + 重试（间隔 RETRY_GAP_MS）。
     * v1.37：返回 true=成功 / false=重试耗尽仍失败（手动触发路径统计用；事件路径忽略返回值）。
     */
    private boolean execWithRetry(Rule r, int step, Action a, String tag) {
        String res = null;
        Throwable last = null;
        String prefix = r.name + (tag == null ? "" : " " + tag);
        for (int attempt = 0; attempt <= r.retry; attempt++) {
            try {
                if (attempt > 0) {
                    Thread.sleep(RETRY_GAP_MS);
                    record(prefix + " 步" + step + " 第" + attempt + "次重试…");
                }
                if (Action.T_VAR.equals(a.type)) { // v3.96 全局变量
                    int old = VarStore.get(a.name);
                    int nv;
                    if ("add".equals(a.method)) {
                        nv = old + a.value;
                    } else if ("sub".equals(a.method)) {
                        nv = old - a.value;
                    } else {
                        nv = a.value;
                    }
                    String serr = VarStore.set(a.name, nv);
                    if (serr.contains("\"error\"")) {
                        throw new RuntimeException("变量写入失败: " + serr);
                    }
                    res = "{\"ok\":true,\"var\":\"" + a.name + "\",\"old\":" + old
                            + ",\"value\":" + nv + "}";
                    record(prefix + " 步" + step + " 变量 " + a.name + ": " + old + " → " + nv
                            + ("add".equals(a.method) ? "（加" + a.value + "）"
                            : "sub".equals(a.method) ? "（减" + a.value + "）" : "（设为）"));
                } else if (Action.T_TOGGLE.equals(a.type)) {
                    // v3.63 开关取反：真值回读（vehicle）/登记（audio/limiter）→ 写反值
                    res = execToggle(r.name, a);
                    record(prefix + " ✓ 步" + step + " -> " + res);
                    return true;
                } else if (Action.T_PLAY.equals(a.type)) {
                    // v1.40：播放改由 App 进程代播（playSink -> bridge 回调 App）。
                    // root 进程直接 MediaPlayer：/sdcard FUSE 无读权限 + 媒体栈受限
                    // 会无声甚至崩引擎进程（v1.39 用户实测：无声 + 服务未连接）。
                    // v3.64：循环标志走 usage 高位（0x100），App 侧解码——不改 AIDL 签名
                    if (playSink == null) {
                        throw new RuntimeException("播放通道不可用（宿主未注入播放器）");
                    }
                    int usageFlag = a.usage | (a.ms == 1 ? 0x100 : 0);
                    Boolean ok = playSink.apply(a.path, usageFlag);
                    if (ok == null || !ok) {
                        throw new RuntimeException("App 播放失败: " + a.path);
                    }
                    res = "{\"ok\":true,\"play\":\"started\",\"via\":\"app\""
                            + (a.ms == 1 ? ",\"loop\":true" : "") + "}";
                } else if (Action.T_STOP.equals(a.type)) {
                    // v3.64 停止播放：经推送通道通知 App（fire-and-forget，无回执依赖）
                    if (notifySink == null) {
                        throw new RuntimeException("推送通道不可用（App 未连接）");
                    }
                    notifySink.accept("{\"t\":\"qk\",\"stopplay\":true}");
                    res = "{\"ok\":true,\"stopped\":true}";
                } else if (Action.T_MEDIA.equals(a.type)) {
                    // v3.75 会话直派（s 前缀 method）：推送 App → App 进程对活跃会话
                    // MediaController.dispatchMediaButtonEvent（绕开 ROM 拦截的注入层），
                    // 派发结果由 App 直接写日志区；本进程不再执行任何 input 注入。
                    if ("snext".equals(a.method) || "sprev".equals(a.method)
                            || "spause".equals(a.method)) {
                        if (notifySink == null) {
                            throw new RuntimeException("推送通道不可用（App 未连接）");
                        }
                        notifySink.accept("{\"t\":\"qk\",\"media\":\"" + a.method + "\"}");
                        res = "{\"ok\":true,\"media\":\"" + a.method
                                + "\",\"via\":\"app_session\"}";
                    } else {
                        throw new RuntimeException("媒体注入动作已下线（v3.74），"
                                + "请改用「会话直派」动作: " + a.method);
                    }
                } else if (Action.T_APP.equals(a.type)) {
                    // v3.106 打开应用：root 引擎 monkey LAUNCHER 直启（悬浮球常用应用
                    // v3.06 同款）——与桌面点击同语义正确复用任务，绕过后台启动限制。
                    // String[] 数组直 exec 无 shell 解释，包名非法字符会自然失败
                    String err = execMonkey(a.method);
                    if (err != null) {
                        throw new RuntimeException("打开应用失败: " + err);
                    }
                    res = "{\"ok\":true,\"app\":\"" + a.method + "\"}";
                    record(prefix + " ✓ 步" + step + " 打开应用 " + a.method);
                    return true;
                } else if (Action.T_KILL.equals(a.type)) {
                    // v3.109 关闭应用：root am force-stop 强杀进程（悬浮球「退出应用」
                    // 同款语义，与打开应用成对）。String[] 直 exec 无 shell 解释，
                    // 包名不存在 am 也静默返回 0（无包可杀不算错误）。
                    String err = execKillApp(a.method);
                    if (err != null) {
                        throw new RuntimeException("关闭应用失败: " + err);
                    }
                    res = "{\"ok\":true,\"kill\":\"" + a.method + "\"}";
                    record(prefix + " ✓ 步" + step + " 关闭应用 " + a.method);
                    return true;
                } else if (Action.T_SPEAK.equals(a.type)) {
                    // v1.47：TTS 播报由 App 进程绑定车机语音服务执行（同 play 的回调模式）。
                    // a.path=文本、a.usage=优先级（0~3）。发起即算成功，播报完成走异步回调。
                    if (speakSink == null) {
                        throw new RuntimeException("播报通道不可用（App 未连接）");
                    }
                    Boolean ok = speakSink.apply(a.path, a.usage);
                    if (ok == null || !ok) {
                        throw new RuntimeException("App TTS 播报失败: " + a.path);
                    }
                    res = "{\"ok\":true,\"tts\":\"spoken\",\"via\":\"app\"}";
                } else if (Action.T_AUDIO.equals(a.type)) {
                    if (audio == null) {
                        throw new RuntimeException("音频域不可用");
                    }
                    if ("setPersonalAVAS".equals(a.method)) {
                        // v3.88 pavas 四态语义（tinymix 真值闭环，写后回读）：
                        // 0=关 1=媒体外放 2=提示音外放 3=麦克风外放；4=场景退出恢复进入前值
                        int pv = a.value;
                        if (pv == 4) {
                            pv = r.scenePavasPrev >= 0 ? r.scenePavasPrev : 0;
                            record(prefix + " 恢复进入前外放: "
                                    + (r.scenePavasPrev >= 0
                                    ? pavasName(r.scenePavasPrev) : "无记录→关"));
                        }
                        res = PavasCtl.write(pv);
                        if (res.contains("\"error\"")) {
                            throw new RuntimeException("tinymix 写入失败: " + res);
                        }
                        int truth = PavasCtl.read();
                        if (truth >= 0) {
                            WriteRegistry.audio("setPersonalAVAS", truth);
                            if (notifySink != null) {
                                try {
                                    notifySink.accept("{\"t\":\"qk\",\"pavas\":" + truth
                                            + ",\"src\":\"" + (tag != null ? "scene" : "rule")
                                            + "\"}");
                                } catch (Throwable ignored) {
                                }
                            }
                            // v3.88 语义化日志：谁把外放改成了什么，一幕了然
                            if (truth != pv) {
                                record(prefix + " 外放回读不一致: 意图 "
                                        + pavasName(pv) + " 实际 " + pavasName(truth));
                            } else {
                                record(prefix + " 外放=" + pavasName(truth));
                            }
                        } else {
                            WriteRegistry.audio(a.method, a.value);
                        }
                    } else {
                        int wv = a.ref != null && a.ref.length() > 1
                                ? VarStore.get(a.ref) : a.value; // v3.96 值引用变量
                        res = audio.exec("set", a.method + ":" + wv);
                        WriteRegistry.audio(a.method, wv); // v3.63：登记供取反判断
                    }
                } else {
                    // P5 修正：写入【前】先登记——HAL 事件可能先于 writeProp 返回到达
                    //（异步回调线程），成功后才登记会漏吞首帧事件，导致「写同值规则」自我循环。
                    // 每次重试 attempt 前都登记一次。
                    int wv = a.ref != null && a.ref.length() > 1
                            ? VarStore.get(a.ref) : a.value; // v3.96 值引用变量
                    markSelfWrite(a.propId, a.area, wv);
                    res = hal.writeProp(a.propId, a.area, "{\"int32\":[" + wv + "]}");
                }
                record(prefix + " ✓ 步" + step + " -> " + res);
                return true;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Throwable t) {
                last = t;
            }
        }
        record(prefix + " ✗ 步" + step + " 失败(重试" + r.retry + "次): "
                + (last == null ? "unknown" : last.getMessage()));
        return false;
    }

    // ---------------- 播放（v1.40：App 进程代播） ----------------

    /**
     * 播放出口：宿主注入（RootVehicleService -> BridgeBinder.requestAppPlaySink
     * -> binder 回调 App 进程 MediaPlayer）。参数 path/usage，返回 true=已开始播放。
     * v1.39 及之前在 root 引擎进程内直接 MediaPlayer：
     * 1) /storage/emulated/0 的 FUSE 视图对 root 上下文不可读，exists()/prepare 失败 = 无声；
     * 2) 受限上下文操作媒体栈可能直接崩掉引擎进程 = 「再点提示服务未连接」。
     */
    private java.util.function.BiFunction<String, Integer, Boolean> playSink;

    /** 宿主 Service 在构造引擎后注入播放出口（App 进程代播） */
    public void setPlaySink(java.util.function.BiFunction<String, Integer, Boolean> sink) {
        this.playSink = sink;
    }

    // ---------------- TTS 播报（v1.47：App 进程绑定车机语音服务） ----------------

    /**
     * 播报出口：宿主注入（RootVehicleService -> BridgeBinder.requestAppTtsSink
     * -> binder 回调 App 进程 AISpeechManager.speakAndPriority）。
     * 参数 text=播报文本 / prio=优先级（0~3，0 最高），返回 true=已提交语音服务。
     */
    private java.util.function.BiFunction<String, Integer, Boolean> speakSink;

    /** 宿主 Service 在构造引擎后注入 TTS 出口 */
    public void setSpeakSink(java.util.function.BiFunction<String, Integer, Boolean> sink) {
        this.speakSink = sink;
    }

    // ---------------- v3.64 引擎 → App 推送（方案A：快捷卡状态同步） ----------------

    /**
     * 推送出口：宿主注入（RootVehicleService::pushToApp → appCb.onEvent，
     * socket 模式下 appCb=SockCb 转发到引擎 socket，binder 模式直打 App 回调）。
     * 用途：开关取反执行后同步 App 快捷卡状态 / stopplay 通知 / pavas 写入同步。
     */
    private java.util.function.Consumer<String> notifySink;

    /** 宿主 Service 在构造引擎后注入推送出口 */
    public void setNotifySink(java.util.function.Consumer<String> sink) {
        this.notifySink = sink;
    }

    /** 动作写入成功后登记（selfWrites 有上限，防内存涨；时间窗外的记录在消费时顺手清理） */
    private void markSelfWrite(long prop, int area, int value) {
        synchronized (this) {
            long now = android.os.SystemClock.elapsedRealtime();
            selfWrites.addLast(new SelfWrite(prop, area, value, now));
            while (selfWrites.size() > SELF_WRITE_MAX) {
                selfWrites.removeFirst();
            }
        }
        WriteRegistry.veh(prop, area, value); // v3.63：登记供取反判断（无时间窗）
    }

    /**
     * v3.63 开关取反执行（actExec 串行线程内调用，天然无并发）。
     * 判序：vehicle 先实时回读真值，读不到回落写入登记；audio/limiter 按登记/状态。
     * 防连按：同目标 1s 内静默跳过（登记在成功后，防抖不吞重试）。
     */
    private String execToggle(String ruleName, Action a) throws Exception {
        ToggleTarget t = findToggle(a.method);
        if (t == null) {
            throw new RuntimeException("未知取反目标: " + a.method);
        }
        long now = android.os.SystemClock.elapsedRealtime();
        Long last = lastToggleAt.get(t.id);
        if (last != null && now - last < TOGGLE_DEBOUNCE_MS) {
            record(ruleName + " 取反「" + t.label + "」防抖跳过（间隔<"
                    + (TOGGLE_DEBOUNCE_MS / 1000) + "s）");
            return "{\"ok\":true,\"debounced\":true}";
        }
        String res;
        boolean turnedOn;
        if ("limiter".equals(t.kind)) {
            boolean running = AvasLimiter.status().contains("\"running\":true");
            res = running ? AvasLimiter.stop()
                    : AvasLimiter.start(a.ms > 0 ? a.ms : 1000L);
            turnedOn = !running;
        } else if ("vehicle".equals(t.kind)) {
            Integer cur = null;
            try {
                cur = readIntProp(t.prop);
            } catch (Throwable ignore) {
                cur = WriteRegistry.veh(t.prop, t.area); // 回读失败回落登记
            }
            turnedOn = !(cur != null && cur == t.on);
            int nv = turnedOn ? t.on : t.off;
            markSelfWrite(t.prop, t.area, nv);
            res = hal.writeProp(t.prop, t.area, "{\"int32\":[" + nv + "]}");
        } else { // audio
            if ("setPersonalAVAS".equals(t.method)) {
                // v3.88 取反四态语义：cur≠目标开值 → 进目标模式；再触发写 t.off（0=关，
                // 天然关掉其他模式）。当前为其他模式（如 2）时首次触发=切换到本模式
                int cur = PavasCtl.read();
                if (cur < 0) {
                    Integer mem = WriteRegistry.audio(t.method);
                    cur = mem != null ? mem : 0; // 读失败回落本地记忆
                }
                turnedOn = cur != t.on;
                int nv = turnedOn ? t.on : t.off;
                res = PavasCtl.write(nv);
                if (res.contains("\"error\"")) {
                    lastToggleAt.put(t.id, now);
                    record(ruleName + " 取反「" + t.label + "」失败: " + res);
                    return res;
                }
                int truth = PavasCtl.read();
                if (truth >= 0) {
                    WriteRegistry.audio(t.method, truth);
                    if (notifySink != null) {
                        try {
                            notifySink.accept("{\"t\":\"qk\",\"pavas\":" + truth + "}");
                        } catch (Throwable ignored) {
                        }
                    }
                }
                lastToggleAt.put(t.id, now);
                record(ruleName + " 取反「" + t.label + "」外放 "
                        + pavasName(cur) + "→" + pavasName(truth >= 0 ? truth : nv)
                        + (truth >= 0 && truth != nv ? "（写入" + nv + "后回读不一致!）" : ""));
                return res;
            }
            Integer cur = WriteRegistry.audio(t.method);
            turnedOn = !(cur != null && cur == t.on);
            int nv = turnedOn ? t.on : t.off;
            res = audio.exec("set", t.method + ":" + nv);
            WriteRegistry.audio(t.method, nv);
        }
        lastToggleAt.put(t.id, now); // 成功后才记防抖时刻
        record(ruleName + " 取反「" + t.label + "」-> " + (turnedOn ? "开(" + t.on + ")" : "关(" + t.off + ")"));
        // v3.64 方案A：取反结果推送 App 同步快捷卡状态（id 与 QuickOps IDS 同名）
        if (notifySink != null) {
            try {
                notifySink.accept("{\"t\":\"qk\",\"id\":\"" + t.id + "\",\"st\":"
                        + (turnedOn ? 1 : 0) + "}");
            } catch (Throwable ignored) {
            }
        }
        return res;
    }

    /**
     * 事件是否为本引擎刚写入的回声（ECHO_WINDOW_MS 内）。
     * v1.35 修正：命中后【不移除】登记——一次写入可能广播多帧事件，窗口内全部吞掉；
     * 登记靠窗口过期（懒清理）与上限淘汰回收。
     * 匹配宽松：prop+value 命中即可（兜 HAL 广播 area 与写入 area 不一致）。
     */
    private boolean isSelfEcho(long prop, int area, int value) {
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (this) {
            boolean hit = false;
            for (SelfWrite w : selfWrites) {
                if (now - w.at <= ECHO_WINDOW_MS && w.prop == prop && w.value == value) {
                    hit = true;
                    break;
                }
            }
            // 顺手清理过期登记（ArrayDeque 的 removeIf，Collection 默认实现）
            selfWrites.removeIf(w -> now - w.at > ECHO_WINDOW_MS);
            return hit;
        }
    }

    /** 条件读取：车控域实时 get，取 int32Values[0] */
    private int readIntProp(long propId) throws Exception {
        String raw = hal.getRawProp(propId, 0);
        String v = firstArrVal(raw == null ? "" : raw, "int32Values");
        if (v == null) {
            throw new RuntimeException("属性无 int32 值: 0x" + Long.toHexString(propId));
        }
        return (int) Double.parseDouble(v);
    }

    // ---------------- 订阅管理：启用规则触发属性并集 ----------------

    /**
     * 按当前启用规则的触发属性并集重建订阅。
     * @return null=成功；非 null=错误描述
     */
    private String resubscribeLocked() throws Exception {
        try {
            hal.unsubscribe(engineListener);
        } catch (Throwable ignored) {
        }
        LinkedHashSet<Long> props = new LinkedHashSet<>();
        for (Rule r : rules) {
            if (r.enabled && r.trigProp != 0) {
                props.add(r.trigProp);
            }
        }
        if (props.isEmpty()) {
            return null; // 无启用规则：不订阅也算成功（引擎 running 但闲置）
        }
        StringBuilder pj = new StringBuilder("[");
        boolean first = true;
        for (Long p : props) {
            if (!first) pj.append(',');
            pj.append("{\"prop\":").append(p).append(",\"areaId\":0,\"sampleRate\":0}");
            first = false;
        }
        pj.append(']');
        String r = hal.subscribe(pj.toString(), engineListener);
        return (r != null && r.contains("\"error\"")) ? r : null;
    }

    /** 仅当触发属性并集变化时才重订阅（启停不影响并集时省一次 HAL 调用） */
    private String resubscribeIfTriggersChangedLocked() throws Exception {
        LinkedHashSet<Long> now = new LinkedHashSet<>();
        for (Rule r : rules) {
            if (r.enabled && r.trigProp != 0) {
                now.add(r.trigProp);
            }
        }
        if (now.equals(lastSubscribed)) {
            return null;
        }
        lastSubscribed = now;
        return resubscribeLocked();
    }

    private LinkedHashSet<Long> lastSubscribed = new LinkedHashSet<>();

    private int enabledCount() {
        int n = 0;
        for (Rule r : rules) {
            if (r.enabled) n++;
        }
        return n;
    }

    private Rule findLocked(String name) {
        for (Rule r : rules) {
            if (r.name != null && r.name.equals(name)) {
                return r;
            }
        }
        return null;
    }

    // ---------------- 磁盘持久化 ----------------

    private void loadRules() throws Exception {
        rules.clear();
        String json = readStore();
        if (json != null && json.trim().startsWith("[")) {
            try {
                rules.addAll(parseRuleArray(json));
                record("规则已从磁盘恢复: " + rules.size() + " 条");
                return;
            } catch (Throwable t) {
                // v3.66 自愈：v3.64/v3.65 的序列化 bug 会落盘 "]}" 双闭合文件（每条规则
                // 多一个 ]）——合法规则文件中 "]]}" 不可能出现（对象闭前不可能连续两个
                // 数组闭），循环替换清洗后重试一次，救回旧坏文件里的规则
                String healed = json;
                for (int i = 0; i < 16 && healed.contains("]]}"); i++) {
                    healed = healed.replace("]]}", "]}");
                }
                if (!healed.equals(json)) {
                    try {
                        rules.addAll(parseRuleArray(healed));
                        record("检测到 v3.64/v3.65 落盘坏文件（多余 ]），已自动修复并恢复 "
                                + rules.size() + " 条规则");
                        saveRules(); // 用修复后的序列化器重写规范文件
                        return;
                    } catch (Throwable t2) {
                        record("坏文件自愈清洗后仍解析失败: " + t2);
                    }
                }
                // v3.64b：坏文件先改名备份再重建，绝不静默覆盖丢用户规则
                try {
                    java.io.File f = new java.io.File(storePath);
                    java.io.File bak = new java.io.File(storePath + ".corrupt-"
                            + System.currentTimeMillis());
                    if (f.renameTo(bak)) {
                        record("磁盘规则解析失败，原文件已备份为 "
                                + bak.getName() + " -> " + t);
                    }
                } catch (Throwable ignored) {
                }
                record("磁盘规则解析失败，按空表运行: " + t);
            }
        }
        saveRules();
        record("无已存规则，空表运行（请在 App「规则」里新建）");
    }

    private void saveRules() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rules.size(); i++) {
            if (i > 0) sb.append(',');
            try {
                sb.append(ruleToJson(rules.get(i)));
            } catch (Throwable t) {
                // v3.64b：单条规则序列化失败只跳过该条，绝不拖垮整个保存
                //（旧版异常会让 addRule 在 rules.add 之后抛出——内存有规则、磁盘没落盘）
                record("规则序列化失败，本条未保存: " + rules.get(i).name + " -> " + t);
            }
        }
        sb.append(']');
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(storePath);
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
            try {
                Runtime.getRuntime().exec(new String[]{"chmod", "666", storePath});
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            record("规则保存失败(" + storePath + "): " + t.getMessage());
        }
    }

    private String readStore() {
        try {
            java.io.File f = new java.io.File(storePath);
            if (!f.exists()) return null;
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) f.length() + 1];
            int n = in.read(buf);
            in.close();
            return n > 0 ? new String(buf, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- JSON：序列化 ----------------

    static String ruleToJson(Rule r) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"name\":\"").append(esc(r.name)).append('"');
        sb.append(",\"enabled\":").append(r.enabled);
        if (r.manual) {
            sb.append(",\"manual\":true");
        }
        if (r.pinned) {
            sb.append(",\"pinned\":true");
        }
        // v3.74 按键屏蔽下线：不再序列化 shieldKey（字段解析兼容保留，恒 false）
        sb.append(",\"trigProp\":").append(r.trigProp);
        sb.append(",\"trigOp\":\"").append(r.trigOp).append('"');
        sb.append(",\"trigVal\":").append(r.trigValue);
        sb.append(",\"trigVal2\":").append(r.trigValue2);
        sb.append(",\"retry\":").append(r.retry);
        sb.append(",\"cooldown\":").append(r.cooldownMs);
        sb.append(",\"conds\":[").append(condsToJson(r.conds)).append(']');
        sb.append(",\"actions\":[").append(actionsToJson(r.actions)).append(']');
        if (r.exitActions.length > 0) {
            sb.append(",\"exitActions\":[").append(actionsToJson(r.exitActions)).append(']');
        }
        if (r.bConds != null) { // v3.98 单层分支
            sb.append(",\"branch\":{\"conds\":[").append(condsToJson(r.bConds))
                    .append("],\"then\":[").append(actionsToJson(r.bThen))
                    .append("],\"else\":[").append(actionsToJson(r.bElse)).append("]}");
        }
        // v3.66 修复：v3.64 重构时 actions/exitActions 数组闭合已前移到上面的 append(']')，
        // 此处残留的旧 "]}" 会多吐一个 ]，导致每条规则 JSON 非法——落盘后无法回载（重启归0）、
        // listRules 输出无法被 App 解析（列表空）、编辑回填失败。仅闭合规则对象本身。
        sb.append('}');
        return sb.toString();
    }

    /** v3.98 条件数组序列化（规则级/分支条件共用） */
    private static String condsToJson(Cond[] cs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cs.length; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"label\":\"").append(esc(cs[i].label))
                    .append("\",\"prop\":").append(cs[i].prop)
                    .append(",\"op\":\"").append(cs[i].op).append('"')
                    .append(",\"value\":").append(cs[i].value)
                    .append(",\"value2\":").append(cs[i].value2);
            if (cs[i].ref != null) { // v3.96 值引用变量
                sb.append(",\"ref\":\"").append(esc(cs[i].ref)).append('"');
            }
            if (cs[i].lv != null) { // v3.99 左值变量（判断变量本身）
                sb.append(",\"lv\":\"").append(esc(cs[i].lv)).append('"');
            }
            sb.append('}');
        }
        return sb.toString();
    }

    /** v3.64 动作数组序列化（进入/退出动作共用） */
    private static String actionsToJson(Action[] list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.length; i++) {
            Action a = list[i];
            if (i > 0) sb.append(',');
            if (Action.T_DELAY.equals(a.type)) {
                sb.append("{\"type\":\"delay\",\"ms\":").append(a.ms).append('}');
            } else if (Action.T_TOGGLE.equals(a.type)) {
                sb.append("{\"type\":\"toggle\",\"target\":\"").append(esc(a.method))
                        .append("\",\"ms\":").append(a.ms).append('}');
            } else if (Action.T_PLAY.equals(a.type)) {
                sb.append("{\"type\":\"play\",\"path\":\"").append(esc(a.path))
                        .append("\",\"usage\":").append(a.usage);
                if (a.ms == 1) { // v3.64：循环播放标志（ms 字段复用）
                    sb.append(",\"loop\":1");
                }
                sb.append('}');
            } else if (Action.T_STOP.equals(a.type)) {
                sb.append("{\"type\":\"stopplay\"}");
            } else if (Action.T_MEDIA.equals(a.type)) { // v3.68 媒体控制
                sb.append("{\"type\":\"media\",\"method\":\"").append(esc(a.method)).append("\"}");
            } else if (Action.T_SPEAK.equals(a.type)) {
                sb.append("{\"type\":\"speak\",\"text\":\"").append(esc(a.path))
                        .append("\",\"prio\":").append(a.usage).append('}');
            } else if (Action.T_VAR.equals(a.type)) { // v3.96 全局变量
                sb.append("{\"type\":\"var\",\"name\":\"").append(esc(a.name))
                        .append("\",\"op\":\"").append(esc(a.method))
                        .append("\",\"value\":").append(a.value).append('}');
            } else if (Action.T_APP.equals(a.type)) { // v3.106 打开应用
                sb.append("{\"type\":\"app\",\"method\":\"").append(esc(a.method)).append("\"}");
            } else if (Action.T_KILL.equals(a.type)) { // v3.109 关闭应用
                sb.append("{\"type\":\"killapp\",\"method\":\"").append(esc(a.method)).append("\"}");
            } else if (Action.T_AUDIO.equals(a.type)) {
                if (a.ref != null) { // v3.96 值引用变量
                    sb.append("{\"type\":\"audio\",\"method\":\"").append(esc(a.method))
                            .append("\",\"value\":0,\"ref\":\"@").append(esc(a.ref)).append("\"}");
                } else {
                    sb.append("{\"type\":\"audio\",\"method\":\"").append(esc(a.method))
                            .append("\",\"value\":").append(a.value).append('}');
                }
            } else if (a.ref != null) { // v3.96 vehicle 值引用变量
                sb.append("{\"type\":\"vehicle\",\"prop\":").append(a.propId)
                        .append(",\"area\":").append(a.area)
                        .append(",\"value\":0,\"ref\":\"@").append(esc(a.ref)).append("\"}");
            } else {
                sb.append("{\"type\":\"vehicle\",\"prop\":").append(a.propId)
                        .append(",\"area\":").append(a.area)
                        .append(",\"value\":").append(a.value).append('}');
            }
        }
        return sb.toString();
    }

    // ---------------- JSON：手写解析（平衡括号切片，无第三方依赖） ----------------

    /** 解析规则数组顶层 [ {...}, {...} ] */
    static ArrayList<Rule> parseRuleArray(String json) throws Exception {
        ArrayList<Rule> out = new ArrayList<>();
        for (String obj : sliceArrayObjects(json)) {
            Rule r = parseRule(obj);
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    static Rule parseRule(String json) {
        try {
            String name = strField(json, "name");
            boolean enabled = !"false".equals(rawField(json, "enabled"));
            boolean manual = "true".equals(rawField(json, "manual"));
            boolean pinned = "true".equals(rawField(json, "pinned"));
            // 手动触发规则无触发属性/值（存 0）；属性触发规则两字段必须齐
            String trigStr = numField(json, "trigProp");
            String tvStr = numField(json, "trigVal");
            if (name == null) {
                return null;
            }
            if (!manual && (trigStr == null || tvStr == null)) {
                return null;
            }
            long trigProp = trigStr == null ? 0 : Long.parseLong(trigStr);
            int trigVal = tvStr == null ? 0 : (int) Double.parseDouble(tvStr);
            if (manual) {
                trigProp = 0; // 防御：手动规则绝不订阅属性
            }
            String trigOp = normOp(rawField(json, "trigOp"));
            int trigVal2 = parseIntOr(numField(json, "trigVal2"), trigVal);
            int retry = parseIntOr(numField(json, "retry"), 0);
            int cooldownMs = Math.max(0, parseIntOr(numField(json, "cooldown"), 0));
            // conds（v3.98 抽公共方法：规则级条件与分支条件共用格式）
            ArrayList<Cond> conds = parseCondList(json);
            // actions（上限 MAX_ACTIONS 防呆）+ exitActions（v3.64 场景规则）
            ArrayList<Action> actions = parseActionList(json, "actions", MAX_ACTIONS);
            ArrayList<Action> exitActions = parseActionList(json, "exitActions", MAX_ACTIONS);
            // v3.98 单层分支（可选字段：老 App 忽略未知字段，含分支规则在旧版上不生效）
            String branch = objField(json, "branch");
            ArrayList<Cond> bCondsL = branch == null ? new ArrayList<>() : parseCondList(branch);
            ArrayList<Action> bThen = branch == null
                    ? new ArrayList<>() : parseActionList(branch, "then", MAX_ACTIONS);
            ArrayList<Action> bElse = branch == null
                    ? new ArrayList<>() : parseActionList(branch, "else", MAX_ACTIONS);
            if (actions.isEmpty() && (bCondsL.isEmpty() || bThen.isEmpty())) {
                return null; // 无动作的规则无意义（有分支时主干可空，但分支条件+then 必须齐）
            }
            Rule r = new Rule(name, trigProp, trigOp, trigVal, trigVal2,
                    conds.toArray(new Cond[0]), actions.toArray(new Action[0]),
                    exitActions.toArray(new Action[0]),
                    retry, cooldownMs, enabled, false,
                    bCondsL.toArray(new Cond[0]),
                    bThen.toArray(new Action[0]), bElse.toArray(new Action[0]));
            r.manual = manual;
            r.pinned = pinned;
            // v3.74 按键屏蔽下线：字段兼容读取恒 false（旧 JSON 带 shieldKey:true 也不生效）
            r.shieldKey = false;
            // P6 回显字段（只有 listRules 的 JSON 带，磁盘 JSON 无则取缺省）
            r.lastAgoMs = parseIntOr(numField(json, "lastAgoMs"), -1);
            r.listSkips = parseIntOr(numField(json, "skips"), 0);
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    /** v3.98 条件数组解析（规则级/分支条件共用格式；无 ref 视为常量比较） */
    private static ArrayList<Cond> parseCondList(String json) {
        ArrayList<Cond> out = new ArrayList<>();
        for (String c : arrayObjects(json, "conds")) {
            String label = strField(c, "label");
            String p = numField(c, "prop");
            String v = numField(c, "value");
            if (p != null && v != null) {
            String cref = strField(c, "ref"); // v3.96 值引用变量
            String clv = strField(c, "lv"); // v3.99 左值变量（判断变量本身）
            out.add(new Cond(label == null ? "条件" : label,
                    Long.parseLong(p),
                    normOp(rawField(c, "op")),
                    (int) Double.parseDouble(v),
                    parseIntOr(numField(c, "value2"), 0),
                    cref != null && cref.length() > 1 ? cref : null,
                    clv != null && clv.length() > 0 ? clv : null));
            }
        }
        return out;
    }

    /** v3.98 嵌套对象字段切片：提取 "key":{...} 平衡大括号的完整子串（无则 null） */
    private static String objField(String json, String key) {
        int i = json.indexOf("\"" + key + "\":");
        if (i < 0) {
            return null;
        }
        int open = json.indexOf('{', i);
        if (open < 0) {
            return null;
        }
        int close = matching(json, open);
        if (close < 0) {
            return null;
        }
        return json.substring(open, close + 1);
    }

    /**
     * v3.106 root 直启应用（monkey LAUNCHER 式，悬浮球常用应用 v3.06 同款）。
     * 返回 null=已发出启动；非 null=错误描述（8 秒超时防挂死）。
     * monkey 返回码 0=成功（事件注入完成）；包名不存在输出 "No activities found"。
     */
    private static String execMonkey(String pkg) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/monkey",
                    "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                byte[] buf = new byte[2048];
                int n;
                try (java.io.InputStream in = p.getInputStream()) {
                    while ((n = in.read(buf)) > 0 && bos.size() < 8192) {
                        bos.write(buf, 0, n);
                    }
                } catch (Throwable ignored) {
                }
            }, "monkey-exec");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return "monkey 超时";
            }
            reader.join(1000);
            if (p.exitValue() != 0) {
                String out = bos.toString("UTF-8");
                return "exit=" + p.exitValue() + " " + out.trim();
            }
            return null;
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }

    /**
     * v3.109 root 强杀应用（am force-stop，悬浮球退出应用同款）。
     * 返回 null=已执行；非 null=错误描述（8 秒超时防挂死）。
     * 包名不存在 am force-stop 静默返回 0，不区分「无包可杀」。
     */
    private static String execKillApp(String pkg) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"am", "force-stop", pkg});
            boolean done = p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return "am force-stop 超时";
            }
            return null;
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }

    /** v3.64 动作列表解析（进入/退出动作共用；key=JSON 数组字段名，max=步数上限） */
    private static ArrayList<Action> parseActionList(String json, String key, int max) {
        ArrayList<Action> actions = new ArrayList<>();
        for (String a : arrayObjects(json, key)) {
            if (actions.size() >= max) {
                break;
            }
            String type = rawField(a, "type");
            if (Action.T_DELAY.equals(type)) {
                int ms = parseIntOr(numField(a, "ms"), 0);
                if (ms > 0) {
                    actions.add(Action.delay(ms));
                }
                continue;
            }
            if (Action.T_VAR.equals(type)) { // v3.96 全局变量
                String nm = strField(a, "name");
                String op = strField(a, "op");
                String v = numField(a, "value");
                if (nm != null && !nm.isEmpty() && op != null
                        && ("set".equals(op) || "add".equals(op) || "sub".equals(op))
                        && v != null) {
                    actions.add(Action.var(nm, op, (int) Double.parseDouble(v)));
                }
                continue;
            }
            if (Action.T_TOGGLE.equals(type)) { // v3.63 开关取反
                String tgt = strField(a, "target");
                if (tgt != null && findToggle(tgt) != null) {
                    actions.add(Action.toggle(tgt,
                            parseIntOr(numField(a, "ms"), 1000)));
                }
                continue;
            }
            if (Action.T_PLAY.equals(type)) {
                String p = strField(a, "path");
                if (p != null && !p.isEmpty()) {
                    boolean loop = parseIntOr(numField(a, "loop"), 0) == 1; // v3.64
                    actions.add(Action.play(p,
                            parseIntOr(numField(a, "usage"),
                                    android.media.AudioAttributes.USAGE_MEDIA), loop));
                }
                continue;
            }
            if (Action.T_STOP.equals(type)) { // v3.64 停止播放
                actions.add(Action.stop());
                continue;
            }
            if (Action.T_MEDIA.equals(type)) { // v3.68 媒体控制
                String m = strField(a, "method");
                // v3.76 白名单补齐：v3.75 会话直派 method（snext/sprev/spause）此前
                // 未加进解析白名单，含该动作的规则保存即报「JSON 解析失败」；
                // 同时兼容 v3.72 定向键 pause/play（引擎执行链保留的旧 JSON）
                if (m != null && ("next".equals(m) || "prev".equals(m)
                        || "playpause".equals(m) || "pause".equals(m)
                        || "play".equals(m)
                        || "snext".equals(m) || "sprev".equals(m)
                        || "spause".equals(m))) {
                    actions.add(Action.media(m));
                }
                continue;
            }
            if (Action.T_SPEAK.equals(type)) {
                String t = strField(a, "text");
                if (t != null && !t.isEmpty()) {
                    actions.add(Action.speak(t,
                            Math.max(0, Math.min(3,
                                    parseIntOr(numField(a, "prio"), 1)))));
                }
                continue;
            }
            if (Action.T_APP.equals(type)) { // v3.106 打开应用（包名白名单字符，防注入）
                String pkg = strField(a, "method");
                if (pkg != null && pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")) {
                    actions.add(Action.app(pkg));
                }
                continue;
            }
            if (Action.T_KILL.equals(type)) { // v3.109 关闭应用（同包名白名单防注入）
                String pkg = strField(a, "method");
                if (pkg != null && pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")) {
                    actions.add(Action.killApp(pkg));
                }
                continue;
            }
            String v = numField(a, "value");
            String ref = strField(a, "ref"); // v3.96 写入值引用变量（无 value 字段）
            if (v == null && (ref == null || ref.length() < 2)) {
                continue;
            }
            int val = v == null ? 0 : (int) Double.parseDouble(v);
            if (Action.T_AUDIO.equals(type)) {
                String m = strField(a, "method");
                if (m != null) {
                    actions.add(ref != null && ref.length() > 1
                            ? Action.audioRef(m, ref.substring(1))
                            : Action.audio(m, val));
                }
            } else { // vehicle（缺 type 防御按 vehicle）
                String p = numField(a, "prop");
                String ar = numField(a, "area");
                if (p != null) {
                    actions.add(ref != null && ref.length() > 1
                            ? Action.vehicleRef(Long.parseLong(p),
                            ar == null ? 0 : (int) Double.parseDouble(ar), ref.substring(1))
                            : Action.vehicle(Long.parseLong(p),
                            ar == null ? 0 : (int) Double.parseDouble(ar), val));
                }
            }
        }
        return actions;
    }

    /** 取 "key":[ ... ] 中所有平衡的 {...} 对象 */
    private static ArrayList<String> arrayObjects(String json, String key) {
        ArrayList<String> out = new ArrayList<>();
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) return out;
        int open = json.indexOf('[', i);
        if (open < 0) return out;
        int close = matching(json, open);
        if (close < 0) return out;
        String arr = json.substring(open + 1, close);
        int p = 0;
        while (p < arr.length()) {
            int ob = arr.indexOf('{', p);
            if (ob < 0) break;
            int cb = matching(arr, ob);
            if (cb < 0) break;
            out.add(arr.substring(ob, cb + 1));
            p = cb + 1;
        }
        return out;
    }

    /** 返回与 s[open]（'{' 或 '['）配对的闭合下标；跳过字符串字面量 */
    private static int matching(String s, int open) {
        char oc = s.charAt(open);
        char cc = oc == '{' ? '}' : ']';
        int depth = 0;
        boolean inStr = false;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == oc) {
                depth++;
            } else if (c == cc) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** "key":"value" 字符串字段 */
    private static String strField(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int s = i + needle.length();
        StringBuilder sb = new StringBuilder();
        for (int p = s; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '\\' && p + 1 < json.length()) {
                sb.append(json.charAt(++p));
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * "key":number / "key":true / "key":false / "key":"字符串" 原始字段值。
     * v1.39 修复：旧版只认裸 token（数字/布尔），遇到带引号字符串值（如 "type":"play"）
     * 会因首字符是引号而返回 null —— 导致 play/audio/delay 动作 type 匹配全失败、
     * 动作被静默丢弃（只剩单个动作的规则直接解析失败 = 保存不上）；
     * trigOp 也从未真正生效（normOp(null)=eq 把 gt/lt/range 静默降级）。
     */
    private static String rawField(String json, String key) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int s = i + needle.length();
        while (s < json.length() && json.charAt(s) == ' ') s++;
        if (s < json.length() && json.charAt(s) == '"') {
            // 带引号字符串值：提取到闭合引号，处理 \\" 与 \\\\ 转义
            s++;
            StringBuilder sb = new StringBuilder();
            while (s < json.length()) {
                char c = json.charAt(s);
                if (c == '\\' && s + 1 < json.length()) {
                    sb.append(json.charAt(++s));
                    continue;
                }
                if (c == '"') {
                    break;
                }
                sb.append(c);
                s++;
            }
            return sb.toString();
        }
        int e = s;
        while (e < json.length() && (Character.isLetterOrDigit(json.charAt(e))
                || json.charAt(e) == '.' || json.charAt(e) == '-')) {
            e++;
        }
        return e == s ? null : json.substring(s, e);
    }

    private static String numField(String json, String key) {
        String r = rawField(json, key);
        if (r == null) return null;
        return Character.isDigit(r.charAt(0)) || r.charAt(0) == '-' ? r : null;
    }

    private static int parseIntOr(String s, int def) {
        try {
            return s == null ? def : (int) Double.parseDouble(s);
        } catch (Exception e) {
            return def;
        }
    }

    // ---------------- 记录与工具 ----------------

    private synchronized void record(String msg) {
        recent.addFirst(msg + " @" + hhmmss());
        while (recent.size() > 8) {
            recent.removeLast();
        }
        Trace.write(msg);
        // v3.71：执行记录实时推送到 App 日志区（此前只进引擎内存 recent + Trace 文件，
        // 用户触发媒体动作后日志区什么都看不到，排查盲区）。异步推送——record 持引擎锁，
        // socket writeLine 若阻塞会卡死全部引擎操作，故丢独立守护线程。
        pushLog(msg);
    }

    /** 引擎记录 -> App 日志区的专用推送线程（单条守护线程，避免持锁做 IO） */
    private final java.util.concurrent.ExecutorService logExec =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rule-log-push");
                t.setDaemon(true);
                return t;
            });

    /** 推送一条记录到 App 日志区（{"t":"log","msg":...}，App 端 AppCore.onEvent 拦截分发） */
    private void pushLog(String msg) {
        final java.util.function.Consumer<String> sink = notifySink;
        if (sink == null) {
            return; // App 未连接（引擎独立运行时记录仍留在 recent + Trace）
        }
        final String payload = "{\"t\":\"log\",\"msg\":\"" + esc(msg) + "\"}";
        logExec.execute(() -> {
            try {
                sink.accept(payload);
            } catch (Throwable ignored) {
            }
        });
    }

    private String recentJson() {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String s : recent) {
            if (!first) sb.append(',');
            sb.append('"').append(esc(s)).append('"');
            first = false;
        }
        return sb.append(']').toString();
    }

    private static String shortProp(long prop) {
        return "0x" + Long.toHexString(prop);
    }

    private static String gearName(int v) {
        switch (v) {
            case 0: return "维持(0)";
            case 1: return "P(1)";
            case 2: return "R(2)";
            case 3: return "N(3)";
            case 4: return "D(4)";
            case 5: return "S(5)";
            default: return String.valueOf(v);
        }
    }

    private static String hhmmss() {
        return android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())
                .toString();
    }

    private static String jsonNum(String json, String key) {
        return rawField(json, key);
    }

    static String firstArrVal(String json, String key) {
        String needle = "\"" + key + "\":[";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int s = i + needle.length(), e = s;
        while (e < json.length() && (Character.isDigit(json.charAt(e))
                || json.charAt(e) == '.' || json.charAt(e) == '-')) {
            e++;
        }
        return (e == s) ? null : json.substring(s, e);
    }

    /** v1.43：取数值数组第 idx 个元素（firstArrVal 的下标扩展，用于 HW_KEY_INPUT）。
     *  包级可见：v1.44 App 进程按键捕获复用同一解析。 */
    static String arrValAt(String json, String key, int idx) {
        String needle = "\"" + key + "\":[";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int p = i + needle.length();
        for (int n = 0; n < idx; n++) {
            while (p < json.length() && (Character.isDigit(json.charAt(p))
                    || json.charAt(p) == '.' || json.charAt(p) == '-')) {
                p++;
            }
            if (p < json.length() && json.charAt(p) == ',') {
                p++;
            } else {
                return null; // 元素不够
            }
        }
        int e = p;
        while (e < json.length() && (Character.isDigit(json.charAt(e))
                || json.charAt(e) == '.' || json.charAt(e) == '-')) {
            e++;
        }
        return (e == p) ? null : json.substring(p, e);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    /** 取顶层 [ ] 中所有平衡 {...} 对象（供 parseRuleArray） */
    static ArrayList<String> sliceArrayObjects(String json) {
        ArrayList<String> out = new ArrayList<>();
        int open = json.indexOf('[');
        if (open < 0) return out;
        int close = matching(json, open);
        if (close < 0) close = json.length();
        String arr = json.substring(open + 1, close);
        int p = 0;
        while (p < arr.length()) {
            int ob = arr.indexOf('{', p);
            if (ob < 0) break;
            int cb = matching(arr, ob);
            if (cb < 0) break;
            out.add(arr.substring(ob, cb + 1));
            p = cb + 1;
        }
        return out;
    }
}
