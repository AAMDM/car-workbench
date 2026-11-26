package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class UserIdentificationAssociationValue {
    public static final int ASSOCIATED_ANOTHER_USER = 3;
    public static final int ASSOCIATED_CURRENT_USER = 2;
    public static final int NOT_ASSOCIATED_ANY_USER = 4;
    public static final int UNKNOWN = 1;

    public static final String toString(int o) {
        if (o == 1) {
            return "UNKNOWN";
        }
        if (o == 2) {
            return "ASSOCIATED_CURRENT_USER";
        }
        if (o == 3) {
            return "ASSOCIATED_ANOTHER_USER";
        }
        if (o == 4) {
            return "NOT_ASSOCIATED_ANY_USER";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        if ((o & 1) == 1) {
            list.add("UNKNOWN");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("ASSOCIATED_CURRENT_USER");
            flipped |= 2;
        }
        if ((o & 3) == 3) {
            list.add("ASSOCIATED_ANOTHER_USER");
            flipped |= 3;
        }
        if ((o & 4) == 4) {
            list.add("NOT_ASSOCIATED_ANY_USER");
            flipped |= 4;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
