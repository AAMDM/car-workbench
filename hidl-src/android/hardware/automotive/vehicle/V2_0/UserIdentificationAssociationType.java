package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class UserIdentificationAssociationType {
    public static final int CUSTOM_1 = 101;
    public static final int CUSTOM_2 = 102;
    public static final int CUSTOM_3 = 103;
    public static final int CUSTOM_4 = 104;
    public static final int KEY_FOB = 1;

    public static final String toString(int o) {
        if (o == 1) {
            return "KEY_FOB";
        }
        if (o == 101) {
            return "CUSTOM_1";
        }
        if (o == 102) {
            return "CUSTOM_2";
        }
        if (o == 103) {
            return "CUSTOM_3";
        }
        if (o == 104) {
            return "CUSTOM_4";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        if ((o & 1) == 1) {
            list.add("KEY_FOB");
            flipped = 0 | 1;
        }
        if ((o & 101) == 101) {
            list.add("CUSTOM_1");
            flipped |= 101;
        }
        if ((o & 102) == 102) {
            list.add("CUSTOM_2");
            flipped |= 102;
        }
        if ((o & 103) == 103) {
            list.add("CUSTOM_3");
            flipped |= 103;
        }
        if ((o & 104) == 104) {
            list.add("CUSTOM_4");
            flipped |= 104;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
