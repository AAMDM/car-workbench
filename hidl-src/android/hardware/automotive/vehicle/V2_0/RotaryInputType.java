package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class RotaryInputType {
    public static final int ROTARY_INPUT_TYPE_AUDIO_VOLUME = 1;
    public static final int ROTARY_INPUT_TYPE_SYSTEM_NAVIGATION = 0;

    public static final String toString(int o) {
        if (o == 0) {
            return "ROTARY_INPUT_TYPE_SYSTEM_NAVIGATION";
        }
        if (o == 1) {
            return "ROTARY_INPUT_TYPE_AUDIO_VOLUME";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        list.add("ROTARY_INPUT_TYPE_SYSTEM_NAVIGATION");
        if ((o & 1) == 1) {
            list.add("ROTARY_INPUT_TYPE_AUDIO_VOLUME");
            flipped = 0 | 1;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
