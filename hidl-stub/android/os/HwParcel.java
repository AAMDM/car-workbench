package android.os;

import java.util.ArrayList;

/**
 * 编译期桩：真实实现由设备 framework 提供。
 */
public final class HwParcel {

    public static final int STATUS_SUCCESS = 0;

    public HwParcel() {
    }

    public void writeInterfaceToken(String token) { }
    public void enforceInterface(String interfaceName) { }
    public void writeStatus(int status) { }
    public void verifySuccess() { }
    public void releaseTemporaryStorage() { }
    public void release() { }
    public void send() { }

    public void writeBool(boolean val) { }
    public void writeInt8(byte val) { }
    public void writeInt16(short val) { }
    public void writeInt32(int val) { }
    public void writeInt64(long val) { }
    public void writeFloat(float val) { }
    public void writeDouble(double val) { }
    public void writeString(String val) { }
    public void writeStrongBinder(IHwBinder binder) { }
    public void writeNativeHandle(NativeHandle val) { }
    public void writeBuffer(HwBlob blob) { }
    public void writeEmbeddedBuffer(HwBlob blob) { }

    public void writeBoolArray(boolean[] val) { }
    public void writeInt8Array(byte[] val) { }
    public void writeInt16Array(short[] val) { }
    public void writeInt32Array(int[] val) { }
    public void writeInt64Array(long[] val) { }
    public void writeFloatArray(float[] val) { }
    public void writeDoubleArray(double[] val) { }
    public void writeStringArray(String[] val) { }

    public void writeBoolVector(ArrayList<Boolean> val) { }
    public void writeInt32Vector(ArrayList<Integer> val) { }
    public void writeInt64Vector(ArrayList<Long> val) { }
    public void writeFloatVector(ArrayList<Float> val) { }
    public void writeDoubleVector(ArrayList<Double> val) { }
    public void writeStringVector(ArrayList<String> val) { }

    public boolean readBool() { return false; }
    public byte readInt8() { return 0; }
    public short readInt16() { return 0; }
    public int readInt32() { return 0; }
    public long readInt64() { return 0L; }
    public float readFloat() { return 0f; }
    public double readDouble() { return 0d; }
    public String readString() { return null; }
    public IHwBinder readStrongBinder() { return null; }
    public NativeHandle readNativeHandle() { return null; }
    public HwBlob readBuffer(long expectedSize) { return null; }
    public HwBlob readEmbeddedBuffer(long expectedSize, long parentHandle, long offset,
            boolean nullable) { return null; }
    public HwBlob readEmbeddedBuffer(long expectedSize, long parentHandle, long offset) {
        return null;
    }

    public boolean[] readBoolArray() { return null; }
    public byte[] readInt8Array() { return null; }
    public short[] readInt16Array() { return null; }
    public int[] readInt32Array() { return null; }
    public long[] readInt64Array() { return null; }
    public float[] readFloatArray() { return null; }
    public double[] readDoubleArray() { return null; }
    public String[] readStringArray() { return null; }

    public ArrayList<Boolean> readBoolVector() { return null; }
    public ArrayList<Integer> readInt32Vector() { return null; }
    public ArrayList<Long> readInt64Vector() { return null; }
    public ArrayList<Float> readFloatVector() { return null; }
    public ArrayList<Double> readDoubleVector() { return null; }
    public ArrayList<String> readStringVector() { return null; }
}
