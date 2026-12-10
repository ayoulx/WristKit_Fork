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

/**
 * 小组件 / 磁贴 → 华为健康 {@code :PhoneService} 的手表状态查询通道。
 *
 * <p>一次有序广播、一次应答、5 秒超时，没有任何常驻组件。应答里带
 * 连接态 / 名称 / 电量 / 充电中 / 采样时刻；超时或进程未存活时回调
 * {@code null}，调用方继续展示缓存（并标注时刻），绝不假装是实时值。</p>
 */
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
    /** 5 秒与 HyperWatchLink 的宿主查询超时保持一致。 */
    public static final long TIMEOUT_MS = 5_000L;

    /** 一次查询的结果；{@code battery < 0} 表示未测到。 */
    public record Result(boolean connected, String name, int battery, boolean charging, long at) {
        public static final Result UNREACHABLE = new Result(false, "", -1, false, 0L);
    }

    private WatchStatusQuery() {}

    /**
     * 发起一次查询，结果回调始终在主线程。
     * 调用方为小组件 / 磁贴 / 设置页，发起进程必须是 {@code dev.wristkit} 自身。
     */
    public static void query(Context context, Consumer<Result> callback) {
        Handler main = new Handler(Looper.getMainLooper());
        if (context == null || !context.getPackageName().equals("dev.wristkit")) {
            main.post(() -> callback.accept(Result.UNREACHABLE));
            return;
        }
        AtomicBoolean finished = new AtomicBoolean();
        Runnable timeout = () -> {
            if (finished.compareAndSet(false, true)) callback.accept(Result.UNREACHABLE);
        };
        String id = UUID.randomUUID().toString();
        Intent request = new Intent(ACTION)
                .setPackage("com.huawei.health")
                .putExtra(EXTRA_REQUEST, id)
                .putExtra(EXTRA_AT, System.currentTimeMillis())
                .putExtra(EXTRA_ELAPSED, SystemClock.elapsedRealtime());
        main.postDelayed(timeout, TIMEOUT_MS);
        try {
            // shareIdentity 让宿主侧能按包名校验发送方（getSentFromPackage）。
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context receiverContext, Intent response) {
                    if (!finished.compareAndSet(false, true)) return;
                    main.removeCallbacks(timeout);
                    Bundle data = getResultExtras(false);
                    if (data == null || !id.equals(data.getString(EXTRA_REQUEST))) {
                        main.post(() -> callback.accept(Result.UNREACHABLE));
                        return;
                    }
                    main.post(() -> callback.accept(new Result(
                            data.getBoolean(RESULT_CONNECTED, false),
                            data.getString(RESULT_NAME, ""),
                            data.getInt(RESULT_BATTERY, -1),
                            data.getBoolean(RESULT_CHARGING, false),
                            data.getLong(RESULT_AT, 0L))));
                }
            };
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                android.app.BroadcastOptions options = android.app.BroadcastOptions.makeBasic();
                options.setShareIdentityEnabled(true);
                context.sendOrderedBroadcast(request, null, (String) null,
                        receiver, main, 0, null, options.toBundle());
            } else {
                context.sendOrderedBroadcast(request, null, (String) null,
                        receiver, main, 0, null, null);
            }
        } catch (RuntimeException failed) {
            main.removeCallbacks(timeout);
            main.post(timeout);
        }
    }

    /** 查询成功后写入小组件 / 磁贴共享缓存。 */
    public static WatchStatusCache.Snapshot store(Context context, Result result) {
        if (result == null) return WatchStatusCache.read(context);
        return WatchStatusCache.store(context, result.connected(), result.name(),
                result.battery(), result.charging(), result.at());
    }
}
