package android.os;
import java.util.ArrayList;
public class HidlSupport {
    public static int getPidIfSharable() { return 0; }
    public static boolean interfacesEqual(IHwInterface a, Object b) { return a == b; }
    public static void configureRpcThreadpool(long maxThreads, boolean callerWillJoin) { }
    public static void joinRpcThreadpool() { }
    public static <T> ArrayList<T> deepCopy(ArrayList<T> a) { return a; }
    public static boolean deepEquals(Object a, Object b) { return a == b; }
    public static int deepHashCode(Object a) { return 0; }
    public static <E> ArrayList<E> arrayList(E... elements) { return null; }
}
