package android.os;
import java.io.FileDescriptor;
public class NativeHandle {
    public NativeHandle() { }
    public NativeHandle(FileDescriptor fds, int[] ints, boolean own) { }
    public FileDescriptor[] getFileDescriptors() { return null; }
    public int[] getInts() { return null; }
}
