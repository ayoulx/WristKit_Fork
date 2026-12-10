package dev.wristkit.purge;

import java.util.Map;

/**
 * 运动健康净化配置（移植自 HyperWatchLink HealthPurificationConfig，
 * 同一宿主基线 17.0.10.330）。默认全部关闭，绝不默认开启。
 */
public final class PurgeConfig {
    public static final String RELEASE_MAIN = "purge.release_main";
    public static final String RELEASE_ON_TASK_REMOVED = "purge.release_on_task_removed";
    public static final String DISABLE_MONITORS = "purge.disable_monitors";
    public static final String DISABLE_TELEMETRY = "purge.disable_telemetry";
    public static final String TRIM_STARTUP_SDKS = "purge.trim_startup_sdks";
    public static final String THROTTLE_PERIODIC = "purge.throttle_periodic";
    public static final String CLOUD_HOURS = "purge.cloud_hours";
    public static final String TOKEN_HOURS = "purge.token_hours";

    public final boolean releaseMain;
    public final boolean releaseOnTaskRemoved;
    public final boolean disableMonitors;
    public final boolean disableTelemetry;
    public final boolean trimStartupSdks;
    public final boolean throttlePeriodic;
    public final int cloudHours;
    public final int tokenHours;

    public static final PurgeConfig DEFAULT = new PurgeConfig(false, false, false,
            false, false, false, 6, 1);

    public PurgeConfig(boolean releaseMain, boolean releaseOnTaskRemoved,
                       boolean disableMonitors, boolean disableTelemetry, boolean trimStartupSdks,
                       boolean throttlePeriodic, int cloudHours, int tokenHours) {
        this.releaseMain = releaseMain;
        this.releaseOnTaskRemoved = releaseOnTaskRemoved;
        this.disableMonitors = disableMonitors;
        this.disableTelemetry = disableTelemetry;
        this.trimStartupSdks = trimStartupSdks;
        this.throttlePeriodic = throttlePeriodic;
        this.cloudHours = hours(cloudHours, 6);
        this.tokenHours = hours(tokenHours, 1);
    }

    private static int hours(int value, int fallback) {
        return value >= 1 && value <= 168 ? value : fallback;
    }

    public boolean anyEnabled() {
        return releaseMain || releaseOnTaskRemoved || disableMonitors
                || disableTelemetry || trimStartupSdks || throttlePeriodic;
    }

    /** 从推送快照 / prefs 映射构建。 */
    public static PurgeConfig read(Map<String, ?> values) {
        if (values == null) return DEFAULT;
        return new PurgeConfig(
                Boolean.TRUE.equals(values.get(RELEASE_MAIN)),
                Boolean.TRUE.equals(values.get(RELEASE_ON_TASK_REMOVED)),
                Boolean.TRUE.equals(values.get(DISABLE_MONITORS)),
                Boolean.TRUE.equals(values.get(DISABLE_TELEMETRY)),
                Boolean.TRUE.equals(values.get(TRIM_STARTUP_SDKS)),
                Boolean.TRUE.equals(values.get(THROTTLE_PERIODIC)),
                intOf(values.get(CLOUD_HOURS), 6),
                intOf(values.get(TOKEN_HOURS), 1));
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Integer n ? n : fallback;
    }
}
