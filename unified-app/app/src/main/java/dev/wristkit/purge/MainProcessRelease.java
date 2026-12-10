package dev.wristkit.purge;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;

import dev.wristkit.LinkageDiagnostics;
import io.github.libxposed.api.XposedInterface;

/**
 * 「释放闲置主进程」（移植自 HyperWatchLink HealthMainProcessRelease，保守简化）：
 * 主进程空闲（无前台/已启动服务、无活跃 UI）超过闲置窗口后自行退出；
 * :PhoneService / :DaemonService 永远保留（手表同步与通知监听的命脉）。
 */
public final class MainProcessRelease {
    private static final String TAG = "FitMainRelease";
    private static final String HOST = "com.huawei.health";
    /** 闲置窗口：5 分钟（HyperWatchLink 的 IDLE_MILLIS 量级）。 */
    private static final long IDLE_MILLIS = 5 * 60_000L;
    private static final long CHECK_MILLIS = 60_000L;

    private static volatile long lastActiveAt = SystemClock.uptimeMillis();
    private static volatile int resumed;

    private MainProcessRelease() {}

    public static void install(XposedInterface framework, ClassLoader loader, Context context, String process) {
        if (!HOST.equals(process)) return;
        try {
            Class<?> applicationClass = Class.forName("com.huawei.health.HealthApplication", false, loader);
            Method onCreate = applicationClass.getDeclaredMethod("onCreate");
            framework.hook(onCreate).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        if (chain.getThisObject() instanceof Application app) {
                            registerLifecycle(app);
                            scheduleChecks(app);
                        }
                        return result;
                    });
            LinkageDiagnostics.mark("PURGE_MAIN_RELEASE_READY");
        } catch (Throwable error) {
            LinkageDiagnostics.failure("PURGE_MAIN_RELEASE", error);
            Log.w(TAG, "Main release hook failed", error);
        }
    }

    private static void registerLifecycle(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityResumed(Activity a) {
                resumed++;
                lastActiveAt = SystemClock.uptimeMillis();
            }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) {
                resumed = Math.max(0, resumed - 1);
                lastActiveAt = SystemClock.uptimeMillis();
            }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    private static void scheduleChecks(Application app) {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                check(app);
                handler.postDelayed(this, CHECK_MILLIS);
            }
        }, CHECK_MILLIS);
    }

    private static void check(Application app) {
        try {
            if (!PurgeBridge.config(app).releaseMain) return;
            if (resumed > 0) return;
            if (SystemClock.uptimeMillis() - lastActiveAt < IDLE_MILLIS) return;
            ActivityManager manager = app.getSystemService(ActivityManager.class);
            if (manager == null) return;
            boolean busy = false;
            var services = manager.getRunningServices(128);
            if (services != null) {
                for (var service : services) {
                    if (service.pid != android.os.Process.myPid()) continue;
                    if (service.started || service.foreground || service.clientCount > 0) {
                        busy = true;
                        break;
                    }
                }
                if (services.size() >= 128) busy = true;
            }
            if (busy) return;
            LinkageDiagnostics.mark("PURGE_MAIN_RELEASED");
            Log.i(TAG, "Main process idle, releasing");
            android.os.Process.killProcess(android.os.Process.myPid());
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("PURGE_MAIN_RELEASE_CHECK", error);
        }
    }
}
