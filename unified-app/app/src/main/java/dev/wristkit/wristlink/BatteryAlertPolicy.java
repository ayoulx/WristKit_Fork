package dev.wristkit.wristlink;

public final class BatteryAlertPolicy {
    public static final int STATUS_UNKNOWN = 1;
    public static final int STATUS_CHARGING = 2;
    public static final int STATUS_DISCHARGING = 3;
    public static final int STATUS_NOT_CHARGING = 4;
    public static final int STATUS_FULL = 5;

    public static final int LOW_HYSTERESIS_DELTA = 5;
    public static final long FULL_NOT_CHARGING_SUSTAIN_MS = 20_000L;
    public static final long NATIVE_WATCH_FULL_DEDUP_MS = 60_000L;

    public static final int MIN_LOW_THRESHOLD = 1;
    public static final int MAX_LOW_THRESHOLD = 80;
    public static final int DEFAULT_LOW_THRESHOLD = 20;
    public static final int MIN_CHARGE_THRESHOLD = 60;
    public static final int MAX_CHARGE_THRESHOLD = 100;
    public static final int DEFAULT_CHARGE_THRESHOLD = 100;

    public static int clampLowThreshold(int percent) {
        return Math.max(MIN_LOW_THRESHOLD, Math.min(MAX_LOW_THRESHOLD, percent));
    }

    public static int clampChargeThreshold(int percent) {
        return Math.max(MIN_CHARGE_THRESHOLD, Math.min(MAX_CHARGE_THRESHOLD, percent));
    }

    public record PhoneSample(int level, int plugged, int status, long elapsedMs) {}

    public record WatchSample(boolean connected, int level, boolean charging, long elapsedMs) {}

    public enum PhoneAlertKind { FULL, LOW }

    public record PhoneAlert(PhoneAlertKind kind, int level) {
        public static PhoneAlert full(int level) { return new PhoneAlert(PhoneAlertKind.FULL, level); }
        public static PhoneAlert low(int level) { return new PhoneAlert(PhoneAlertKind.LOW, level); }
    }

    public enum WatchAlertKind { CHARGED, LOW }

    public record WatchAlert(WatchAlertKind kind, int level, int chargeThreshold) {
        public static WatchAlert charged(int level, int threshold) {
            return new WatchAlert(WatchAlertKind.CHARGED, level, threshold);
        }
        public static WatchAlert low(int level) {
            return new WatchAlert(WatchAlertKind.LOW, level, DEFAULT_CHARGE_THRESHOLD);
        }
    }

    private boolean phoneSeeded;
    private boolean phoneWasPlugged;
    private boolean phoneSawActiveChargingInPlug;
    private boolean phoneFullNotifiedForPlug;
    private long fullNotChargingSinceMs = -1L;
    private boolean phoneLowNotified;

    private boolean watchSeeded;
    private boolean watchWasCharging;
    private boolean watchSawBelowFullInCharge;
    private boolean watchChargedNotifiedForCharge;
    private long lastNativeWatchFullElapsedMs = -1L;
    private boolean watchLowNotified;

    public synchronized void resetAll() {
        phoneSeeded = false;
        phoneWasPlugged = false;
        phoneSawActiveChargingInPlug = false;
        phoneFullNotifiedForPlug = false;
        fullNotChargingSinceMs = -1L;
        phoneLowNotified = false;
        watchSeeded = false;
        watchWasCharging = false;
        watchSawBelowFullInCharge = false;
        watchChargedNotifiedForCharge = false;
        lastNativeWatchFullElapsedMs = -1L;
        watchLowNotified = false;
    }

    public synchronized void markNativeWatchFullNotified(long nowElapsedMs, int chargeThreshold) {
        lastNativeWatchFullElapsedMs = nowElapsedMs;
        if (chargeThreshold >= MAX_CHARGE_THRESHOLD) watchChargedNotifiedForCharge = true;
    }

    public static int hysteresisResetLevel(int threshold) {
        return Math.min(100, Math.max(1, threshold) + LOW_HYSTERESIS_DELTA);
    }

    public synchronized PhoneAlert evaluatePhone(
            PhoneSample sample, boolean fullEnabled, boolean lowEnabled, int lowThreshold) {
        if (sample == null || sample.level() < 0 || sample.level() > 100) return null;
        boolean plugged = sample.plugged() != 0;
        int threshold = clampLowThreshold(lowThreshold);
        PhoneAlert result = null;

        if (plugged && !phoneWasPlugged) {
            phoneFullNotifiedForPlug = false;
            phoneLowNotified = false;
            phoneSawActiveChargingInPlug = false;
            fullNotChargingSinceMs = -1L;
        }
        phoneWasPlugged = plugged;
        if (plugged && sample.status() == STATUS_CHARGING) {
            phoneSawActiveChargingInPlug = true;
        }

        if (fullEnabled && plugged && !phoneFullNotifiedForPlug && sample.level() >= 100) {
            boolean fullStatus = sample.status() == STATUS_FULL;
            boolean sustainedNotCharging = false;
            if (sample.status() == STATUS_NOT_CHARGING) {
                if (fullNotChargingSinceMs < 0) {
                    fullNotChargingSinceMs = sample.elapsedMs();
                }
                sustainedNotCharging = sample.elapsedMs() - fullNotChargingSinceMs >= FULL_NOT_CHARGING_SUSTAIN_MS;
            } else {
                fullNotChargingSinceMs = -1L;
            }
            if (fullStatus || sustainedNotCharging) {
                phoneFullNotifiedForPlug = true;
                result = PhoneAlert.full(sample.level());
            }
        }

        if (lowEnabled && !plugged) {
            if (!phoneLowNotified && sample.level() <= threshold) {
                phoneLowNotified = true;
                result = PhoneAlert.low(sample.level());
            } else if (phoneLowNotified && sample.level() >= hysteresisResetLevel(threshold)) {
                phoneLowNotified = false;
            }
        } else if (plugged) {
            phoneLowNotified = false;
        }

        if (!plugged) {
            phoneFullNotifiedForPlug = false;
            phoneSawActiveChargingInPlug = false;
            fullNotChargingSinceMs = -1L;
        }
        return result;
    }

    public synchronized WatchAlert evaluateWatch(
            WatchSample sample, boolean chargedEnabled, boolean lowEnabled,
            int chargeThreshold, int lowThreshold) {
        if (sample == null || !sample.connected()
                || sample.level() < 0 || sample.level() > 100) return null;
        int charge = clampChargeThreshold(chargeThreshold);
        int low = clampLowThreshold(lowThreshold);
        WatchAlert result = null;

        if (!watchSeeded) {
            watchSeeded = true;
            if (sample.level() >= charge) {
                watchChargedNotifiedForCharge = true;
                watchSawBelowFullInCharge = false;
            }
            if (sample.level() > low) {
                watchLowNotified = false;
            } else {
                watchLowNotified = true;
            }
            watchWasCharging = sample.charging();
            return null;
        }

        if (sample.charging() && !watchWasCharging) {
            watchChargedNotifiedForCharge = false;
            watchLowNotified = false;
            watchSawBelowFullInCharge = false;
        }
        if (!sample.charging()) {
            watchSawBelowFullInCharge = true;
        }
        watchWasCharging = sample.charging();

        if (chargedEnabled && sample.charging() && !watchChargedNotifiedForCharge
                && sample.level() >= charge) {
            boolean dedup = lastNativeWatchFullElapsedMs > 0
                    && charge >= MAX_CHARGE_THRESHOLD
                    && sample.elapsedMs() - lastNativeWatchFullElapsedMs < NATIVE_WATCH_FULL_DEDUP_MS;
            if (!dedup) {
                watchChargedNotifiedForCharge = true;
                result = WatchAlert.charged(sample.level(), charge);
            }
        }

        if (lowEnabled && !sample.charging() && sample.level() <= low) {
            if (!watchLowNotified) {
                watchLowNotified = true;
                result = WatchAlert.low(sample.level());
            }
        } else if (sample.level() > low || sample.charging()) {
            if (sample.level() >= hysteresisResetLevel(low) || sample.charging()) {
                watchLowNotified = false;
            }
        }
        return result;
    }
}
