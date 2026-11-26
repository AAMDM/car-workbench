package android.os;

import java.util.ArrayList;

/**
 * 编译期桩：真实实现由设备 framework 提供（Android 类加载为父优先，
 * BootClassLoader 会优先加载 framework 中的 android.os.HwBinder）。
 */
public abstract class HwBinder implements IHwBinder {

    public static final int FLAG_ONEWAY = 1;

    public HwBinder() {
    }

    public static IHwBinder getService(String iface, String serviceName) throws RemoteException {
        throw new RemoteException("stub");
    }

    public static IHwBinder getService(String iface, String serviceName, boolean retry)
            throws RemoteException {
        throw new RemoteException("stub");
    }

    public static void registerService(String serviceName) {
    }

    public static void enableInstrumentation() {
    }

    public static void configureRpcThreadpool(long maxThreads, boolean callerWillJoin) {
    }

    public static void joinRpcThreadpool() {
    }

    @Override
    public void transact(int code, HwParcel request, HwParcel reply, int flags)
            throws RemoteException {
    }

    public void onTransact(int code, HwParcel request, HwParcel reply, int flags)
            throws RemoteException {
    }

    public IHwInterface queryLocalInterface(String descriptor) {
        return null;
    }

    @Override
    public ArrayList<String> interfaceChain() throws RemoteException {
        return null;
    }

    @Override
    public String interfaceDescriptor() throws RemoteException {
        return null;
    }

    @Override
    public ArrayList<byte[]> getHashChain() throws RemoteException {
        return null;
    }

    @Override
    public void setHALInstrumentation() throws RemoteException {
    }

    @Override
    public boolean linkToDeath(IHwBinder.DeathRecipient recipient, long cookie) {
        return false;
    }

    @Override
    public boolean unlinkToDeath(IHwBinder.DeathRecipient recipient) {
        return false;
    }

    public IHwBinder asBinder() {
        return this;
    }
}
