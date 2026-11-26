package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class InitialUserInfoResponseAction {
    public static final int CREATE = 2;
    public static final int DEFAULT = 0;
    public static final int SWITCH = 1;

    public static final String toString(int o) {
        if (o == 0) {
            return "DEFAULT";
        }
        if (o == 1) {
            return "SWITCH";
        }
        if (o == 2) {
            return "CREATE";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        list.add("DEFAULT");
        if ((o & 1) == 1) {
            list.add("SWITCH");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("CREATE");
            flipped |= 2;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
