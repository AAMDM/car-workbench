package com.example.vehiclespeed;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

// 本地兜底 AIDL 服务端（同一 App 进程内运行）。
// 当 Shizuku 不可用（模拟器 / 未授权）时，App 直接绑定它走 Mock 或真实 HIDL（同进程）。
public class VehicleSpeedService extends Service {

    private VehicleHal hal;
    private AudioHal audio;

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            hal = RealVehicleHal.available() ? new RealVehicleHal() : new MockVehicleHal();
        } catch (Throwable t) {
            android.util.Log.w("VehicleSpeedService", "RealVehicleHal 创建失败，回退 Mock", t);
            hal = new MockVehicleHal();
        }
        // 音频域：同样的三级兜底
        try {
            audio = RealAudioHal.available() ? new RealAudioHal() : new MockAudioHal();
        } catch (Throwable t) {
            android.util.Log.w("VehicleSpeedService", "RealAudioHal 创建失败，回退 Failing", t);
            audio = new FailingAudioHal(t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        BridgeBinder binder = new BridgeBinder(hal, audio);
        // v1.26 P1：本地兜底通道同样挂引擎（Mock HAL 下可验证引擎逻辑；不自动启动，
        // 由 App 显式 startEngine——本地通道生命周期跟随 App，无需常驻语义）
        // v1.27 P2：规则存 App filesDir（本地进程无权写 /data/local/tmp）
        try {
            binder.attachEngine(new RuleEngine(hal, audio,
                    getFilesDir().getAbsolutePath() + "/vehicle_rules.json"));
        } catch (Throwable t) {
            android.util.Log.w("VehicleSpeedService", "RuleEngine 创建失败", t);
        }
        return binder;
    }
}
