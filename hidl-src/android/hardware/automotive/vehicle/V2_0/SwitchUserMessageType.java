package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class SwitchUserMessageType {
    public static final int ANDROID_POST_SWITCH = 5;
    public static final int ANDROID_SWITCH = 2;
    public static final int LEGACY_ANDROID_SWITCH = 1;
    public static final int VEHICLE_REQUEST = 4;
    public static final int VEHICLE_RESPONSE = 3;

    public static final String toString(int o) {
        if (o == 1) {
            return "LEGACY_ANDROID_SWITCH";
        }
        if (o == 2) {
            return "ANDROID_SWITCH";
        }
        if (o == 3) {
            return "VEHICLE_RESPONSE";
        }
        if (o == 4) {
            return "VEHICLE_REQUEST";
        }
        if (o == 5) {
            return "ANDROID_POST_SWITCH";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        if ((o & 1) == 1) {
            list.add("LEGACY_ANDROID_SWITCH");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("ANDROID_SWITCH");
            flipped |= 2;
        }
        if ((o & 3) == 3) {
            list.add("VEHICLE_RESPONSE");
            flipped |= 3;
        }
        if ((o & 4) == 4) {
            list.add("VEHICLE_REQUEST");
            flipped |= 4;
        }
        if ((o & 5) == 5) {
            list.add("ANDROID_POST_SWITCH");
            flipped |= 5;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
