package dev.wristkit.purge;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.wristkit.LinkageDiagnostics;
import dev.wristkit.wristlive.SourceSettings;
import io.github.libxposed.api.XposedInterface;

public final class PurgeBridge {
    private static final String TAG = "FitPurge";
    private static final String HOST = "com.huawei.health";

    private static volatile PurgeConfig config = PurgeConfig.DEFAULT;
    private static volatile long configAt;
    private static volatile Context appContext;

    private PurgeBridge() {}

    public static PurgeConfig config(Context context) {
        if (context == null) context = appContext;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - configAt < 10_000L && config != PurgeConfig.DEFAULT) return config;
        try {
            if (context != null) {
                Bundle data = SourceSettings.callHost(context, "purge_config", null, null);
                if (data != null) {
                    java.util.HashMap<String, Object> map = new java.util.HashMap<>();
                    for (String key : data.keySet()) map.put(key, data.get(key));
                    config = PurgeConfig.read(map);
                    configAt = now;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return config;
    }

    public static void install(XposedInterface framework, Context context, ClassLoader loader, String process) {
        if (context != null) appContext = context.getApplicationContext();
        try {
            Class<?> applicationClass = Class.forName("com.huawei.health.HealthApplication", false, loader);
            Method attach = applicationClass.getDeclaredMethod("attachBaseContext", Context.class);
            framework.hook(attach).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        if (chain.getArg(0) instanceof Context base) {
                            appContext = base.getApplicationContext();
                        }
                        return result;
                    });
        } catch (Throwable error) {
            Log.w(TAG, "Purge bootstrap hook failed", error);
        }
        PurgeConfig active = config(context);
        if (!active.anyEnabled()) {
            Log.i(TAG, "Purge hooks armed (all switches off) in " + process);
        }
        boolean isMain = HOST.equals(process);
        boolean isPhone = (HOST + ":PhoneService").equals(process);
        boolean isDaemon = (HOST + ":DaemonService").equals(process);
        boolean isAux = !isMain && !isPhone && !isDaemon;

        installMonitors(framework, loader, context);
        installTelemetry(framework, loader, context);
        installStartupTrim(framework, loader, context);
        PeriodicThrottle.install(framework, loader, context, process);
        if (isPhone) {
            TaskRemovalRelease.install(framework, loader, context, process);
        }
        if (isMain) {
            MainProcessRelease.install(framework, loader, context, process);
        }
        LinkageDiagnostics.mark("PURGE_READY_" + (isAux ? "AUX" : isMain ? "MAIN" : isPhone ? "PHONE" : "DAEMON"));
    }

    private interface Hooklet {
        void apply() throws Throwable;
    }

    private static void attempt(XposedInterface framework, String code, Hooklet work) {
        try {
            work.apply();
        } catch (Throwable error) {
            LinkageDiagnostics.failure("PURGE_" + code, error);
            Log.w(TAG, "Purge hook failed: " + code, error);
        }
    }

    private static void installMonitors(XposedInterface framework, ClassLoader loader, Context context) {
        attempt(framework, "MONITORS", () -> {
            Class<?> monitor = Class.forName("health.compact.a.HealthDfxMonitorMgr", false, loader);
            Method allowed = monitor.getDeclaredMethod("b", boolean.class);
            framework.hook(allowed).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).disableMonitors ? false : chain.proceed());
            Method install = monitor.getDeclaredMethod("installMonitor", Context.class);
            framework.hook(install).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (config(context).disableMonitors) {
                            LinkageDiagnostics.mark("PURGE_MONITOR_BLOCKED");
                            return null;
                        }
                        return chain.proceed();
                    });
            Class<?> apms = Class.forName("com.huawei.agconnect.apms.APMS", false, loader);
            for (String api : List.of("enableAnrMonitor", "enableCollection",
                    "enableFpsDropTracer", "enableWebViewMonitor")) {
                try {
                    Method method = apms.getDeclaredMethod(api, boolean.class);
                    framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                if (!config(context).disableMonitors) return chain.proceed();
                                Object[] args = chain.getArgs().toArray();
                                args[0] = false;
                                return chain.proceed(args);
                            });
                } catch (NoSuchMethodException ignored) {
                }
            }
            Method start = apms.getDeclaredMethod("start", Context.class);
            framework.hook(start).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).disableMonitors ? null : chain.proceed());
        });
    }

    private static void installTelemetry(XposedInterface framework, ClassLoader loader, Context context) {
        attempt(framework, "TELEMETRY_ENQUEUE", () -> {
            Class<?> enqueue = Class.forName("nfh", false, loader);
            Method method = enqueue.getDeclaredMethod("d",
                    Context.class, String.class, String.class, String.class);
            framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).disableTelemetry ? null : chain.proceed());
        });
        attempt(framework, "TELEMETRY_RECEIVER", () -> {
            Class<?> receiver = Class.forName(
                    "com.huawei.hwdevice.mainprocess.receiver.hwdfx.DeviceTriggerDfxReceiver", false, loader);
            Method method = receiver.getDeclaredMethod("onReceive", Context.class, Intent.class);
            framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).disableTelemetry ? null : chain.proceed());
        });
    }

    private static void installStartupTrim(XposedInterface framework, ClassLoader loader, Context context) {
        for (String name : List.of("com.pushwoosh.PushwooshInitProvider",
                "com.pushwoosh.firebase.FirebaseInitProvider",
                "com.google.firebase.provider.FirebaseInitProvider")) {
            attempt(framework, "SDK_PROVIDER", () -> {
                Class<?> provider = Class.forName(name, false, loader);
                Method onCreate = provider.getDeclaredMethod("onCreate", boolean.class);
                framework.hook(onCreate).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> config(context).trimStartupSdks ? false : chain.proceed());
            });
        }
        attempt(framework, "AUTO_UPDATE_SERVICE", () -> {
            Class<?> update = Class.forName("com.huawei.hwversionmgr.utils.service.UpdateService", false, loader);
            Method method = update.getDeclaredMethod("b", boolean.class);
            framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).trimStartupSdks ? false : chain.proceed());
        });
        attempt(framework, "ADS_INIT", () -> {
            Class<?> ads = Class.forName("com.huawei.openalliance.ad.inter.HiAd", false, loader);
            Method options = ads.getDeclaredMethod("initOptions", Context.class);
            framework.hook(options).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).trimStartupSdks ? null : chain.proceed());
            try {
                Method prefetch = ads.getDeclaredMethod("placementAdPreCfgReq");
                framework.hook(prefetch).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> config(context).trimStartupSdks ? null : chain.proceed());
            } catch (NoSuchMethodException ignored) {
            }
        });
    }
}
