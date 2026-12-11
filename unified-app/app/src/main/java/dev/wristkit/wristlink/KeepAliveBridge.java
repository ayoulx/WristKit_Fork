package dev.wristkit.wristlink;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import dev.wristkit.LinkageDiagnostics;

public final class KeepAliveBridge {
    private static final String TAG = "FitKeepAlive";
    private static final String HOST = "com.huawei.health";
    private static final String PHONE_SERVICE = "com.huawei.hwservicesmgr.PhoneService";
    private static final long CHECK_EVERY_MS = 120_000L;

    private static volatile boolean running;

    private KeepAliveBridge() {}

    public static void install(Context app) {
        if (app == null || running) return;
        running = true;
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    check(app);
                } catch (RuntimeException error) {
                    Log.w(TAG, "Keepalive check failed", error);
                }
                handler.postDelayed(this, CHECK_EVERY_MS);
            }
        }, CHECK_EVERY_MS);
        LinkageDiagnostics.mark("KEEPALIVE_READY");
    }

    private static void check(Context app) {
        try {
            BundleGuard guard = new BundleGuard();
            if (!guard.keepalive(app)) return;
            if (isAlive(app, HOST + ":PhoneService")) return;
            Intent intent = new Intent().setClassName(HOST, PHONE_SERVICE);
            app.startService(intent);
            LinkageDiagnostics.mark("KEEPALIVE_RESTARTED");
            Log.i(TAG, "Restarted " + PHONE_SERVICE);
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("KEEPALIVE_FAILED", error);
        }
    }

    private static boolean isAlive(Context app, String processName) {
        ActivityManager manager = app.getSystemService(ActivityManager.class);
        if (manager == null) return true;
        for (ActivityManager.RunningAppProcessInfo info : manager.getRunningAppProcesses()) {
            if (processName.equals(info.processName)) return true;
        }
        return false;
    }

    private static final class BundleGuard {
        private long at;
        private boolean cached = true;

        boolean keepalive(Context app) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - at < 30_000L) return cached;
            at = now;
            try {
                android.os.Bundle config = dev.wristkit.wristlive.SourceSettings
                        .callHost(app, "purge_config", null, null);
                if (config != null) {
                    cached = config.getBoolean("host_keepalive", true);
                }
            } catch (RuntimeException ignored) {
            }
            return cached;
        }
    }
}
