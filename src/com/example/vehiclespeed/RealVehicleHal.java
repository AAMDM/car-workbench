package com.example.vehiclespeed;

import android.hardware.automotive.vehicle.V2_0.IVehicle;
import android.hardware.automotive.vehicle.V2_0.IVehicleCallback;
import android.hardware.automotive.vehicle.V2_0.StatusCode;
import android.hardware.automotive.vehicle.V2_0.SubscribeOptions;
import android.hardware.automotive.vehicle.V2_0.VehiclePropValue;
import android.os.RemoteException;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 真实 HIDL 调用层（直接调用，非反射）。
 *
 * 当前关注的属性（按车机属性文档）：
 *   HZ_DRIVE_MODE_SET  propId=557844010 (0x2140062a)
 *   INT32 / READ_WRITE / ON_CHANGE / VENDOR / global(areaId=0)
 *   值枚举：1=节能 2=运动 3=舒适
 *
 * HIDL 源码来自车机提供的 android.hardware.automotive.vehicle-V2.0-java，
 * 已随本工程编译进 APK（hidl-src/ + hidl-stub/）。
 */
public class RealVehicleHal implements VehicleHal {

    private static final String TAG = "RealVehicleHal";
    private static final int PROP_DRIVE_MODE = 0x2140062a;

    private final IVehicle service;

    public RealVehicleHal() throws RemoteException {
        this.service = IVehicle.getService();
        if (service == null) {
            throw new RemoteException("IVehicle.getService() 返回 null");
        }
    }

    /**
     * 本机是否存在 vehicle HAL 服务。
     * 手机/模拟器没有 automotive HAL，getService() 返回 null -> 上层回退 Mock。
     */
    public static boolean available() {
        try {
            return IVehicle.getService() != null;
        } catch (Throwable t) {
            Log.w(TAG, "IVehicle.getService() 失败", t);
            return false;
        }
    }

    private VehiclePropValue newPropValue(int propId, int areaId) {
        VehiclePropValue p = new VehiclePropValue();
        p.prop = propId;
        p.areaId = areaId;
        return p;
    }

    /** 异步 get + latch，从 int32Values[0] 取 INT32 值 */
    private int doGetInt(int propId, int areaId) throws Exception {
        final int[] result = {0};
        final int[] status = {StatusCode.OK};
        final CountDownLatch latch = new CountDownLatch(1);

        service.get(newPropValue(propId, areaId), new IVehicle.getCallback() {
            @Override
            public void onValues(int s, VehiclePropValue value) {
                status[0] = s;
                if (s == StatusCode.OK && value != null
                        && value.value.int32Values != null
                        && !value.value.int32Values.isEmpty()) {
                    result[0] = value.value.int32Values.get(0);
                }
                latch.countDown();
            }
        });

        if (!latch.await(3, TimeUnit.SECONDS)) {
            throw new RuntimeException("HAL get 超时（3s 无回调）");
        }
        if (status[0] != StatusCode.OK) {
            throw new RuntimeException("HAL get status=" + statusName(status[0]));
        }
        return result[0];
    }

    @Override
    public int getDriveMode() throws Exception {
        return doGetInt(PROP_DRIVE_MODE, 0);
    }

    @Override
    public void setDriveMode(int mode) throws Exception {
        VehiclePropValue p = newPropValue(PROP_DRIVE_MODE, 0);
        p.value.int32Values.add(mode);
        int status = service.set(p);
        if (status != StatusCode.OK) {
            throw new RuntimeException("HAL set status=" + statusName(status));
        }
    }

    /** 读取任意原始属性：int32Values / floatValues 都带上，通用 */
    @Override
    public String getRawProp(long propId, int areaId) throws Exception {
        final VehiclePropValue[] out = {null};
        final int[] status = {StatusCode.OK};
        final CountDownLatch latch = new CountDownLatch(1);

        service.get(newPropValue((int) propId, areaId), new IVehicle.getCallback() {
            @Override
            public void onValues(int s, VehiclePropValue value) {
                status[0] = s;
                out[0] = value;
                latch.countDown();
            }
        });
        if (!latch.await(3, TimeUnit.SECONDS)) {
            throw new RuntimeException("HAL get 超时（3s 无回调）");
        }
        if (status[0] != StatusCode.OK) {
            throw new RuntimeException("HAL get status=" + statusName(status[0]));
        }

        VehiclePropValue v = out[0];
        StringBuilder i32 = new StringBuilder("[");
        StringBuilder f32 = new StringBuilder("[");
        if (v != null && v.value != null) {
            if (v.value.int32Values != null) {
                for (int i = 0; i < v.value.int32Values.size(); i++) {
                    if (i > 0) i32.append(',');
                    i32.append(v.value.int32Values.get(i));
                }
            }
            if (v.value.floatValues != null) {
                for (int i = 0; i < v.value.floatValues.size(); i++) {
                    if (i > 0) f32.append(',');
                    f32.append(v.value.floatValues.get(i));
                }
            }
        }
        return "{\"prop\":" + propId + ",\"areaId\":" + areaId
                + ",\"int32Values\":" + i32 + "]"
                + ",\"floatValues\":" + f32 + "]}";
    }

    /** 泛化写入：解析 {"int32":[..],"float":[..]} 组 VehiclePropValue 后 service.set */
    private static final Pattern ARR_I32 = Pattern.compile("\"int32\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final Pattern ARR_F32 = Pattern.compile("\"float\"\\s*:\\s*\\[([^\\]]*)\\]");

    @Override
    public String writeProp(long propId, int areaId, String valuesJson) throws Exception {
        if (valuesJson == null || valuesJson.trim().isEmpty()) {
            throw new RuntimeException("valuesJson 为空");
        }
        VehiclePropValue p = newPropValue((int) propId, areaId);
        boolean any = false;

        Matcher mi = ARR_I32.matcher(valuesJson);
        if (mi.find()) {
            for (String s : mi.group(1).split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) {
                    p.value.int32Values.add((int) Long.parseLong(t));
                    any = true;
                }
            }
        }
        Matcher mf = ARR_F32.matcher(valuesJson);
        if (mf.find()) {
            for (String s : mf.group(1).split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) {
                    p.value.floatValues.add(Float.parseFloat(t));
                    any = true;
                }
            }
        }
        if (!any) {
            throw new RuntimeException("valuesJson 无可写入数值: " + valuesJson);
        }

        int status = service.set(p);
        if (status != StatusCode.OK) {
            throw new RuntimeException("HAL set status=" + statusName(status));
        }
        return "{\"ok\":true,\"prop\":" + propId + ",\"areaId\":" + areaId + "}";
    }

    // ---------------- 订阅（HAL 原生 push，无轮询兜底） ----------------
    //
    // 订阅策略（与退役的 HalDaemon 命令通道一致，如今为唯一策略）：
    //   先 sampleRate=0/flags=0（ON_CHANGE 标准形态），被拒再试 flags=EVENTS_FROM_CAR(1)，
    //   两次都失败即报错返回（subscribe 返回 error JSON，不做任何轮询）。
    //
    // v1.26 多路并存：每个 listener 一个 Sub（独立 HAL callback + 独立订阅），
    // App 订阅与规则引擎订阅互不顶替。listener 引用即订阅 key（重复 subscribe 同一
    // listener 先退旧的，实现幂等）。

    private static final class Sub {
        final HalEventListener listener;
        final IVehicleCallback cb;
        final ArrayList<SubscribeOptions> opts;

        Sub(HalEventListener listener, IVehicleCallback cb, ArrayList<SubscribeOptions> opts) {
            this.listener = listener;
            this.cb = cb;
            this.opts = opts;
        }
    }

    private final ArrayList<Sub> subs = new ArrayList<>();

    @Override
    public synchronized String subscribe(String propsJson, HalEventListener listener) throws Exception {
        if (listener == null) {
            throw new RuntimeException("listener 为空");
        }
        // 幂等：同一 listener 重复订阅先退旧的（进程复用/重连场景）
        unsubscribe(listener);
        final ArrayList<SubscribeOptions> opts = parseOptions(propsJson);

        IVehicleCallback cb = new IVehicleCallback.Stub() {
            @Override
            public void onPropertyEvent(ArrayList<VehiclePropValue> values) {
                for (VehiclePropValue v : values) {
                    try {
                        listener.onEvent(propToJson(v));
                    } catch (Throwable ignored) {
                    }
                }
            }

            @Override
            public void onPropertySet(VehiclePropValue propValue) {
            }

            @Override
            public void onPropertySetError(int errorCode, int propId, int areaId) {
                try {
                    listener.onEvent("{\"t\":\"err\",\"msg\":\"onPropertySetError prop="
                            + propId + " area=" + areaId + " code=" + errorCode + "\"}");
                } catch (Throwable ignored) {
                }
            }
        };

        int st = service.subscribe(cb, opts);
        if (st != StatusCode.OK) {
            int st2 = service.subscribe(cb, withFlags(opts, 1 /* EVENTS_FROM_CAR */));
            if (st2 != StatusCode.OK) {
                throw new RuntimeException("subscribe status=" + statusName(st)
                        + "/" + statusName(st2) + "（轮询兜底已禁用）");
            }
        }
        subs.add(new Sub(listener, cb, opts));
        return "{\"ok\":true,\"count\":" + opts.size() + ",\"subs\":" + subs.size() + "}";
    }

    @Override
    public synchronized String unsubscribe(HalEventListener listener) {
        Sub target = null;
        for (Sub s : subs) {
            if (s.listener == listener) {
                target = s;
                break;
            }
        }
        if (target == null) {
            return "{\"ok\":true,\"msg\":\"no-sub\"}";
        }
        subs.remove(target);
        StringBuilder warn = new StringBuilder();
        for (SubscribeOptions o : target.opts) {
            try {
                service.unsubscribe(target.cb, o.propId);
            } catch (Throwable t) {
                warn.append(" prop=").append(o.propId).append(":").append(t.getMessage());
            }
        }
        return "{\"ok\":true,\"subs\":" + subs.size()
                + (warn.length() > 0 ? ",\"warn\":\"" + esc(warn.toString()) + "\"" : "") + "}";
    }

    /** 解析 [{"prop":..,"areaId":..,"sampleRate":..},...]（手写迷你解析，容忍 areaId 字段但不使用：V2_0 SubscribeOptions 无 areaId） */
    private static final Pattern OBJ = Pattern.compile("\\{[^{}]*\\}");
    private static final Pattern KV = Pattern.compile("\"(prop|areaId|sampleRate)\":\\s*(-?[0-9.]+)");

    private static ArrayList<SubscribeOptions> parseOptions(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new RuntimeException("propsJson 为空");
        }
        ArrayList<SubscribeOptions> out = new ArrayList<>();
        Matcher mo = OBJ.matcher(json);
        while (mo.find()) {
            SubscribeOptions o = new SubscribeOptions();
            o.sampleRate = 0f;
            o.flags = 0;
            Matcher mk = KV.matcher(mo.group());
            while (mk.find()) {
                String k = mk.group(1);
                String v = mk.group(2);
                if ("prop".equals(k)) {
                    o.propId = (int) Long.parseLong(v);
                } else if ("sampleRate".equals(k)) {
                    o.sampleRate = Float.parseFloat(v);
                }
                // areaId: V2_0 SubscribeOptions 无此字段，忽略
            }
            if (o.propId != 0) {
                out.add(o);
            }
        }
        if (out.isEmpty()) {
            throw new RuntimeException("propsJson 解析失败: " + json);
        }
        return out;
    }

    private static ArrayList<SubscribeOptions> withFlags(List<SubscribeOptions> opts, int flags) {
        ArrayList<SubscribeOptions> out = new ArrayList<>();
        for (SubscribeOptions o : opts) {
            SubscribeOptions c = new SubscribeOptions();
            c.propId = o.propId;
            c.sampleRate = o.sampleRate;
            c.flags = flags;
            out.add(c);
        }
        return out;
    }

    /** 属性事件 -> 泛化 JSON（int32Values/floatValues 数组全带上，App 端按 prop 自行取数） */
    private static String propToJson(VehiclePropValue v) {
        StringBuilder i32 = new StringBuilder("[");
        StringBuilder f32 = new StringBuilder("[");
        if (v.value != null) {
            if (v.value.int32Values != null) {
                for (int i = 0; i < v.value.int32Values.size(); i++) {
                    if (i > 0) i32.append(',');
                    i32.append(v.value.int32Values.get(i));
                }
            }
            if (v.value.floatValues != null) {
                for (int i = 0; i < v.value.floatValues.size(); i++) {
                    if (i > 0) f32.append(',');
                    f32.append(v.value.floatValues.get(i));
                }
            }
        }
        i32.append(']');
        f32.append(']');
        return "{\"t\":\"ev\",\"prop\":" + v.prop + ",\"areaId\":" + v.areaId
                + ",\"int32\":" + i32 + ",\"float\":" + f32 + "}";
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    private static String statusName(int s) {
        switch (s) {
            case StatusCode.OK: return "OK(0)";
            case StatusCode.TRY_AGAIN: return "TRY_AGAIN(1)";
            case StatusCode.INVALID_ARG: return "INVALID_ARG(2)";
            case StatusCode.NOT_AVAILABLE: return "NOT_AVAILABLE(3)";
            case StatusCode.ACCESS_DENIED: return "ACCESS_DENIED(4)";
            case StatusCode.INTERNAL_ERROR: return "INTERNAL_ERROR(5)";
            default: return String.valueOf(s);
        }
    }
}
