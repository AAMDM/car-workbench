package com.example.vehiclespeed;

import java.util.HashMap;
import java.util.Map;

/**
 * 音频域 Mock：无 IHzAudioControl HAL 时（手机/模拟器）回退，内存模拟。
 * 初值：AVASMode=1(科技)、SoundStage=1(全车)、Firmware=0x0103（模拟）。
 * set 过的值内存保存，get 回读，可在手机上完整验证 UI/链路。
 */
public class MockAudioHal implements AudioHal {

    private final Map<String, Integer> store = new HashMap<>();
    private final Map<String, Integer> setResult = new HashMap<>();

    public MockAudioHal() {
        store.put("getAVASMode", 1);
        store.put("getSoundStage", 1);
        store.put("getDspFirmwareVersion", 0x0103);
    }

    @Override
    public synchronized String exec(String op, String arg) throws Exception {
        if ("set".equals(op)) {
            int colon = arg == null ? -1 : arg.indexOf(':');
            if (colon < 0) {
                throw new RuntimeException("set 参数格式应为 方法名:整数值，实际: " + arg);
            }
            String method = arg.substring(0, colon).trim();
            int value = Integer.parseInt(arg.substring(colon + 1).trim());
            // 统一规则：setXxx -> getXxx 回读；setPersonalAVAS 无读取方法（与真机一致）
            String readKey = "get" + method.substring(3);
            if ("setPersonalAVAS".equals(method)) {
                readKey = null;
            }
            if (readKey != null) {
                store.put(readKey, value);
            }
            setResult.put(method, 0);
            return "{\"ok\":true,\"method\":\"" + method + "\",\"value\":" + value
                    + ",\"result\":0,\"mock\":true}";
        }
        if ("get".equals(op)) {
            String method = arg == null ? "" : arg.trim();
            Integer v = store.get(method);
            if (v == null) {
                throw new RuntimeException("未知 get 方法: " + method);
            }
            return "{\"ok\":true,\"method\":\"" + method + "\",\"value\":" + v + ",\"mock\":true}";
        }
        if ("params".equals(op)) {
            return "{\"ok\":true,\"method\":\"setParameters\",\"mock\":true}";
        }
        throw new RuntimeException("未知 op: " + op);
    }

    @Override
    public String status() {
        return "mock";
    }
}
