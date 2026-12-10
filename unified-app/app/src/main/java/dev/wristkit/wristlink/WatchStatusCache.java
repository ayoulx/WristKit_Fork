package dev.wristkit.wristlink;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.DateFormat;
import java.util.Date;

/**
 * 小组件 / 磁贴共用的手表状态缓存。
 *
 * <p>腕刻不跑常驻后台进程，小组件无法自己轮询。这里持久化最近一次读数
 * （含采样时刻），渲染时如实展示「更新于 xx:xx」，点按才向华为健康的
 * {@code :PhoneService} 发起一次查询并覆盖缓存——与 HyperWatchLink 的
 * {@code WatchStatusCache} 同构。</p>
 */
public final class WatchStatusCache {
    private static final String PREFS = "dev.wristkit.widget_status_v1";
    private static final String KEY_BATTERY = "battery";
    private static final String KEY_CHARGING = "charging";
    private static final String KEY_CONNECTED = "connected";
    private static final String KEY_NAME = "name";
    private static final String KEY_AT = "at";

    /** 缓存快照；{@code battery < 0} 表示从未测到过。 */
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

    /**
     * 落一份查询结果。只有「已连接 + 有真实读数」才更新数值；
     * 断连时保留最后读数但把连接标记改掉，绝不凭空造数。
     */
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
        // 已连接但还没有读数：维持原样，不发明数值。
        return previous;
    }

    /** 「更新于」用的短时刻，例如 14:32。 */
    public static String timeLabel(long at) {
        if (at <= 0) return "";
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(at));
    }
}
