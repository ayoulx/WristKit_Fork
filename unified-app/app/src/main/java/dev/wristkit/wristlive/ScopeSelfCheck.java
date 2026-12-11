package dev.wristkit.wristlive;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class ScopeSelfCheck {
    public static final String ACTION = "dev.wristkit.SCOPE_PING";
    private static final String TAG = "FitScopeCheck";

    private ScopeSelfCheck() {}

    public static void install(String pkg) {
        install(pkg, 0);
    }

    private static void install(String pkg, int attempt) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object app = activityThread.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                Context context = ((Context) app).getApplicationContext();
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context receiverContext, Intent intent) {
                        if (intent == null) return;
                        Bundle data = new Bundle();
                        data.putString("pkg", context.getPackageName());
                        data.putString("process", String.valueOf(android.os.Process.myPid()));
                        dev.wristkit.wristlink.PendingReply.reply(context, intent, data);
                    }
                };
                context.registerReceiver(receiver, new IntentFilter(ACTION),
                        Context.RECEIVER_EXPORTED);
                Log.i(TAG, "Scope ping ready in " + pkg);
                return;
            }
        } catch (Throwable error) {
            Log.w(TAG, "Scope ping install failed for " + pkg + " attempt " + attempt, error);
        }
        if (attempt < 20) {
            long delay = Math.min(150L + 100L * attempt, 1_500L);
            Handler handler = new Handler(Looper.getMainLooper());
            handler.postDelayed(() -> install(pkg, attempt + 1), delay);
        }
    }

    public static boolean queryBlocking(Context context, String pkg) {
        if (context == null || pkg == null) return false;
        java.util.concurrent.atomic.AtomicReference<Bundle> result = new java.util.concurrent.atomic.AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        dev.wristkit.wristlink.PendingReply.query(context, pkg, ACTION, null, 1_500L, data -> {
            result.set(data);
            latch.countDown();
        });
        try {
            return latch.await(2_000, TimeUnit.MILLISECONDS)
                    && result.get() != null
                    && pkg.equals(result.get().getString("pkg"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public static void query(Context context, String pkg, Consumer<Boolean> callback) {
        new Thread(() -> callback.accept(queryBlocking(context, pkg)), "scope-ping-" + pkg).start();
    }
}
