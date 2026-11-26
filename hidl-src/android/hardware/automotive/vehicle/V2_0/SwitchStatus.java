package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class SwitchStatus {
    public static final int ERROR = 255;
    public static final int OFF = 0;
    public static final int ON = 1;
    public static final int TIME_OUT = 47;

    public static final String toString(int o) {
        if (o == 47) {
            return "TIME_OUT";
        }
        if (o == 255) {
            return "ERROR";
        }
        if (o == 0) {
            return "OFF";
        }
        if (o == 1) {
            return "ON";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        if ((o & 47) == 47) {
            list.add("TIME_OUT");
            flipped = 0 | 47;
        }
        if ((o & 255) == 255) {
            list.add("ERROR");
            flipped |= 255;
        }
        list.add("OFF");
        if ((o & 1) == 1) {
            list.add("ON");
            flipped |= 1;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
