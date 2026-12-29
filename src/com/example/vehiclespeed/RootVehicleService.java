package com.example.vehiclespeed;

import android.content.Context;

/**
 * Shizuku UserService（v13 ServiceStarter 模式）。
 *
 * server 端启动流程（车机 v13.x 源码核实）：
 *   ShizukuService.bindUserService
 *     -> ShizukuUserServiceManager.getUserServiceStartCmd
 *        -> ServiceStarter.commandForUserService：
 *           (CLASSPATH='<manager apk>' app_process /system/bin
 *            --nice-name='<pkg>:vehicle_root' moe.shizuku.starter.ServiceStarter
 *            --token=.. --package=<pkg> --class=<本类全名> --uid=<callingUid>)&
 *   ServiceStarter.main -> UserService.create(args)：
 *     createPackageContextAsUser(pkg, CONTEXT_INCLUDE_CODE) + makeApplication
 *     -> classLoader.loadClass(本类) -> newInstance
 *     -> (IBinder) 强转   ← ★ 之前 extends android.app.Service 在这里必死
 *                          （Service 不是 IBinder，ClassCastException 被吞，
 *                          System.exit(1)，现象即 ":vehicle_root 进程始终未出现"）
 *     -> sendBinder 回传 server -> server 回传 App 的 ServiceConnection
 *
 * 因此本类的要求（官方 README）：
 *   - public + 无参构造（或 Context 构造，v13 会优先尝试）；
 *   - 必须是 android.os.IBinder 实例 -> extends 自定义 AIDL 的 Stub；
 *   - 实现 destroy()（transaction code 16777114），unbind 时 server 调用它，
 *     实现里 System.exit() 结束 root 进程；
 *   - 构造函数绝不能抛异常（异常会让 create 返回 null -> 进程秒死）。
 */
public class RootVehicleService extends BridgeBinder {

    private static final String TAG = "RootVehicleService";

    /** v13 server 优先尝试的 Context 构造：借此写一条跨进程 trace */
    public RootVehicleService(Context ctx) {
        super(pickHal(), pickAudioHal());
        Trace.write(ctx, TAG + " created uid=" + android.os.Process.myUid()
                + " pid=" + android.os.Process.myPid() + " hal=" + halDesc()
                + " audio=" + audioDesc());
        initEngine();
    }

    /** 兼容旧版 server 的默认构造 */
    public RootVehicleService() {
        super(pickHal(), pickAudioHal());
        initEngine();
    }

    /**
     * v1.26 P1：创建规则引擎并自动启动（硬编码规则，P2 换磁盘加载）。
     * 构造期启动 => 车机重启后 Shizuku server 一拉起本进程，自动化即恢复，
     * 无需先打开 App。全程吞异常：引擎失败绝不能让 newInstance 抛出（进程会起不来）。
     */
    private void initEngine() {
        try {
            // storePath=null -> 默认 /data/local/tmp/vehicle_rules.json（root 可写，重启保留）
            RuleEngine e = new RuleEngine(hal, audioHal, null);
            attachEngine(e);
            // v1.40：播放动作转 App 进程代播（root 进程无 /sdcard 读权限且媒体栈受限）
            e.setPlaySink((path, usage) -> {
                String r = requestAppPlaySink(path, usage);
                Trace.write("onPlay -> " + path + " usage=" + usage + " -> " + r);
                return r != null && r.contains("\"ok\":true");
            });
            // v1.47：TTS 播报动作转 App 进程执行（App 绑定车机语音服务思必驰 AISpeechServices）
            e.setSpeakSink((text, prio) -> {
                String r = requestAppTtsSink(text, prio);
                Trace.write("onTts -> " + text + " prio=" + prio + " -> " + r);
                return r != null && r.contains("\"ok\":true");
            });
            // v3.141：注入引擎 → App 同步出口（开关取反/外放真值/stopplay）。
            // 缺失该注入会导致规则取反后 App 快捷卡状态与车机真值相反。
            e.setNotifySink(this::pushToApp);
            String r = e.start();
            Trace.write("RuleEngine auto-start -> " + r);
        } catch (Throwable t) {
            Trace.write("RuleEngine init 失败: " + t);
        }
    }

    @Override
    public void destroy() {
        System.exit(0);
    }

    private String halDesc() {
        return hal instanceof RealVehicleHal ? "real" : (hal instanceof MockVehicleHal ? "mock" : "failing");
    }

    private String audioDesc() {
        return audioHal == null ? "none" : audioHal.status();
    }

    /** 构造兜底：任何异常都不能让 newInstance 抛出（否则进程起不来） */
    private static VehicleHal pickHal() {
        try {
            if (RealVehicleHal.available()) {
                return new RealVehicleHal();
            }
            return new MockVehicleHal();
        } catch (Throwable t) {
            return new FailingHal(t);
        }
    }

    /** 音频域兜底：与车控域同样的三级策略（real -> mock -> failing） */
    private static AudioHal pickAudioHal() {
        try {
            if (RealAudioHal.available()) {
                return new RealAudioHal();
            }
            return new MockAudioHal();
        } catch (Throwable t) {
            return new FailingAudioHal(t);
        }
    }

    /** HAL 初始化失败的占位：进程活着、binder 通着，但调用如实报错（不造假数据） */
    private static final class FailingHal implements VehicleHal {
        private final Throwable cause;

        FailingHal(Throwable cause) {
            this.cause = cause;
        }

        private RuntimeException fail() {
            return new RuntimeException("UserService 内 HAL 初始化失败", cause);
        }

        @Override
        public int getDriveMode() throws Exception {
            throw fail();
        }

        @Override
        public void setDriveMode(int mode) throws Exception {
            throw fail();
        }

        @Override
        public String getRawProp(long propId, int areaId) throws Exception {
            throw fail();
        }

        @Override
        public String writeProp(long propId, int areaId, String valuesJson) throws Exception {
            throw fail();
        }

        @Override
        public String subscribe(String propsJson, HalEventListener listener) throws Exception {
            throw fail();
        }

        @Override
        public String unsubscribe(HalEventListener listener) throws Exception {
            throw fail();
        }
    }
}
