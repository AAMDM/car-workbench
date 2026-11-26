package com.example.vehiclespeed;

// HAL 层本地事件监听：VehicleHal 实现 -> BridgeBinder -> App 的 AIDL 回调。
// 隔离用意：HAL 实现类（Real/Mock）不必感知 IVehicleEventCallback（AIDL 类型），
// 便于本地 VehicleSpeedService 场景复用同一套 HAL 逻辑。
public interface HalEventListener {
    void onEvent(String json);
}
