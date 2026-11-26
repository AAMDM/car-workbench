package com.example.vehiclespeed;

/**
 * 音频域（IHzAudioControl DSP HAL）抽象层。
 *
 * exec 协议（与 IVehicleBridge.audioExec 对应）：
 *   op="get", arg=get 方法名（如 "getAVASMode"）        -> {"ok":true,"method":..,"value":N}
 *   op="set", arg=set 方法名 + ":" + 整数值             -> {"ok":true,"method":..,"value":N,"result":原始返回码}
 *   op="params", arg=参数字符串（key=value 风格）        -> setParameters 直通
 * 返回值一律 JSON 字符串；失败抛 Exception（由 BridgeBinder 统一转 error JSON）。
 */
public interface AudioHal {
    String exec(String op, String arg) throws Exception;

    /** "real" / "mock" / "failing" / "none"（info() 与 UI 环境徽标用） */
    String status();
}
