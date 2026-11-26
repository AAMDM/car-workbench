package android.hardware.automotive.vehicle.V2_0;

import java.util.ArrayList;

/* loaded from: classes.dex */
public final class VehicleVendorPermission {
    public static final int PERMISSION_DEFAULT = 0;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_1 = 69632;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_10 = 659456;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_2 = 135168;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_3 = 200704;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_4 = 266240;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_5 = 331776;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_6 = 397312;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_7 = 462848;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_8 = 528384;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_9 = 593920;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_DOOR = 4;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_ENGINE = 12;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_HVAC = 14;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_INFO = 10;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_LIGHT = 16;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_MIRROR = 8;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_SEAT = 6;
    public static final int PERMISSION_GET_VENDOR_CATEGORY_WINDOW = 2;
    public static final int PERMISSION_NOT_ACCESSIBLE = -268435456;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_1 = 65536;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_10 = 655360;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_2 = 131072;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_3 = 196608;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_4 = 262144;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_5 = 327680;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_6 = 393216;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_7 = 458752;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_8 = 524288;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_9 = 589824;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_DOOR = 3;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_ENGINE = 11;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_HVAC = 13;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_INFO = 9;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_LIGHT = 15;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_MIRROR = 7;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_SEAT = 5;
    public static final int PERMISSION_SET_VENDOR_CATEGORY_WINDOW = 1;

    public static final String toString(int o) {
        if (o == 0) {
            return "PERMISSION_DEFAULT";
        }
        if (o == 1) {
            return "PERMISSION_SET_VENDOR_CATEGORY_WINDOW";
        }
        if (o == 2) {
            return "PERMISSION_GET_VENDOR_CATEGORY_WINDOW";
        }
        if (o == 3) {
            return "PERMISSION_SET_VENDOR_CATEGORY_DOOR";
        }
        if (o == 4) {
            return "PERMISSION_GET_VENDOR_CATEGORY_DOOR";
        }
        if (o == 5) {
            return "PERMISSION_SET_VENDOR_CATEGORY_SEAT";
        }
        if (o == 6) {
            return "PERMISSION_GET_VENDOR_CATEGORY_SEAT";
        }
        if (o == 7) {
            return "PERMISSION_SET_VENDOR_CATEGORY_MIRROR";
        }
        if (o == 8) {
            return "PERMISSION_GET_VENDOR_CATEGORY_MIRROR";
        }
        if (o == 9) {
            return "PERMISSION_SET_VENDOR_CATEGORY_INFO";
        }
        if (o == 10) {
            return "PERMISSION_GET_VENDOR_CATEGORY_INFO";
        }
        if (o == 11) {
            return "PERMISSION_SET_VENDOR_CATEGORY_ENGINE";
        }
        if (o == 12) {
            return "PERMISSION_GET_VENDOR_CATEGORY_ENGINE";
        }
        if (o == 13) {
            return "PERMISSION_SET_VENDOR_CATEGORY_HVAC";
        }
        if (o == 14) {
            return "PERMISSION_GET_VENDOR_CATEGORY_HVAC";
        }
        if (o == 15) {
            return "PERMISSION_SET_VENDOR_CATEGORY_LIGHT";
        }
        if (o == 16) {
            return "PERMISSION_GET_VENDOR_CATEGORY_LIGHT";
        }
        if (o == 65536) {
            return "PERMISSION_SET_VENDOR_CATEGORY_1";
        }
        if (o == 69632) {
            return "PERMISSION_GET_VENDOR_CATEGORY_1";
        }
        if (o == 131072) {
            return "PERMISSION_SET_VENDOR_CATEGORY_2";
        }
        if (o == 135168) {
            return "PERMISSION_GET_VENDOR_CATEGORY_2";
        }
        if (o == 196608) {
            return "PERMISSION_SET_VENDOR_CATEGORY_3";
        }
        if (o == 200704) {
            return "PERMISSION_GET_VENDOR_CATEGORY_3";
        }
        if (o == 262144) {
            return "PERMISSION_SET_VENDOR_CATEGORY_4";
        }
        if (o == 266240) {
            return "PERMISSION_GET_VENDOR_CATEGORY_4";
        }
        if (o == 327680) {
            return "PERMISSION_SET_VENDOR_CATEGORY_5";
        }
        if (o == 331776) {
            return "PERMISSION_GET_VENDOR_CATEGORY_5";
        }
        if (o == 393216) {
            return "PERMISSION_SET_VENDOR_CATEGORY_6";
        }
        if (o == 397312) {
            return "PERMISSION_GET_VENDOR_CATEGORY_6";
        }
        if (o == 458752) {
            return "PERMISSION_SET_VENDOR_CATEGORY_7";
        }
        if (o == 462848) {
            return "PERMISSION_GET_VENDOR_CATEGORY_7";
        }
        if (o == 524288) {
            return "PERMISSION_SET_VENDOR_CATEGORY_8";
        }
        if (o == 528384) {
            return "PERMISSION_GET_VENDOR_CATEGORY_8";
        }
        if (o == 589824) {
            return "PERMISSION_SET_VENDOR_CATEGORY_9";
        }
        if (o == 593920) {
            return "PERMISSION_GET_VENDOR_CATEGORY_9";
        }
        if (o == 655360) {
            return "PERMISSION_SET_VENDOR_CATEGORY_10";
        }
        if (o == 659456) {
            return "PERMISSION_GET_VENDOR_CATEGORY_10";
        }
        if (o == -268435456) {
            return "PERMISSION_NOT_ACCESSIBLE";
        }
        return "0x" + Integer.toHexString(o);
    }

    public static final String dumpBitfield(int o) {
        ArrayList<String> list = new ArrayList<>();
        int flipped = 0;
        list.add("PERMISSION_DEFAULT");
        if ((o & 1) == 1) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_WINDOW");
            flipped = 0 | 1;
        }
        if ((o & 2) == 2) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_WINDOW");
            flipped |= 2;
        }
        if ((o & 3) == 3) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_DOOR");
            flipped |= 3;
        }
        if ((o & 4) == 4) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_DOOR");
            flipped |= 4;
        }
        if ((o & 5) == 5) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_SEAT");
            flipped |= 5;
        }
        if ((o & 6) == 6) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_SEAT");
            flipped |= 6;
        }
        if ((o & 7) == 7) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_MIRROR");
            flipped |= 7;
        }
        if ((o & 8) == 8) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_MIRROR");
            flipped |= 8;
        }
        if ((o & 9) == 9) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_INFO");
            flipped |= 9;
        }
        if ((o & 10) == 10) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_INFO");
            flipped |= 10;
        }
        if ((o & 11) == 11) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_ENGINE");
            flipped |= 11;
        }
        if ((o & 12) == 12) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_ENGINE");
            flipped |= 12;
        }
        if ((o & 13) == 13) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_HVAC");
            flipped |= 13;
        }
        if ((o & 14) == 14) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_HVAC");
            flipped |= 14;
        }
        if ((o & 15) == 15) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_LIGHT");
            flipped |= 15;
        }
        if ((o & 16) == 16) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_LIGHT");
            flipped |= 16;
        }
        if ((o & 65536) == 65536) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_1");
            flipped |= 65536;
        }
        if ((o & PERMISSION_GET_VENDOR_CATEGORY_1) == 69632) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_1");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_1;
        }
        if ((o & 131072) == 131072) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_2");
            flipped |= 131072;
        }
        if ((o & PERMISSION_GET_VENDOR_CATEGORY_2) == 135168) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_2");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_2;
        }
        if ((o & PERMISSION_SET_VENDOR_CATEGORY_3) == 196608) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_3");
            flipped |= PERMISSION_SET_VENDOR_CATEGORY_3;
        }
        if ((o & PERMISSION_GET_VENDOR_CATEGORY_3) == 200704) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_3");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_3;
        }
        if ((262144 & o) == 262144) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_4");
            flipped |= 262144;
        }
        if ((266240 & o) == 266240) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_4");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_4;
        }
        if ((327680 & o) == 327680) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_5");
            flipped |= PERMISSION_SET_VENDOR_CATEGORY_5;
        }
        if ((331776 & o) == 331776) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_5");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_5;
        }
        if ((393216 & o) == 393216) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_6");
            flipped |= PERMISSION_SET_VENDOR_CATEGORY_6;
        }
        if ((397312 & o) == 397312) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_6");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_6;
        }
        if ((458752 & o) == 458752) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_7");
            flipped |= PERMISSION_SET_VENDOR_CATEGORY_7;
        }
        if ((462848 & o) == 462848) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_7");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_7;
        }
        if ((524288 & o) == 524288) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_8");
            flipped |= 524288;
        }
        if ((528384 & o) == 528384) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_8");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_8;
        }
        if ((589824 & o) == 589824) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_9");
            flipped |= PERMISSION_SET_VENDOR_CATEGORY_9;
        }
        if ((593920 & o) == 593920) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_9");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_9;
        }
        if ((655360 & o) == 655360) {
            list.add("PERMISSION_SET_VENDOR_CATEGORY_10");
            flipped |= PERMISSION_SET_VENDOR_CATEGORY_10;
        }
        if ((659456 & o) == 659456) {
            list.add("PERMISSION_GET_VENDOR_CATEGORY_10");
            flipped |= PERMISSION_GET_VENDOR_CATEGORY_10;
        }
        if (((-268435456) & o) == -268435456) {
            list.add("PERMISSION_NOT_ACCESSIBLE");
            flipped |= -268435456;
        }
        if (o != flipped) {
            list.add("0x" + Integer.toHexString((~flipped) & o));
        }
        return String.join(" | ", list);
    }
}
