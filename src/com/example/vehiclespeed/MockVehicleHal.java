package com.example.vehiclespeed;

// 模拟器 / 无 vehicle HAL 时的回退实现：内存保存驾驶模式（1=节能 2=运动 3=舒适）。
// v1.22 起支持订阅：起一个 daemon 线程每 3s 在 1/2/3 间轮换发模拟事件，
// 用于在没有车机 HAL 时验证「订阅 -> 反向回调 -> UI 刷新」整条管道。
public class MockVehicleHal implements VehicleHal {

    private int mode = 3; // 默认舒适

    @Override
    public int getDriveMode() {
        return mode;
    }

    @Override
    public void setDriveMode(int m) {
        mode = m;
    }

    @Override
    public String getRawProp(long propId, int areaId) {
        // 写过的属性从内存回读（mock 闭环），驾驶模式保持原行为
        String cached = store.get(propId + "_" + areaId);
        if (cached != null) {
            return cached;
        }
        if (propId != PROP_DRIVE_MODE) {
            return "{\"prop\":" + propId + ",\"areaId\":" + areaId
                    + ",\"int32Values\":[],\"floatValues\":[]"
                    + ",\"mock\":true}";
        }
        return "{\"prop\":" + propId + ",\"areaId\":" + areaId
                + ",\"int32Values\":[" + mode + "]"
                + ",\"floatValues\":[]"
                + ",\"mock\":true}";
    }

    // 内存存储：key = propId_areaId -> getRawProp 格式 JSON（写入后可回读）
    private final java.util.HashMap<String, String> store = new java.util.HashMap<>();

    @Override
    public String writeProp(long propId, int areaId, String valuesJson) {
        StringBuilder i32 = new StringBuilder();
        StringBuilder f32 = new StringBuilder();
        extractArray(valuesJson, "int32", i32);
        extractArray(valuesJson, "float", f32);
        String json = "{\"prop\":" + propId + ",\"areaId\":" + areaId
                + ",\"int32Values\":[" + i32 + "]"
                + ",\"floatValues\":[" + f32 + "]"
                + ",\"mock\":true}";
        store.put(propId + "_" + areaId, json);
        // 驾驶模式同步内存 mode（订阅模拟事件也用它）
        if (propId == PROP_DRIVE_MODE && i32.length() > 0) {
            try {
                mode = (int) Float.parseFloat(i32.toString().split(",")[0].trim());
            } catch (Exception ignored) {
            }
        }
        return "{\"ok\":true,\"mock\":true,\"prop\":" + propId + ",\"areaId\":" + areaId + "}";
    }

    /** 从 {"int32":[1,2]} 里提取数组内容到 out */
    private static void extractArray(String json, String key, StringBuilder out) {
        if (json == null) {
            return;
        }
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return;
        }
        int s = json.indexOf('[', i);
        int e = json.indexOf(']', s);
        if (s < 0 || e < 0) {
            return;
        }
        out.append(json, s + 1, e);
    }

    // v1.26 多路并存：listener -> 各自的模拟事件线程
    private final java.util.HashMap<HalEventListener, Thread> mockThreads = new java.util.HashMap<>();

    @Override
    public synchronized String subscribe(String propsJson, HalEventListener listener) {
        if (listener == null) {
            throw new RuntimeException("listener 为空");
        }
        // 幂等：同一 listener 重复订阅先停旧线程
        unsubscribe(listener);
        // 忽略 propsJson 内容：mock 场景固定模拟驾驶模式事件（验证管道用）
        final int[] modes = {1, 2, 3};
        Thread t = new Thread(() -> {
            int i = 0;
            while (!Thread.currentThread().isInterrupted()) {
                int m = modes[i % 3];
                try {
                    listener.onEvent("{\"t\":\"ev\",\"prop\":" + PROP_DRIVE_MODE
                            + ",\"areaId\":0,\"int32\":[" + m + "],\"float\":[],\"mock\":true}");
                } catch (Throwable ignored) {
                    return;
                }
                i++;
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "mock-events");
        t.setDaemon(true);
        t.start();
        mockThreads.put(listener, t);
        return "{\"ok\":true,\"mock\":true,\"count\":1}";
    }

    @Override
    public synchronized String unsubscribe(HalEventListener listener) {
        Thread t = mockThreads.remove(listener);
        if (t == null) {
            return "{\"ok\":true,\"msg\":\"no-sub\"}";
        }
        t.interrupt();
        return "{\"ok\":true,\"mock\":true}";
    }
}
