package dev.wristkit;

import android.content.Context;
import android.os.Build;

/**
 * 厂商适配档案：集中判定联动支持的系统家族、系统组件包名与可用能力。
 *
 * <p>腕刻现仅适配 <b>小米系</b>（Xiaomi / Redmi / POCO，HyperOS）：
 * 超级岛目录可 hook，系统时钟 {@code com.android.deskclock} 与日历
 * {@code com.android.calendar} 有明确的私有类结构。
 * OPPO 系（ColorOS）适配已按需求整体移除。
 */
public final class PlatformProfile {

    /** 支持的手机家族。 */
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

    /** 当前设备的家族；不依赖 Context，供 hook 进程内快速判定。 */
    public static Family family() {
        String brand = orEmpty(Build.BRAND);
        String manufacturer = orEmpty(Build.MANUFACTURER);
        if (matches(brand, manufacturer, XIAOMI_BRANDS)) return Family.XIAOMI;
        return Family.UNSUPPORTED;
    }

    /** 联动总开关是否允许开启。 */
    public static boolean isSupported() {
        return family() == Family.XIAOMI;
    }

    /** 供 UI 文案使用的家族名。 */
    public static String familyLabel() {
        return family().label;
    }

    /** 系统时钟包名。 */
    public static String clockPackage(Context context) {
        return XIAOMI_CLOCK;
    }

    /** 系统日历包名。 */
    public static String calendarPackage(Context context) {
        return XIAOMI_CALENDAR;
    }

    /** 供 hook 分发使用：不持有 Context 时的首选包名。 */
    public static String defaultClockPackage() {
        return XIAOMI_CLOCK;
    }

    public static String defaultCalendarPackage() {
        return XIAOMI_CALENDAR;
    }

    /** 该包名是否是系统时钟。 */
    public static boolean isSystemClockPackage(String packageName) {
        return XIAOMI_CLOCK.equals(packageName);
    }

    /** 该包名是否是系统日历。 */
    public static boolean isSystemCalendarPackage(String packageName) {
        return XIAOMI_CALENDAR.equals(packageName);
    }

    /**
     * 是否存在可 hook 的「实况来源目录」。
     * 小米在 {@code com.miui.notification} 里有枚举焦点通知来源的接口。
     */
    public static boolean hasSourceCatalog() {
        return family() == Family.XIAOMI;
    }

    /** 是否支持「媒体播放实况」（小米媒体超级岛走焦点通知）。 */
    public static boolean supportsMediaLive() {
        return family() == Family.XIAOMI;
    }

    /** 该机型上媒体实况不可用的原因，供设置页说明；可用时返回空串。 */
    public static String mediaLiveUnavailableReason() {
        return isSupported() ? "" : "仅支持小米系手机";
    }

    /** 系统时钟在设置页里的显示名。 */
    public static String clockDisplayName() {
        return "系统时钟";
    }

    /**
     * 是否支持「闹钟联动」（系统闹钟 + 日历日程同步至手表）。
     * 仅小米系提供：{@code ClockBridge} 绑小米时钟私有类，{@code CalendarAlarmBridge} 绑小米日历。
     */
    public static boolean supportsAlarmLinkage() {
        return family() == Family.XIAOMI;
    }

    /** 是否支持「勿扰联动」（手表 ↔ 手机勿扰双向同步）。仅小米系提供。 */
    public static boolean supportsDndLinkage() {
        return family() == Family.XIAOMI;
    }

    /**
     * 是否展示「通话状态实况」入口。
     * 小米系通话超级岛走焦点通知（{@code miui.focus.param}），与实况窗语义同构。
     */
    public static boolean supportsCallLive() {
        return family() == Family.XIAOMI;
    }

    /** 系统是否提供 Android 16 原生 Live Updates 提升标记。 */
    public static boolean supportsPromotedOngoing() {
        return Build.VERSION.SDK_INT >= 36;
    }

    /**
     * 联动所需的系统组件包名集合，供作用域自检与诊断报告比对。
     */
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
