package com.example.vehiclespeed;

import java.util.HashMap;

/**
 * v3.63 写入登记（引擎进程内静态表）：
 * 记录引擎最近一次成功写入的 audio set 值与 vehicle 属性值，
 * 供规则动作「开关取反」（toggle）判断当前状态。
 *
 * 覆盖三条写入路径（同一进程内静态共享）：
 *   1. BridgeBinder.audioExec  —— App 面板/悬浮球/属性页（binder 与 socket 同汇于此）
 *   2. BridgeBinder.writeProp  —— App 属性直写
 *   3. RuleEngine 动作写入      —— 规则/按键/快捷卡动作（audio 与 vehicle）
 *
 * 局限（已知并接受）：audio 属性无回读，车机自带设置改外放时登记会失真——
 * 取反一次即重新对齐；vehicle 属性取反优先实时回读真值，登记只作兜底。
 */
public final class WriteRegistry {

    private WriteRegistry() {
    }

    /** audio set 方法名 -> 最近写入值 */
    private static final HashMap<String, Integer> AUDIO = new HashMap<>();
    /** "propId|areaId" -> 最近写入值 */
    private static final HashMap<String, Integer> VEH = new HashMap<>();

    private static String vehKey(long propId, int areaId) {
        return propId + "|" + areaId;
    }

    /** 登记 audio set 写入（成功后调用） */
    public static void audio(String method, int value) {
        if (method != null) {
            synchronized (AUDIO) {
                AUDIO.put(method, value);
            }
        }
    }

    /** 查 audio 最近写入值；null=从未经引擎写过 */
    public static Integer audio(String method) {
        if (method == null) {
            return null;
        }
        synchronized (AUDIO) {
            return AUDIO.get(method);
        }
    }

    /** 登记 vehicle 属性写入（成功后调用） */
    public static void veh(long propId, int areaId, int value) {
        synchronized (VEH) {
            VEH.put(vehKey(propId, areaId), value);
        }
    }

    /** 查 vehicle 最近写入值；null=从未经引擎写过 */
    public static Integer veh(long propId, int areaId) {
        synchronized (VEH) {
            return VEH.get(vehKey(propId, areaId));
        }
    }
}
