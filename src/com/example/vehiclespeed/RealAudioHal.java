package com.example.vehiclespeed;

import android.util.Log;

import com.hozonauto.hardware.dsp.V1_0.IHzAudioControl;

/**
 * 真实音频域：root 进程内直调 com.hozonauto.hardware.dsp@1.0::IHzAudioControl（hwbinder）。
 * 与 RealVehicleHal 平行共存于同一 UserService 进程（车控域 + 音频域双 HAL）。
 */
public class RealAudioHal implements AudioHal {

    private static final String TAG = "RealAudioHal";

    private final IHzAudioControl service;

    public RealAudioHal() throws Exception {
        // retry=true：root 进程刚拉起时 hwservicemanager 注册一定已就绪（HAL 常驻），
        // 保留重试仅作防御；默认实例 default（VINTF manifest 已确认）
        this.service = IHzAudioControl.getService(true);
        if (service == null) {
            throw new RuntimeException("IHzAudioControl/default 获取失败");
        }
    }

    /** 手机/模拟器上没有该 HAL：getService 抛异常 -> available() 返回 false */
    public static boolean available() {
        try {
            IHzAudioControl s = IHzAudioControl.getService(false);
            return s != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public synchronized String exec(String op, String arg) throws Exception {
        if (op == null) {
            throw new RuntimeException("op 为空");
        }
        switch (op) {
            case "set": {
                int colon = arg == null ? -1 : arg.indexOf(':');
                if (colon < 0) {
                    throw new RuntimeException("set 参数格式应为 方法名:整数值，实际: " + arg);
                }
                String method = arg.substring(0, colon).trim();
                final int value = Integer.parseInt(arg.substring(colon + 1).trim());
                switch (method) {
                    case "setPersonalAVAS": {
                        int result = service.setPersonalAVAS(value);
                        return "{\"ok\":true,\"method\":\"setPersonalAVAS\",\"value\":"
                                + value + ",\"result\":" + result + "}";
                    }
                    case "setAVASMode": {
                        service.setAVASMode(value);
                        return ok(method, value);
                    }
                    case "setSoundStage": {
                        int result = service.setSoundStage(value);
                        return "{\"ok\":true,\"method\":\"setSoundStage\",\"value\":"
                                + value + ",\"result\":" + result + "}";
                    }
                    case "setHozonEQMode": {
                        service.setHozonEQMode(value);
                        return ok(method, value);
                    }
                    case "setWelcomeSoundMode": {
                        service.setWelcomeSoundMode(value);
                        return ok(method, value);
                    }
                    case "setESEMode": {
                        service.setESEMode(value);
                        return ok(method, value);
                    }
                    default:
                        throw new RuntimeException("未知 set 方法: " + method);
                }
            }
            case "get": {
                String method = arg == null ? "" : arg.trim();
                switch (method) {
                    case "getAVASMode":
                        return "{\"ok\":true,\"method\":\"getAVASMode\",\"value\":" + service.getAVASMode() + "}";
                    case "getSoundStage":
                        return "{\"ok\":true,\"method\":\"getSoundStage\",\"value\":" + service.getSoundStage() + "}";
                    case "getDspFirmwareVersion":
                        return "{\"ok\":true,\"method\":\"getDspFirmwareVersion\",\"value\":"
                                + service.getDspFirmwareVersion() + "}";
                    default:
                        throw new RuntimeException("未知 get 方法: " + method
                                + "（HAL 未提供该属性的读取，PersonalAVAS 为只写属性）");
                }
            }
            case "params": {
                service.setParameters(arg == null ? "" : arg);
                return "{\"ok\":true,\"method\":\"setParameters\"}";
            }
            default:
                throw new RuntimeException("未知 op: " + op);
        }
    }

    private static String ok(String method, int value) {
        return "{\"ok\":true,\"method\":\"" + method + "\",\"value\":" + value + "}";
    }

    @Override
    public String status() {
        return "real";
    }
}
