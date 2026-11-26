package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class UserIdentificationAssociationSetValue {
    public static final int ASSOCIATE_CURRENT_USER = 1;
    public static final int DISASSOCIATE_ALL_USERS = 3;
    public static final int DISASSOCIATE_CURRENT_USER = 2;

    public static final String toString(int o) {
        if (o == 1) {
            return "ASSOCIATE_CURRENT_USER";
        }
        if (o == 2) {
            return "DISASSOCIATE_CURRENT_USER";
        }
        if (o == 3) {
            return "DISASSOCIATE_ALL_USERS";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        if ((o & 1) == 1) {
            list.add("ASSOCIATE_CURRENT_USER");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("DISASSOCIATE_CURRENT_USER");
            flipped |= 2;
        }
        if ((o & 3) == 3) {
            list.add("DISASSOCIATE_ALL_USERS");
            flipped |= 3;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
