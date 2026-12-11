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

public final class PendingReply {
    public static final String ACTION_REPLY = "dev.wristkit.PENDING_REPLY";
    private static final String EXTRA_TOKEN = "dev.wristkit.reply_token";
    private static final String TAG = "FitPendingReply";
    private static final AtomicInteger SEQ = new AtomicInteger();

    private PendingReply() {}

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
