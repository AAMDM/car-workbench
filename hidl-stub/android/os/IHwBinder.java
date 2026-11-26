package android.os;
import java.util.ArrayList;
public interface IHwBinder {
    int FIRST_CALL_TRANSACTION = 1;
    void transact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;
    boolean linkToDeath(DeathRecipient recipient, long cookie);
    boolean unlinkToDeath(DeathRecipient recipient);
    IHwInterface queryLocalInterface(String descriptor);
    ArrayList<String> interfaceChain() throws RemoteException;
    String interfaceDescriptor() throws RemoteException;
    ArrayList<byte[]> getHashChain() throws RemoteException;
    void setHALInstrumentation() throws RemoteException;
    interface DeathRecipient {
        void serviceDied(long cookie);
    }
}
