package android.os;

import java.util.ArrayList;

/**
 * 编译期桩：真实实现由设备 framework 提供。
 */
public class HwBlob {

    public HwBlob(int size) {
    }

    public long handle() {
        return 0L;
    }

    public boolean getBool(long offset) { return false; }
    public byte getInt8(long offset) { return 0; }
    public short getInt16(long offset) { return 0; }
    public int getInt32(long offset) { return 0; }
    public long getInt64(long offset) { return 0L; }
    public float getFloat(long offset) { return 0f; }
    public double getDouble(long offset) { return 0d; }
    public String getString(long offset) { return null; }
    public NativeHandle getNativeHandle(long offset) { return null; }
    public IHwBinder getStrongBinder(long offset) { return null; }

    public void putBool(long offset, boolean x) { }
    public void putInt8(long offset, byte x) { }
    public void putInt16(long offset, short x) { }
    public void putInt32(long offset, int x) { }
    public void putInt64(long offset, long x) { }
    public void putFloat(long offset, float x) { }
    public void putDouble(long offset, double x) { }
    public void putString(long offset, String x) { }
    public void putNativeHandle(long offset, NativeHandle x) { }
    public void putStrongBinder(long offset, IHwBinder x) { }
    public void putBlob(long offset, HwBlob blob) { }

    public boolean[] getBoolArray(long offset) { return null; }
    public byte[] getInt8Array(long offset) { return null; }
    public short[] getInt16Array(long offset) { return null; }
    public int[] getInt32Array(long offset) { return null; }
    public long[] getInt64Array(long offset) { return null; }
    public float[] getFloatArray(long offset) { return null; }
    public double[] getDoubleArray(long offset) { return null; }
    public String[] getStringArray(long offset) { return null; }

    public void putBoolArray(long offset, boolean[] x) { }
    public void putInt8Array(long offset, byte[] x) { }
    public void putInt16Array(long offset, short[] x) { }
    public void putInt32Array(long offset, int[] x) { }
    public void putInt64Array(long offset, long[] x) { }
    public void putFloatArray(long offset, float[] x) { }
    public void putDoubleArray(long offset, double[] x) { }
    public void putStringArray(long offset, String[] x) { }

    public void copyToBoolArray(long offset, boolean[] array, int size) { }
    public void copyToInt8Array(long offset, byte[] array, int size) { }
    public void copyToInt16Array(long offset, short[] array, int size) { }
    public void copyToInt32Array(long offset, int[] array, int size) { }
    public void copyToInt64Array(long offset, long[] array, int size) { }
    public void copyToFloatArray(long offset, float[] array, int size) { }
    public void copyToDoubleArray(long offset, double[] array, int size) { }

    public ArrayList<String> getStringVector(long offset) { return null; }
    public void putStringVector(long offset, ArrayList<String> vector) { }
    public ArrayList<Integer> getInt32Vector(long offset) { return null; }
    public void putInt32Vector(long offset, ArrayList<Integer> vector) { }
    public ArrayList<Float> getFloatVector(long offset) { return null; }
    public void putFloatVector(long offset, ArrayList<Float> vector) { }
}
