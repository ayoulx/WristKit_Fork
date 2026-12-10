package dev.wristkit.purge;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import dev.wristkit.LinkageDiagnostics;
import io.github.libxposed.api.XposedInterface;

/**
 * 「退后台彻底净化」（移植自 HyperWatchLink HealthTaskRemovalRelease，保守简化：
 * 去掉 WorkManager 停让/计划暂停联动，保留前台、核心进程、UI 重要性三道安全闸）。
 *
 * <p>宿主基线 17.0.10.330：{@code com.huawei.hwservicesmgr.PhoneService.onTaskRemoved(Intent)}。</p>
 */
public final class TaskRemovalRelease {
    private static final String TAG = "FitTaskRelease";
    private static final String HOST = "com.huawei.health";
    private static final String PHONE = HOST + ":PhoneService";
    private static final String DAEMON = HOST + ":DaemonService";

    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
            0, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(task, "wristkit-task-release");
                thread.setDaemon(true);
                return thread;
            });

    private TaskRemovalRelease() {}

    public static void install(XposedInterface framework, ClassLoader loader, Context context, String process) {
        if (!PHONE.equals(process)) return;
        try {
            Class<?> phoneService = Class.forName("com.huawei.hwservicesmgr.PhoneService", false, loader);
            Method onTaskRemoved = phoneService.getDeclaredMethod("onTaskRemoved", Intent.class);
            framework.hook(onTaskRemoved).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            return chain.proceed();
                        } finally {
                            request(context);
                        }
                    });
            LinkageDiagnostics.mark("PURGE_TASK_REMOVAL_READY");
        } catch (Throwable error) {
            LinkageDiagnostics.failure("PURGE_TASK_REMOVAL", error);
            Log.w(TAG, "Task removal hook failed", error);
        }
    }

    private static void request(Context context) {
        EXECUTOR.execute(() -> {
            try {
                PurgeConfig config = PurgeBridge.config(context);
                if (!config.releaseOnTaskRemoved) return;
                ActivityManager manager = context.getSystemService(ActivityManager.class);
                if (manager == null) return;
                // 安全闸：有任何前台/可见 UI 时不清理。
                var running = manager.getRunningAppProcesses();
                if (running == null) return;
                for (var info : running) {
                    if (info.pid == Process.myPid()) continue;
                    if (hasUiImportance(info.importance, info.importanceReasonCode)) return;
                }
                // 先清非核心辅助进程的服务，再清进程；:PhoneService/:DaemonService 永不杀。
                var services = manager.getRunningServices(Integer.MAX_VALUE);
                if (services != null) {
                    for (var service : services) {
                        if (service.uid != Process.myUid() || service.service == null
                                || !HOST.equals(service.service.getPackageName())
                                || !isHealthProcess(service.process) || isCore(service.process)) continue;
                        try {
                            context.stopService(new Intent().setComponent(service.service));
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
                int killed = 0;
                var snapshot = new ArrayList<>(running);
                snapshot.sort(Comparator.comparing(info -> !HOST.equals(info.processName)));
                for (var process : snapshot) {
                    if (!isTarget(process.processName, process.uid, process.pid)) continue;
                    try {
                        Process.killProcess(process.pid);
                        killed++;
                    } catch (RuntimeException ignored) {
                    }
                }
                LinkageDiagnostics.mark("PURGE_TASK_REMOVED count=" + killed);
                // 自己（:PhoneService）不属于清理对象：切后台不自杀，保持监听。
            } catch (RuntimeException error) {
                LinkageDiagnostics.failure("PURGE_TASK_RELEASE", error);
            }
        });
    }

    private static boolean isCore(String name) {
        return PHONE.equals(name) || DAEMON.equals(name);
    }

    private static boolean hasUiImportance(int importance, int reason) {
        return reason == ActivityManager.RunningAppProcessInfo.REASON_UNKNOWN
                && (importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                || importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE);
    }

    private static boolean isHealthProcess(String name) {
        return name != null && (HOST.equals(name) || name.startsWith(HOST + ":"));
    }

    private static boolean isTarget(String name, int uid, int pid) {
        return uid == Process.myUid() && pid > 0 && pid != Process.myPid()
                && isHealthProcess(name) && !isCore(name);
    }
}
