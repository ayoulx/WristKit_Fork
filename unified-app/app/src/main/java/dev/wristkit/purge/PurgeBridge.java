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

/**
 * 运动健康净化（移植自 HyperWatchLink HealthPurification*，宿主基线 17.0.10.330）。
 *
 * <p>三个冗余组的钩子（监控/遥测/启动 SDK）为忠实移植；进程释放做了保守简化
 * （去掉 WorkManager 停让与计划暂停的联动闸，保留前台/核心进程/重要性三道安全闸）。
 * 默认全部关闭，由界面「净化」页开关。</p>
 */
public final class PurgeBridge {
    private static final String TAG = "FitPurge";
    private static final String HOST = "com.huawei.health";

    private static volatile PurgeConfig config = PurgeConfig.DEFAULT;
    private static volatile long configAt;
    private static volatile Context appContext;

    private PurgeBridge() {}

    /** 读取配置：优先推送快照（answerFallback），每 10 秒至多回源一次。 */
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

    /** UnifiedModule 在各健康进程调用（main / :PhoneService / :DaemonService / 小组件进程）。 */
    public static void install(XposedInterface framework, Context context, ClassLoader loader, String process) {
        if (context != null) appContext = context.getApplicationContext();
        // 先挂 bootstrap 拿 Application：钩子回调里的 config() 靠它。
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
            // 开关是后开的：进程重启后自然生效；这里仍装上廉价钩子（判定在回调里做）。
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

    /** 类的方法面拓印（名字+参数数），锚点对不上时进日志。 */
    private static String surface(Class<?> type) {
        StringBuilder out = new StringBuilder();
        for (Method method : type.getDeclaredMethods()) {
            if (out.length() > 220) break;
            out.append(method.getName()).append('(').append(method.getParameterCount()).append(") ");
        }
        return out.toString().trim();
    }

    private static void attempt(XposedInterface framework, String code, Hooklet work) {
        try {
            work.apply();
            LinkageDiagnostics.mark("PURGE_" + code + "_OK");
        } catch (Throwable error) {
            LinkageDiagnostics.failure("PURGE_" + code, error);
            Log.w(TAG, "Purge hook failed: " + code, error);
        }
    }

    /** 监控组：DfxMonitorMgr + APMS（移植 HealthPurificationBridge.installMonitors）。 */
    private static void installMonitors(XposedInterface framework, ClassLoader loader, Context context) {
        // 分组抑制的方法按签名逐个尝试；签名对不上就降级为 SKIP + 拓印方法面，
        // 不再整组报错（旧实现三个锚点全挂也只看到三条 NoSuchMethodException）。
        attempt(framework, "MONITOR_B", () -> {
            Class<?> monitor = Class.forName("health.compact.a.HealthDfxMonitorMgr", false, loader);
            Method allowed = null;
            for (Method candidate : monitor.getDeclaredMethods()) {
                if (candidate.getName().equals("b") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0] == boolean.class) {
                    allowed = candidate;
                    break;
                }
            }
            if (allowed == null) {
                LinkageDiagnostics.detail("PURGE_SKIP_MONITOR_B", surface(monitor));
                return;
            }
            Method target = allowed;
            framework.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> config(context).disableMonitors ? false : chain.proceed());
        });
        attempt(framework, "MONITOR_INSTALL", () -> {
            Class<?> monitor = Class.forName("health.compact.a.HealthDfxMonitorMgr", false, loader);
            Method install = null;
            for (Method candidate : monitor.getDeclaredMethods()) {
                if (candidate.getName().equals("installMonitor")) {
                    install = candidate;
                    break;
                }
            }
            if (install == null) {
                LinkageDiagnostics.detail("PURGE_SKIP_MONITOR_INSTALL", surface(monitor));
                return;
            }
            Method target = install;
            framework.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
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

    /** 遥测组：日志上报与 DFX 接收器（移植 installTelemetry）。 */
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

    /** 启动冗余组：推送/广告/自动更新预热（移植 trimStartupSdks 块）。 */
    private static void installStartupTrim(XposedInterface framework, ClassLoader loader, Context context) {
        for (String name : List.of("com.pushwoosh.PushwooshInitProvider",
                "com.pushwoosh.firebase.FirebaseInitProvider",
                "com.google.firebase.provider.FirebaseInitProvider")) {
            attempt(framework, "SDK_PROVIDER", () -> {
                Class<?> provider;
                try {
                    provider = Class.forName(name, false, loader);
                } catch (ClassNotFoundException notBundled) {
                    LinkageDiagnostics.detail("PURGE_SKIP_SDK", "absent=" + name);
                    return;
                }
                Method onCreate = null;
                for (Method candidate : provider.getDeclaredMethods()) {
                    if (candidate.getName().equals("onCreate")) {
                        onCreate = candidate;
                        break;
                    }
                }
                if (onCreate == null) {
                    LinkageDiagnostics.detail("PURGE_SKIP_SDK", "surface=" + surface(provider));
                    return;
                }
                Method target = onCreate;
                boolean boolReturn = target.getReturnType() == boolean.class;
                framework.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!config(context).trimStartupSdks) return chain.proceed();
                            return boolReturn ? Boolean.FALSE : null;
                        });
            });
        }
        attempt(framework, "AUTO_UPDATE_SERVICE", () -> {
            Class<?> update;
            try {
                update = Class.forName("com.huawei.hwversionmgr.utils.service.UpdateService", false, loader);
            } catch (ClassNotFoundException notBundled) {
                LinkageDiagnostics.detail("PURGE_SKIP_SDK", "absent=UpdateService");
                return;
            }
            Method method;
            try {
                method = update.getDeclaredMethod("b", boolean.class);
            } catch (NoSuchMethodException signatureChanged) {
                LinkageDiagnostics.detail("PURGE_SKIP_SDK", "surface=" + surface(update));
                return;
            }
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
