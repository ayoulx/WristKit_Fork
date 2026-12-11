package dev.wristkit.wristlink;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import dev.wristkit.LinkageDiagnostics;

public final class WatchStatusQuery {
    public static final String ACTION = "dev.wristkit.action.WATCH_STATUS_QUERY";
    public static final String EXTRA_REQUEST = "request";
    public static final String EXTRA_AT = "at";
    public static final String EXTRA_ELAPSED = "elapsed";
    public static final String RESULT_CONNECTED = "connected";
    public static final String RESULT_NAME = "name";
    public static final String RESULT_BATTERY = "battery";
    public static final String RESULT_CHARGING = "charging";
    public static final String RESULT_AT = "at";
    public static final long TIMEOUT_MS = 5_000L;

    public record Result(boolean connected, String name, int battery, boolean charging, long at) {
        public static final Result UNREACHABLE = new Result(false, "", -1, false, 0L);
    }

    private WatchStatusQuery() {}

    public static void query(Context context, Consumer<Result> callback) {
        Handler main = new Handler(Looper.getMainLooper());
        if (context == null || !context.getPackageName().equals("dev.wristkit")) {
            main.post(() -> callback.accept(Result.UNREACHABLE));
            return;
        }
        String id = UUID.randomUUID().toString();
        Bundle args = new Bundle();
        args.putString(EXTRA_REQUEST, id);
        args.putLong(EXTRA_AT, System.currentTimeMillis());
        args.putLong(EXTRA_ELAPSED, SystemClock.elapsedRealtime());
        PendingReply.query(context, "com.huawei.health", ACTION, args, TIMEOUT_MS, data -> {
            if (data == null) {
                LinkageDiagnostics.mark("WATCH_STATUS_QUERY_TIMEOUT");
                callback.accept(Result.UNREACHABLE);
                return;
            }
            if (!id.equals(data.getString(EXTRA_REQUEST))) {
                LinkageDiagnostics.mark("WATCH_STATUS_QUERY_BAD_RESULT");
                callback.accept(Result.UNREACHABLE);
                return;
            }
            LinkageDiagnostics.mark("WATCH_STATUS_QUERY_OK");
            callback.accept(new Result(
                    data.getBoolean(RESULT_CONNECTED, false),
                    data.getString(RESULT_NAME, ""),
                    data.getInt(RESULT_BATTERY, -1),
                    data.getBoolean(RESULT_CHARGING, false),
                    data.getLong(RESULT_AT, 0L)));
        });
    }

    public static WatchStatusCache.Snapshot store(Context context, Result result) {
        if (result == null) return WatchStatusCache.read(context);
        return WatchStatusCache.store(context, result.connected(), result.name(),
                result.battery(), result.charging(), result.at());
    }
}
