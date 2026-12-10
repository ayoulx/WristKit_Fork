package dev.wristkit.wristlink;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 宿主 → 模块界面的回包通道。
 *
 * <p>宿主（com.huawei.health）受包可见性限制看不见 dev.wristkit，普通广播回不来。
 * {@link PendingIntent} 是应用自己签发的令牌：宿主只需要触发它，系统以应用自己的
 * 身份把回包投递给应用——绕开可见性限制，AOSP 标准解法。</p>
 *
 * <p>用法：应用侧 {@link #query} 发请求（内带回调令牌），宿主侧 {@link #reply} 回发。</p>
 */
public final class PendingReply {
    public static final String ACTION_REPLY = "dev.wristkit.PENDING_REPLY";
    private static final String EXTRA_TOKEN = "dev.wristkit.reply_token";
    private static final String TAG = "FitPendingReply";
    private static final AtomicInteger SEQ = new AtomicInteger();

    private PendingReply() {}

    /** 宿主侧：从请求 Intent 里取回调令牌并回发数据。 */
    public static void reply(Context context, Intent request, Bundle data) {
        if (request == null) return;
        try {
            PendingIntent token = request.getParcelableExtra(EXTRA_TOKEN);
            if (token != null) {
                Intent fill = new Intent();
                if (data != null) fill.putExtras(data);
                token.send(context, 0, fill);
            }
        } catch (Throwable error) {
            Log.w(TAG, "PendingReply send failed", error);
        }
    }

    /**
     * 应用侧：发请求并等回包。请求广播发往 {@code targetPackage}，回包经 PendingIntent
     * 投递回本应用的动态接收器。
     */
    public static void query(Context context, String targetPackage, String requestAction,
                             Bundle args, long timeoutMs, Consumer<Bundle> callback) {
        if (context == null || targetPackage == null || requestAction == null) {
            callback.accept(null);
            return;
        }
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean finished = new AtomicBoolean();
        Runnable timeout = () -> {
            if (finished.compareAndSet(false, true)) callback.accept(null);
        };
        BroadcastReceiver answer = new BroadcastReceiver() {
            @Override public void onReceive(Context receiverContext, Intent intent) {
                if (!finished.compareAndSet(false, true)) return;
                main.removeCallbacks(timeout);
                try {
                    app.unregisterReceiver(this);
                } catch (RuntimeException ignored) {
                }
                Bundle data = intent == null ? null : intent.getExtras();
                main.post(() -> callback.accept(data));
            }
        };
        try {
            Intent reply = new Intent(ACTION_REPLY).setPackage(app.getPackageName());
            PendingIntent token = PendingIntent.getBroadcast(app,
                    SEQ.incrementAndGet(), reply,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Intent request = new Intent(requestAction)
                    .setPackage(targetPackage)
                    .putExtra(EXTRA_TOKEN, token);
            if (args != null) request.putExtras(args);
            app.registerReceiver(answer, new IntentFilter(ACTION_REPLY), Context.RECEIVER_EXPORTED);
            main.postDelayed(timeout, timeoutMs);
            app.sendBroadcast(request);
        } catch (Throwable error) {
            Log.w(TAG, "PendingReply query failed for " + requestAction, error);
            main.removeCallbacks(timeout);
            if (finished.compareAndSet(false, true)) {
                try {
                    app.unregisterReceiver(answer);
                } catch (RuntimeException ignored) {
                }
                callback.accept(null);
            }
        }
    }
}
