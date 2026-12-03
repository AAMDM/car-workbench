package com.example.vehiclespeed;

import android.os.IBinder;
import android.os.RemoteException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v1.48：App 侧 IVehicleBridge 的本地 socket 实现（内置 ADB 通道）。
 *
 * 与 Shizuku 的 binder 代理同接口互换：方法签名/返回 JSON 完全一致，
 * 底层从 binder transact 换成 127.0.0.1:15730 的 JSON 行协议。
 * 回调方向（引擎 -> App）：事件推送 fire-and-forget（eventCb 进程内直调）；
 * 播放/播报是引擎的同步请求，在此等 doPlay/doTts 完成后回 ret。
 */
public class SocketBridge implements IVehicleBridge {

    /** 引擎侧意外断开回调（主动 close/destroy 不触发；b=断开的通道实例，用于过滤陈旧通知） */
    public interface Dead {
        void onDead(String why, SocketBridge b);
    }

    private static final int CALL_TIMEOUT_MS = 30_000;

    private final LineSocket ls;
    private final IVehicleEventCallback cb;
    private final Dead deadCb;
    private final AtomicLong seq = new AtomicLong();
    private final ConcurrentHashMap<Long, Pending> pend = new ConcurrentHashMap<>();
    private volatile boolean closed = false;

    private static final class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile String ret;
        volatile String err;
    }

    public SocketBridge(LineSocket ls, IVehicleEventCallback cb, Dead deadCb) {
        this.ls = ls;
        this.cb = cb;
        this.deadCb = deadCb;
        Thread reader = new Thread(this::readLoop, "vs-bridge-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void readLoop() {
        try {
            ls.sock().setSoTimeout(0);
            ls.sock().setKeepAlive(true); // v3.54：TCP 保活兜底（系统级参数长，仅辅助）
            while (!closed) {
                String line = ls.readLine();
                if (line == null) {
                    break;
                }
                onLine(line);
            }
        } catch (Throwable ignored) {
        }
        boolean unexpected = !closed;
        closed = true;
        for (Pending p : pend.values()) {
            p.err = "引擎连接已断开";
            p.latch.countDown();
        }
        pend.clear();
        try {
            ls.close();
        } catch (Throwable ignored) {
        }
        if (unexpected && deadCb != null) {
            deadCb.onDead("socket 已断开", this);
        }
    }

    private void onLine(String line) {
        try {
            JSONObject o = new JSONObject(line);
            String t = o.optString("t");
            if ("ret".equals(t)) {
                Pending p = pend.remove(o.optLong("id"));
                if (p != null) {
                    p.ret = o.isNull("r") ? null : o.optString("r", null);
                    p.err = o.has("e") ? o.optString("e") : null;
                    p.latch.countDown();
                }
            } else if ("ev".equals(t)) {
                if (cb != null) {
                    cb.onEvent(o.optString("d"));
                }
            } else if ("req".equals(t)) {
                handleReq(o);
            } else if ("bye".equals(t)) {
                // v3.56：引擎拒绝本端（现有客户端活跃期）。随后引擎关 socket → EOF →
                // onEngineDead → 看门狗按退避节奏重试，待对方真正死亡后接管，不会风暴
                AppCore.log("⚠ 引擎暂拒本端连接（" + o.optString("e")
                        + "），看门狗将退避重试");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 引擎同步请求（onPlay/onTts）-> App 进程执行 -> 回 ret */
    private void handleReq(JSONObject o) {
        long id = o.optLong("id");
        boolean r = false;
        try {
            JSONArray a = o.optJSONArray("a");
            String m = o.optString("m");
            if ("onPlay".equals(m) && a != null) {
                r = cb.onPlay(a.getString(0), (int) a.getLong(1));
            } else if ("onTts".equals(m) && a != null) {
                r = cb.onTts(a.getString(0), (int) a.getLong(1));
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONObject resp = new JSONObject();
            resp.put("t", "ret");
            resp.put("id", id);
            resp.put("r", r);
            ls.writeLine(resp.toString());
        } catch (Throwable ignored) {
        }
    }

    private String call(String m, Object... a) throws RemoteException {
        if (closed) {
            throw new RemoteException("引擎未连接");
        }
        long id = seq.incrementAndGet();
        Pending p = new Pending();
        pend.put(id, p);
        try {
            JSONObject o = new JSONObject();
            o.put("t", "call");
            o.put("id", id);
            o.put("m", m);
            JSONArray arr = new JSONArray();
            if (a != null) {
                for (Object x : a) {
                    arr.put(x == null ? JSONObject.NULL : x);
                }
            }
            o.put("a", arr);
            ls.writeLine(o.toString());
        } catch (Throwable t) {
            pend.remove(id);
            throw new RemoteException("发送失败: " + t.getMessage());
        }
        try {
            if (!p.latch.await(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                pend.remove(id);
                throw new RemoteException("引擎无响应（" + CALL_TIMEOUT_MS / 1000 + "s 超时）");
            }
        } catch (InterruptedException e) {
            pend.remove(id);
            throw new RemoteException("等待被中断");
        }
        if (p.err != null) {
            throw new RemoteException(p.err);
        }
        return p.ret;
    }

    /** v3.57 测试直调口：不走 AIDL 接口的方法名直调（AVAS 限速解除等测试功能）。
     *  仅在 ADB 引擎通道（SocketBridge）下可用；Shizuku binder 通道不支持。 */
    public String rawCall(String m, Object... a) throws RemoteException {
        return call(m, a);
    }

    // ---------------- IVehicleBridge（与 AIDL 代理同语义，方法名=分发键） ----------------

    @Override
    public String getMode() throws RemoteException {
        return call("getMode");
    }

    @Override
    public String setMode(int mode) throws RemoteException {
        return call("setMode", mode);
    }

    @Override
    public String getRawProp(long propId, int areaId) throws RemoteException {
        return call("getRawProp", propId, areaId);
    }

    @Override
    public void destroy() throws RemoteException {
        try {
            call("destroy");
        } catch (Throwable ignored) {
        }
        close();
    }

    @Override
    public String info() throws RemoteException {
        return call("info");
    }

    @Override
    public String subscribe(String propsJson, IVehicleEventCallback cbParam) throws RemoteException {
        // 回调实体在构造时已持有（进程内直调），引擎侧注入的是它的 socket 适配器
        return call("subscribe", propsJson);
    }

    @Override
    public String unsubscribe() throws RemoteException {
        return call("unsubscribe");
    }

    @Override
    public String writeProp(long propId, int areaId, String valuesJson) throws RemoteException {
        return call("writeProp", propId, areaId, valuesJson);
    }

    // ---- v2.51 引擎文件服务（转发到引擎 root 进程执行） ----

    @Override
    public String fsFind(String rootsJson, int maxDepth, String extsJson) throws RemoteException {
        return call("fsFind", rootsJson, maxDepth, extsJson);
    }

    @Override
    public String fsRm(String path, String rootsJson) throws RemoteException {
        return call("fsRm", path, rootsJson);
    }

    @Override
    public String shell(String cmd) throws RemoteException {
        return call("shell", cmd);
    }

    @Override
    public String audioExec(String op, String arg) throws RemoteException {
        return call("audioExec", op, arg);
    }

    @Override
    public String startEngine() throws RemoteException {
        return call("startEngine");
    }

    @Override
    public String stopEngine() throws RemoteException {
        return call("stopEngine");
    }

    @Override
    public String engineStatus() throws RemoteException {
        return call("engineStatus");
    }

    @Override
    public String addRule(String ruleJson) throws RemoteException {
        return call("addRule", ruleJson);
    }

    @Override
    public String removeRule(String name) throws RemoteException {
        return call("removeRule", name);
    }

    @Override
    public String setRuleEnabled(String name, boolean enabled) throws RemoteException {
        return call("setRuleEnabled", name, enabled);
    }

    @Override
    public String listRules() throws RemoteException {
        return call("listRules");
    }

    @Override
    public String triggerRule(String name) throws RemoteException {
        return call("triggerRule", name);
    }

    @Override
    public String startKeyCapture() throws RemoteException {
        return call("startKeyCapture");
    }

    @Override
    public String stopKeyCapture() throws RemoteException {
        return call("stopKeyCapture");
    }

    @Override
    public IBinder asBinder() {
        return null;
    }

    /** 主动关闭（不触发 Dead 回调） */
    public void close() {
        closed = true;
        try {
            ls.close();
        } catch (Throwable ignored) {
        }
    }

    /**
     * v3.54 探活：轻量调用（info）+ 短超时。用于看门狗识别「僵尸连接」——
     * 长时间停放/进程冻结后 TCP 半开，读线程永久阻塞、socket EOF/RST 永远到不了，
     * 常规 30s call 超时只抛异常不清状态。返回 false 即探活失败。
     */
    public boolean ping(int timeoutMs) {
        if (closed) {
            return false;
        }
        long id = seq.incrementAndGet();
        Pending p = new Pending();
        pend.put(id, p);
        boolean ok;
        try {
            JSONObject o = new JSONObject();
            o.put("t", "call");
            o.put("id", id);
            o.put("m", "info");
            o.put("a", new JSONArray());
            ls.writeLine(o.toString());
            ok = p.latch.await(timeoutMs, TimeUnit.MILLISECONDS) && p.err == null;
        } catch (Throwable t) {
            ok = false;
        } finally {
            pend.remove(id);
        }
        return ok;
    }

    /**
     * v3.54 探活失败强杀：只关 socket（不置 closed）——读线程的阻塞 read 立刻
     * 抛异常退出，走 readLoop 的 unexpected 分支 → Dead 回调 → AppCore.onEngineDead
     * 清状态 → 看门狗下个节拍正常重连。在途调用的 pend 由 readLoop 统一释放。
     */
    public void forceKill() {
        try {
            ls.close();
        } catch (Throwable ignored) {
        }
    }
}
