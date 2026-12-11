package dev.wristkit.wristlink;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.DateFormat;
import java.util.Date;

public final class WatchStatusCache {
    private static final String PREFS = "dev.wristkit.widget_status_v1";
    private static final String KEY_BATTERY = "battery";
    private static final String KEY_CHARGING = "charging";
    private static final String KEY_CONNECTED = "connected";
    private static final String KEY_NAME = "name";
    private static final String KEY_AT = "at";

    public record Snapshot(boolean connected, String watchName, int battery, boolean charging, long measuredAt) {
        public boolean hasBattery() { return battery >= 0; }

        static Snapshot empty() { return new Snapshot(false, "", -1, false, 0L); }
    }

    private WatchStatusCache() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static Snapshot read(Context context) {
        SharedPreferences prefs = prefs(context);
        return new Snapshot(
                prefs.getBoolean(KEY_CONNECTED, false),
                prefs.getString(KEY_NAME, ""),
                prefs.getInt(KEY_BATTERY, -1),
                prefs.getBoolean(KEY_CHARGING, false),
                prefs.getLong(KEY_AT, 0L));
    }

    public static Snapshot store(Context context, boolean connected, String watchName,
            int battery, boolean charging, long measuredAt) {
        Snapshot previous = read(context);
        if (connected && battery >= 0) {
            Snapshot next = new Snapshot(true,
                    watchName == null ? "" : watchName.trim(),
                    Math.max(0, Math.min(100, battery)),
                    charging,
                    measuredAt > 0 ? measuredAt : System.currentTimeMillis());
            prefs(context).edit()
                    .putBoolean(KEY_CONNECTED, true)
                    .putString(KEY_NAME, next.watchName())
                    .putInt(KEY_BATTERY, next.battery())
                    .putBoolean(KEY_CHARGING, next.charging())
                    .putLong(KEY_AT, next.measuredAt())
                    .apply();
            return next;
        }
        if (!connected) {
            Snapshot next = new Snapshot(false, previous.watchName(), previous.battery(),
                    previous.charging(), previous.measuredAt());
            prefs(context).edit().putBoolean(KEY_CONNECTED, false).apply();
            return next;
        }
        return previous;
    }

    public static String timeLabel(long at) {
        if (at <= 0) return "";
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(at));
    }
}
