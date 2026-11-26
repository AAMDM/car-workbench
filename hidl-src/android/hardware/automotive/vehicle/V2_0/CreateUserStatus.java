package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class CreateUserStatus {
    public static final int FAILURE = 2;
    public static final int SUCCESS = 1;

    public static final String toString(int o) {
        if (o == 1) {
            return "SUCCESS";
        }
        if (o == 2) {
            return "FAILURE";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        if ((o & 1) == 1) {
            list.add("SUCCESS");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("FAILURE");
            flipped |= 2;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
