package com.example.vehiclespeed;

// HAL 抽象层：真实 HIDL 与 Mock 的统一接口（驾驶模式 HZ_DRIVE_MODE_SET, INT32）
public interface VehicleHal {
    // 驾驶模式属性（车机属性文档）：1=节能 2=运动 3=舒适
    int PROP_DRIVE_MODE = 0x2140062a;

    int getDriveMode() throws Exception;
    void setDriveMode(int mode) throws Exception;
    String getRawProp(long propId, int areaId) throws Exception;

    // 泛化写入任意属性：valuesJson 如 {"int32":[1]} 或 {"float":[75.5]}
    String writeProp(long propId, int areaId, String valuesJson) throws Exception;

    // 订阅属性事件（HAL 原生 push，无轮询）。
    // propsJson: [{"prop":557844010,"areaId":0,"sampleRate":0}, ...]
    // 事件经 listener 上抛：{"t":"ev","prop":..,"areaId":..,"int32":[..],"float":[..]}
    // v1.26 起多路并存：App 订阅与规则引擎订阅互不干扰（每个 listener 独立 HAL 订阅）
    String subscribe(String propsJson, HalEventListener listener) throws Exception;
    // 按 listener 退订（只退自己那条，不影响其他订阅方）；返回 {"ok":true,...} 或抛异常
    String unsubscribe(HalEventListener listener) throws Exception;
}
