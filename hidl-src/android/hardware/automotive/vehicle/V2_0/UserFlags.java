package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class UserFlags {
    public static final int ADMIN = 8;
    public static final int DISABLED = 16;
    public static final int EPHEMERAL = 4;
    public static final int GUEST = 2;
    public static final int NONE = 0;
    public static final int PROFILE = 32;
    public static final int SYSTEM = 1;

    public static final String toString(int o) {
        if (o == 0) {
            return "NONE";
        }
        if (o == 1) {
            return "SYSTEM";
        }
        if (o == 2) {
            return "GUEST";
        }
        if (o == 4) {
            return "EPHEMERAL";
        }
        if (o == 8) {
            return "ADMIN";
        }
        if (o == 16) {
            return "DISABLED";
        }
        if (o == 32) {
            return "PROFILE";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        list.add("NONE");
        if ((o & 1) == 1) {
            list.add("SYSTEM");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("GUEST");
            flipped |= 2;
        }
        if ((o & 4) == 4) {
            list.add("EPHEMERAL");
            flipped |= 4;
        }
        if ((o & 8) == 8) {
            list.add("ADMIN");
            flipped |= 8;
        }
        if ((o & 16) == 16) {
            list.add("DISABLED");
            flipped |= 16;
        }
        if ((o & 32) == 32) {
            list.add("PROFILE");
            flipped |= 32;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
