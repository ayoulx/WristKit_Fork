package dev.wristkit;

import android.content.Context;
import android.os.Build;

public final class PlatformProfile {

    public enum Family {
        XIAOMI("小米 / Redmi / POCO"),
        UNSUPPORTED("未支持的机型");

        public final String label;

        Family(String label) {
            this.label = label;
        }
    }

    private static final String[] XIAOMI_BRANDS = {"Xiaomi", "Redmi", "POCO"};

    private static final String XIAOMI_CLOCK = "com.android.deskclock";
    private static final String XIAOMI_CALENDAR = "com.android.calendar";

    private PlatformProfile() {}

    public static Family family() {
        String brand = orEmpty(Build.BRAND);
        String manufacturer = orEmpty(Build.MANUFACTURER);
        if (matches(brand, manufacturer, XIAOMI_BRANDS)) return Family.XIAOMI;
        return Family.UNSUPPORTED;
    }

    public static boolean isSupported() {
        return family() == Family.XIAOMI;
    }

    public static String familyLabel() {
        return family().label;
    }

    public static String clockPackage(Context context) {
        return XIAOMI_CLOCK;
    }

    public static String calendarPackage(Context context) {
        return XIAOMI_CALENDAR;
    }

    public static String defaultClockPackage() {
        return XIAOMI_CLOCK;
    }

    public static String defaultCalendarPackage() {
        return XIAOMI_CALENDAR;
    }

    public static boolean isSystemClockPackage(String packageName) {
        return XIAOMI_CLOCK.equals(packageName);
    }

    public static boolean isSystemCalendarPackage(String packageName) {
        return XIAOMI_CALENDAR.equals(packageName);
    }

    public static boolean hasSourceCatalog() {
        return family() == Family.XIAOMI;
    }

    public static boolean supportsMediaLive() {
        return family() == Family.XIAOMI;
    }

    public static String mediaLiveUnavailableReason() {
        return isSupported() ? "" : "仅支持小米系手机";
    }

    public static String clockDisplayName() {
        return "系统时钟";
    }

    public static boolean supportsAlarmLinkage() {
        return family() == Family.XIAOMI;
    }

    public static boolean supportsDndLinkage() {
        return family() == Family.XIAOMI;
    }

    public static boolean supportsCallLive() {
        return family() == Family.XIAOMI;
    }

    public static boolean supportsPromotedOngoing() {
        return Build.VERSION.SDK_INT >= 36;
    }

    public static String[] linkagePackages(Context context) {
        return new String[]{
                clockPackage(context),
                calendarPackage(context)
        };
    }

    private static boolean matches(String brand, String manufacturer, String[] names) {
        for (String name : names) {
            if (name.equalsIgnoreCase(brand) || name.equalsIgnoreCase(manufacturer)) return true;
        }
        return false;
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
