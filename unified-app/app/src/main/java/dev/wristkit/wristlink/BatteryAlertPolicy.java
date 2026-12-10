package dev.wristkit.wristlink;

/**
 * 手机 ↔ 手表 充电 / 电量提醒的纯 Java 状态机（无 Android 依赖，可单测）。
 *
 * <p>从 HyperWatchLink 的 {@code BatteryAlertPolicy} 移植，按腕刻只保留小米系场景：
 * 去掉 ColorOS 充电上限、旁路充电、智能充电保护等 OPPO 专属判据。</p>
 *
 * <ul>
 *   <li>手机→手表「已充满」：单次插电会话只提醒一次。标准 100% 需等到真正满
 *       （{@code BATTERY_STATUS_FULL}，或 100% 且持续 {@code NOT_CHARGING}），
 *       涓流充电中的 100%（仍 {@code CHARGING}）不提醒，100→99 回落也不提醒。</li>
 *   <li>手机→手表「电量低」：未插电且电量 ≤ 阈值（1..80，默认 20）时提醒一次，
 *       插电或回升到 {@code min(100, 阈值 + 5)} 后复位。</li>
 *   <li>手表→手机「充到阈值」：可配 60..100（默认 100）。每个充电会话一次；
 *       100% 保留原生满电去重窗口。冷启动时若已高于阈值则不补提醒。</li>
 *   <li>手表→手机「电量低」：已连接且未充电、电量 ≤ 阈值时提醒一次，
 *       充电或回升后复位。</li>
 * </ul>
 */
public final class BatteryAlertPolicy {
    /** 与 {@code BatteryManager} 常量同值，避免依赖 Android 类。 */
    public static final int STATUS_UNKNOWN = 1;
    public static final int STATUS_CHARGING = 2;
    public static final int STATUS_DISCHARGING = 3;
    public static final int STATUS_NOT_CHARGING = 4;
    public static final int STATUS_FULL = 5;

    public static final int LOW_HYSTERESIS_DELTA = 5;
    /** 100% 但仍显示充电（涓流）时，需持续该时长的 NOT_CHARGING 才算真满。 */
    public static final long FULL_NOT_CHARGING_SUSTAIN_MS = 20_000L;
    /** 原生「手表已充满」提醒的去重窗口。 */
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

    /** 手机电池采样。{@code plugged} 为 {@code BatteryManager.BATTERY_PLUGGED_*} 掩码，0=未插电。 */
    public record PhoneSample(int level, int plugged, int status, long elapsedMs) {}

    /** 手表电池采样。{@code connected=false} 时不触发任何手表侧判定。 */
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

    // —— 手机侧状态 ——
    private boolean phoneSeeded;
    private boolean phoneWasPlugged;
    private boolean phoneSawActiveChargingInPlug;
    private boolean phoneFullNotifiedForPlug;
    private long fullNotChargingSinceMs = -1L;
    private boolean phoneLowNotified;

    // —— 手表侧状态 ——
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

    /** 华为健康原生「手表已充满」已发过时调用，避免我们的提醒重复。 */
    public synchronized void markNativeWatchFullNotified(long nowElapsedMs, int chargeThreshold) {
        lastNativeWatchFullElapsedMs = nowElapsedMs;
        if (chargeThreshold >= MAX_CHARGE_THRESHOLD) watchChargedNotifiedForCharge = true;
    }

    public static int hysteresisResetLevel(int threshold) {
        return Math.min(100, Math.max(1, threshold) + LOW_HYSTERESIS_DELTA);
    }

    /**
     * 手机电池采样判定。返回 {@code null} 表示本次不提醒。
     *
     * @param fullEnabled   手机充满→提醒手表
     * @param lowEnabled    手机低电→提醒手表
     * @param lowThreshold  低电阈值（会被钳到 1..80）
     */
    public synchronized PhoneAlert evaluatePhone(
            PhoneSample sample, boolean fullEnabled, boolean lowEnabled, int lowThreshold) {
        if (sample == null || sample.level() < 0 || sample.level() > 100) return null;
        boolean plugged = sample.plugged() != 0;
        int threshold = clampLowThreshold(lowThreshold);
        PhoneAlert result = null;

        if (plugged && !phoneWasPlugged) {
            // 新的插电会话：全部复位。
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

    /**
     * 手表电池采样判定。返回 {@code null} 表示本次不提醒。
     *
     * @param chargedEnabled   手表充到阈值→提醒手机
     * @param lowEnabled       手表低电→提醒手机
     * @param chargeThreshold  充电阈值（会被钳到 60..100）
     * @param lowThreshold     低电阈值（会被钳到 1..80）
     */
    public synchronized WatchAlert evaluateWatch(
            WatchSample sample, boolean chargedEnabled, boolean lowEnabled,
            int chargeThreshold, int lowThreshold) {
        if (sample == null || !sample.connected()
                || sample.level() < 0 || sample.level() > 100) return null;
        int charge = clampChargeThreshold(chargeThreshold);
        int low = clampLowThreshold(lowThreshold);
        WatchAlert result = null;

        if (!watchSeeded) {
            // 冷启动：已高于阈值视为提醒过，避免每次启动补一条。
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
            // 新的充电会话。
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
