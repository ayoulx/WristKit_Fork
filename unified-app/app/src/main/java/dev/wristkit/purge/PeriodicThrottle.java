package dev.wristkit.purge;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import dev.wristkit.LinkageDiagnostics;
import io.github.libxposed.api.XposedInterface;

/**
 * 「精简后台周期任务」（移植自 HyperWatchLink HealthPurificationScheduling +
 * HealthPurificationPolicy 的 worker 门控，宿主基线 17.0.10.330）。
 *
 * <p>暂停手机计步与闲置小组件刷新任务，云同步/账号刷新间隔可调；
 * 手表同步（:PhoneService 的收发）不在暂停范围。小部件占用判定用
 * AppWidgetManager 静态检查（无实例 = 闲置），未判定为闲置的一律放行。</p>
 */
public final class PeriodicThrottle {
    private static final String TAG = "FitPeriodicThrottle";

    private static final String STEP_MANAGER = "com.huawei.health.manager.backwork.StepInitWorkManager";
    private static final String STEP_WORKER = STEP_MANAGER + "$StepInitChargeWorker";
    private static final String LOG_WORKER = "com.huawei.hwdevice.phoneprocess.util.LogUploadWorker";
    private static final String TOKEN_MANAGER = "com.huawei.login.huaweilogin.ThirdPartyLoginManager";
    private static final String CLOUD_WORKER = "com.huawei.hihealthservice.manager.SyncCloudInitWorkManager$OneHourSyncWorker";

    private static final Map<String, String> WIDGETS = new HashMap<>();
    static {
        WIDGETS.put("com.huawei.health.ui.notification.utils.XiaomiWidgetWorkManager$XiaomiWidgetRefreshWorker",
                "com.huawei.health.ui.widget.XiaomiWidgetProvider");
        WIDGETS.put("com.huawei.health.ui.notification.utils.MenstrualWidgetWorkManager$MenstrualWidgetRefreshWorker",
                "com.huawei.health.ui.widget.MenstrualCycleWidgetProvider");
        WIDGETS.put("com.huawei.health.ui.notification.utils.DietRecordWidgetWorkManager$DietRecordWidgetRefreshWorker",
                "com.huawei.health.ui.widget.DietRecordWidgetProvider");
        WIDGETS.put("com.huawei.health.util.DrinkWaterWidgetWorkManager$DrinkWaterWidgetRefreshWorker",
                "com.huawei.health.ui.widget.DrinkWaterWidgetProvider");
    }

    /** 预制的「成功」Future：跳过 worker 时原样返回，WorkManager 不会重试。 */
    private static volatile Object successfulWork;

    /** 小部件占用缓存（60 秒）：provider 无实例 = 闲置。 */
    private static volatile long unusedAt;
    private static volatile Set<String> unusedWidgets = Set.of();

    private PeriodicThrottle() {}

    public static void install(XposedInterface framework, ClassLoader loader, Context context, String process) {
        buildSuccessStub(loader);
        Set<String> workers = new HashSet<>(WIDGETS.keySet());
        workers.add(STEP_WORKER);
        workers.add(LOG_WORKER);
        for (String name : workers) {
            attempt(framework, "WORKER", () -> {
                Class<?> worker = Class.forName(name, false, loader);
                Method entry = worker.getDeclaredMethod("startRemoteWork");
                framework.hook(entry).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            PurgeConfig config = PurgeBridge.config(context);
                            if (successfulWork != null && skipWorker(name, config, context)) {
                                LinkageDiagnostics.mark("PURGE_WORKER_SKIPPED");
                                return successfulWork;
                            }
                            return chain.proceed();
                        });
            });
        }
        attempt(framework, "CLOUD_INTERVAL", () -> {
            Class<?> builder = Class.forName("androidx.work.PeriodicWorkRequest$Builder", false, loader);
            java.lang.reflect.Executable ctor = builder.getDeclaredConstructor(Class.class, long.class, TimeUnit.class);
            framework.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        PurgeConfig config = PurgeBridge.config(context);
                        Object workerClass = chain.getArg(0);
                        if (config.throttlePeriodic && workerClass instanceof Class<?> cls
                                && CLOUD_WORKER.equals(cls.getName())) {
                            Object[] args = chain.getArgs().toArray();
                            args[1] = (long) config.cloudHours;
                            args[2] = TimeUnit.HOURS;
                            LinkageDiagnostics.mark("PURGE_CLOUD_INTERVAL");
                            return chain.proceed(args);
                        }
                        return chain.proceed();
                    });
        });
        attempt(framework, "TOKEN_INTERVAL", () -> {
            Class<?> token = Class.forName(TOKEN_MANAGER, false, loader);
            Method refresh = token.getDeclaredMethod("timedRefreshAt", long.class);
            framework.hook(refresh).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        PurgeConfig config = PurgeBridge.config(context);
                        long deadline = (Long) chain.getArg(0);
                        long now = System.currentTimeMillis();
                        if (!config.throttlePeriodic || deadline <= now) return chain.proceed();
                        Object[] args = chain.getArgs().toArray();
                        args[0] = now + TimeUnit.HOURS.toMillis(config.tokenHours);
                        LinkageDiagnostics.mark("PURGE_TOKEN_INTERVAL");
                        return chain.proceed(args);
                    });
        });
        // 计步与闲置小任务的初始化：throttle 开启时直接吞掉。
        attempt(framework, "STEP_WORK_INIT", () -> suppress(framework, loader,
                STEP_MANAGER, "a", () -> PurgeBridge.config(context).throttlePeriodic));
        attempt(framework, "STEP_ALARM", () -> {
            Class<?> alarm = Class.forName("com.huawei.health.manager.util.UploadStaticAlarmUtil", false, loader);
            for (String name : new String[]{"a", "e"}) {
                Method method = findAny(alarm, name);
                if (method == null) continue;
                framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> PurgeBridge.config(context).throttlePeriodic
                                ? defaultValue(method.getReturnType()) : chain.proceed());
            }
        });
        attempt(framework, "SPORT_REMINDER", () -> suppress(framework, loader,
                "com.huawei.health.threeCircle.remind.receiver.SportRemindReceiver", "onReceive",
                () -> PurgeBridge.config(context).throttlePeriodic));
        // 小部件刷新任务的初始化入口。
        installWidgetInit(framework, loader, context,
                "com.huawei.health.ui.notification.utils.MenstrualWidgetWorkManager", "e");
        installWidgetInit(framework, loader, context,
                "com.huawei.health.ui.notification.utils.DietRecordWidgetWorkManager", "b");
        installWidgetInit(framework, loader, context,
                "com.huawei.health.util.DrinkWaterWidgetWorkManager", "c");
        attempt(framework, "WIDGET_XIAOMI", () -> suppress(framework, loader,
                "com.huawei.health.ui.notification.utils.XiaomiWidgetWorkManager", "a",
                () -> PurgeBridge.config(context).throttlePeriodic
                        && unused(context).contains("com.huawei.health.ui.widget.XiaomiWidgetProvider")));
        LinkageDiagnostics.mark("PURGE_THROTTLE_READY");
    }

    private static void installWidgetInit(XposedInterface framework, ClassLoader loader,
                                          Context context, String className, String method) {
        attempt(framework, "WIDGET_INIT", () -> suppress(framework, loader, className, method,
                () -> PurgeBridge.config(context).throttlePeriodic));
    }

    private interface Cond {
        boolean on();
    }

    /** 方法级抑制：条件成立返回类型默认值，否则照常执行。 */
    private static void suppress(XposedInterface framework, ClassLoader loader,
                                 String className, String methodName, Cond cond) throws Throwable {
        Class<?> type = Class.forName(className, false, loader);
        Method target = findAny(type, methodName);
        if (target == null) return;
        Class<?> returnType = target.getReturnType();
        framework.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> cond.on() ? defaultValue(returnType) : chain.proceed());
    }

    private static Method findAny(Class<?> type, String name) {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) && !Modifier.isStatic(method.getModifiers())) {
                method.setAccessible(true);
                return method;
            }
        }
        return null;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }

    private static void buildSuccessStub(ClassLoader loader) {
        try {
            Class<?> future = Class.forName("androidx.work.impl.utils.futures.SettableFuture", false, loader);
            Object done = future.getMethod("create").invoke(null);
            Object result = Class.forName("androidx.work.ListenableWorker$Result", false, loader)
                    .getMethod("success").invoke(null);
            future.getMethod("set", Object.class).invoke(done, result);
            successfulWork = done;
        } catch (Throwable error) {
            Log.w(TAG, "Could not prebuild worker success stub", error);
        }
    }

    /** worker 跳过门控（移植 HealthPurificationPolicy.skipWorker；小部件闲置静态判定）。 */
    private static boolean skipWorker(String worker, PurgeConfig config, Context context) {
        if (LOG_WORKER.equals(worker)) return config.disableTelemetry;
        if (!config.throttlePeriodic) return false;
        if (STEP_WORKER.equals(worker)) return true;
        String widget = WIDGETS.get(worker);
        return widget != null && unused(context).contains(widget);
    }

    private static Set<String> unused(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (now - unusedAt < 60_000L && !unusedWidgets.isEmpty()) return unusedWidgets;
        Set<String> found = new HashSet<>();
        try {
            AppWidgetManager manager = context == null ? null : context.getSystemService(AppWidgetManager.class);
            if (manager != null) {
                for (String provider : WIDGETS.values()) {
                    int[] ids = manager.getAppWidgetIds(new ComponentName("com.huawei.health", provider));
                    if (ids == null || ids.length == 0) found.add(provider);
                }
            }
        } catch (RuntimeException ignored) {
        }
        unusedWidgets = found;
        unusedAt = now;
        return found;
    }

    private static void attempt(XposedInterface framework, String code, Throwing work) {
        try {
            work.run();
        } catch (Throwable error) {
            LinkageDiagnostics.failure("PURGE_" + code, error);
            Log.w(TAG, "Periodic throttle hook failed: " + code, error);
        }
    }

    private interface Throwing {
        void run() throws Throwable;
    }
}
