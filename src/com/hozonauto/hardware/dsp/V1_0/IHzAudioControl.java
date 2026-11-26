package com.hozonauto.hardware.dsp.V1_0;

import android.os.HwBinder;
import android.os.HwParcel;
import android.os.IHwBinder;
import android.os.IHwInterface;
import android.os.RemoteException;

import java.util.Objects;

/**
 * com.hozonauto.hardware.dsp@1.0::IHzAudioControl 的客户端 stub（手写最小集）。
 *
 * 来源：car_service APK 反编译（IHzAudioControl$Stub.smali 的 packed-switch 0x1..0x5A），
 * transaction code 为从车机实际 smali 提取的真实值（HIDL 按方法在 .hal 中的声明顺序编号）。
 * 服务声明（VINTF manifest）：transport=hwbinder，实例 default。
 * 仅实现客户端（Proxy）所需；服务端 Stub 不需要（我们只调不实现）。
 *
 * 已提取的完整 code 表（供后续扩展）：
 *   1 setVolume(I I)   2 getVolume(I cb)   3 setMute(IZ)   5 setMasterMute(Z)
 *  19 setBMTLevel(I I) 23 set3DSurroundMode(I)  25 setTrdSoundEQMode(I)
 *  27 setParameters(String)  28 getParameters(String cb)
 *  36 setSpeedGainLevel(I)  43 setEngineSoundEffect(I)  44 setPedestriansWarningSound(I)
 *  46 setBestListeningSeatArea(I)  47 getBestListeningSeatArea(cb)
 *  50 setSurroundMode(I)  52 setSoundStage(I)I  53 getSoundStage()I
 *  62 setAVASMode(I)V  63 getAVASMode()I
 *  64 setHozonEQMode(I)V  68 setKTVMode(Z)V
 *  75 getDspFirmwareVersion()I  80 setPersonalAVAS(I)I
 *  81 setSoundWavesMode(I)I  86 setWelcomeSoundMode(I)V  87 setESEMode(I)V
 *  88 setEnableSportESE(Z)V  90 setDriveMode(I)
 */
public interface IHzAudioControl extends IHwInterface {

    String kInterfaceName = "com.hozonauto.hardware.dsp@1.0::IHzAudioControl";

    // ---------------- 业务方法（transaction code 已实测提取） ----------------

    /** 个性化行人提示音音源：0=常规 1=媒体 2=提示音 3=麦克风。返回 int 结果码 */
    int setPersonalAVAS(int personalMode) throws RemoteException;               // 80

    /** AVAS 提示音模式：0=OFF 1=科技 2=运动 3=跑车（同步返回当前值） */
    int getAVASMode() throws RemoteException;                                   // 63

    void setAVASMode(int mode) throws RemoteException;                          // 62

    /** 声场模式：0=主驾 1=全车 2=隐私 3=副驾 4=关闭天空声道 */
    int setSoundStage(int mode) throws RemoteException;                         // 52

    int getSoundStage() throws RemoteException;                                 // 53

    /** 音效 EQ：0=HIFI 1=纯净 2=低音 3=影院 */
    void setHozonEQMode(int mode) throws RemoteException;                       // 64

    /** 迎宾音：0=OFF 1=灵动 2=活泼 3=智慧 */
    void setWelcomeSoundMode(int mode) throws RemoteException;                  // 86

    /** 引擎声浪：0=OFF 1=跑车 2=太空舱 3=涡轮 */
    void setESEMode(int mode) throws RemoteException;                           // 87

    /** 通用参数通道（audio parameters 风格 key=value） */
    void setParameters(String params) throws RemoteException;                   // 27

    /** DSP 固件版本（诊断用） */
    int getDspFirmwareVersion() throws RemoteException;                         // 75

    // ---------------- IBase 最小集 ----------------

    @Override
    IHwBinder asBinder();

    // interfaceDescriptor()：IBase 方法（桩的 IHwInterface 未声明，故接口处不加 @Override）
    String interfaceDescriptor() throws RemoteException;

    // ---------------- 工厂 ----------------

    static IHzAudioControl asInterface(IHwBinder binder) {
        if (binder == null) {
            return null;
        }
        IHwInterface iface = binder.queryLocalInterface(kInterfaceName);
        if (iface instanceof IHzAudioControl) {
            return (IHzAudioControl) iface;
        }
        return new Proxy(binder);
    }

    static IHzAudioControl castFrom(IHwInterface iface) {
        return iface == null ? null : asInterface(iface.asBinder());
    }

    static IHzAudioControl getService(String serviceName, boolean retry) throws RemoteException {
        if (!retry) {
            return asInterface(HwBinder.getService(kInterfaceName, serviceName));
        }
        // 简化重试：hwservicemanager 注册一般开机早期完成，10 次 x 500ms 足够
        RemoteException last = null;
        for (int i = 0; i < 10; i++) {
            IHwBinder binder = HwBinder.getService(kInterfaceName, serviceName);
            if (binder != null) {
                return asInterface(binder);
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new RemoteException("IHzAudioControl/default 服务不可用（重试超时）");
    }

    static IHzAudioControl getService(boolean retry) throws RemoteException {
        return getService("default", retry);
    }

    static IHzAudioControl getService(String serviceName) throws RemoteException {
        return getService(serviceName, false);
    }

    static IHzAudioControl getService() throws RemoteException {
        return getService("default", false);
    }

    /** 客户端代理：业务方法走真实 hwbinder transact；IBase 方法最小实现 */
    class Proxy implements IHzAudioControl {
        private final IHwBinder mRemote;

        public Proxy(IHwBinder remote) {
            Objects.requireNonNull(remote);
            this.mRemote = remote;
        }

        @Override
        public IHwBinder asBinder() {
            return mRemote;
        }

        @Override
        public String toString() {
            return kInterfaceName + "@Proxy";
        }

        /** 直接返回常量（asInterface 不依赖远端校验，getService 按接口名查询已保证类型） */
        @Override
        public String interfaceDescriptor() {
            return kInterfaceName;
        }

        private HwParcel newRequest() throws RemoteException {
            HwParcel p = new HwParcel();
            p.writeInterfaceToken(kInterfaceName);
            return p;
        }

        /** 无返回值方法的统一调用 */
        private void callVoid(int code, HwParcel request) throws RemoteException {
            HwParcel reply = new HwParcel();
            try {
                mRemote.transact(code, request, reply, 0);
                reply.verifySuccess();
                request.releaseTemporaryStorage();
            } finally {
                reply.release();
            }
        }

        /** int 返回值方法的统一调用 */
        private int callInt(int code, HwParcel request) throws RemoteException {
            HwParcel reply = new HwParcel();
            try {
                mRemote.transact(code, request, reply, 0);
                reply.verifySuccess();
                request.releaseTemporaryStorage();
                return reply.readInt32();
            } finally {
                reply.release();
            }
        }

        @Override
        public int setPersonalAVAS(int personalMode) throws RemoteException {
            HwParcel request = newRequest();
            request.writeInt32(personalMode);
            return callInt(80, request);
        }

        @Override
        public int getAVASMode() throws RemoteException {
            return callInt(63, newRequest());
        }

        @Override
        public void setAVASMode(int mode) throws RemoteException {
            HwParcel request = newRequest();
            request.writeInt32(mode);
            callVoid(62, request);
        }

        @Override
        public int setSoundStage(int mode) throws RemoteException {
            HwParcel request = newRequest();
            request.writeInt32(mode);
            return callInt(52, request);
        }

        @Override
        public int getSoundStage() throws RemoteException {
            return callInt(53, newRequest());
        }

        @Override
        public void setHozonEQMode(int mode) throws RemoteException {
            HwParcel request = newRequest();
            request.writeInt32(mode);
            callVoid(64, request);
        }

        @Override
        public void setWelcomeSoundMode(int mode) throws RemoteException {
            HwParcel request = newRequest();
            request.writeInt32(mode);
            callVoid(86, request);
        }

        @Override
        public void setESEMode(int mode) throws RemoteException {
            HwParcel request = newRequest();
            request.writeInt32(mode);
            callVoid(87, request);
        }

        @Override
        public void setParameters(String params) throws RemoteException {
            HwParcel request = newRequest();
            request.writeString(params);
            callVoid(27, request);
        }

        @Override
        public int getDspFirmwareVersion() throws RemoteException {
            return callInt(75, newRequest());
        }
    }
}
