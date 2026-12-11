package dev.wristkit;

import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import dev.wristkit.wristlive.CalendarAlarmBridge;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public final class UnifiedModule extends XposedModule {
    static final String TAG = "HealthUnified";
    private static final String PHONE_SERVICE = DetailTrimModule.HOST + ":PhoneService";

    private XposedModuleInterface.ModuleLoadedParam loadedParam;
    private String processName = "";
    private DetailTrimModule nativeEngine;
    private XposedModule watchLinkModule;
    private dev.wristkit.wristlive.WristLiveBridge wristLive;
    private dev.wristkit.wristlive.DndSyncBridge dndSync;
    private boolean linkExtrasStarted;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        loadedParam = param;
        processName = param.getProcessName();
        LinkageDiagnostics.install(this, processName);
        try {
            android.content.pm.ApplicationInfo info = getModuleApplicationInfo();
            if (info != null && info.sourceDir != null) {
                dev.wristkit.ui.InAppMiuixHost.setModuleApkPath(info.sourceDir);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        String pkg = param.getPackageName();
        if (param.isFirstPackage()) {
            dev.wristkit.wristlive.ScopeSelfCheck.install(pkg);
        }
        if (CalendarAlarmBridge.CALENDAR.equals(pkg) && param.isFirstPackage()
                && CalendarAlarmBridge.CALENDAR.equals(processName)
                && PlatformProfile.supportsAlarmLinkage()) {
            try {
                CalendarAlarmBridge.installCalendar(this, param.getClassLoader());
            } catch (ReflectiveOperationException | RuntimeException error) {
                // 日历混淆类随版本变动，挂不上是预期降级；主通道 CALENDAR_RECEIVER_READY
                // 仍在工作，不再天天标红，但把异常明细留在日志里。
                LinkageDiagnostics.detail("CALENDAR_HOOK_DEGRADED",
                        String.valueOf(error.getClass().getSimpleName()));
                Log.w(TAG, "Xiaomi Calendar version is unsupported", error);
            }
            return;
        }
        if (DetailTrimModule.HOST.equals(pkg) || "com.miui.notification".equals(pkg)) {
            if (wristLive == null) {
                wristLive = new dev.wristkit.wristlive.WristLiveBridge();
                wristLive.attachFramework(this, () -> {});
                if (loadedParam != null) wristLive.onModuleLoaded(loadedParam);
            }
            wristLive.onPackageReady(param);
        }
        if (DetailTrimModule.HOST.equals(pkg) && PlatformProfile.supportsDndLinkage()) {
            if (dndSync == null) {
                dndSync = new dev.wristkit.wristlive.DndSyncBridge();
                dndSync.attachFramework(this, () -> {});
                if (loadedParam != null) dndSync.onModuleLoaded(loadedParam);
            }
            dndSync.onPackageReady(param);
        }
        if (DetailTrimModule.HOST.equals(pkg) && PHONE_SERVICE.equals(processName)
                && param.isFirstPackage() && PlatformProfile.isSupported()
                && !linkExtrasStarted) {
            linkExtrasStarted = true;
            startLinkExtras(param);
        }
        if (DetailTrimModule.HOST.equals(pkg) && param.isFirstPackage()) {
            dev.wristkit.wristlive.RotationGuard.install(this, param.getClassLoader());
            dev.wristkit.purge.PurgeBridge.install(this, null, param.getClassLoader(), processName);
            if (DetailTrimModule.HOST.equals(processName)) startNativeEngine(param);
            if (!PHONE_SERVICE.equals(processName)) return;
            if (!PlatformProfile.supportsAlarmLinkage()) return;
            if (isWatchLinkEnabled()) {
                startWatchLink(param);
            } else {
                LinkageDiagnostics.mark("CLOCK_DISABLED");
                Log.i(TAG, "WatchLink disabled by user config");
            }
            return;
        }
        if (PlatformProfile.supportsAlarmLinkage()
                && PlatformProfile.isSystemClockPackage(pkg) && param.isFirstPackage()) {
            startWatchLink(param);
        }
    }

    private void startNativeEngine(XposedModuleInterface.PackageReadyParam param) {
        try {
            DiagLogger.markFramework("LSPosed / libxposed API " + getApiVersion() + " (" + getFrameworkName() + " " + getFrameworkVersion() + ")");
            if (nativeEngine == null) {
                nativeEngine = new DetailTrimModule();
                nativeEngine.attachFramework(this, () -> {});
                if (loadedParam != null) nativeEngine.onModuleLoaded(loadedParam);
            }
            nativeEngine.onPackageReady(param);
        } catch (Throwable t) {
            DiagLogger.warn("Native trim engine start failed", t);
            Log.e(TAG, "Native trim engine start failed", t);
        }
    }

    private void startWatchLink(XposedModuleInterface.PackageReadyParam param) {
        try {
            if (watchLinkModule == null) {
                watchLinkModule = new bridge.watchlink.hyperos.Module();
                watchLinkModule.attachFramework(this, () -> {});
                if (loadedParam != null) watchLinkModule.onModuleLoaded(loadedParam);
                if (PHONE_SERVICE.equals(processName)) {
                    try {
                        CalendarAlarmBridge.installWatchLink(this, bridge.watchlink.hyperos.Module.class.getClassLoader());
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        LinkageDiagnostics.failure("CALENDAR_RECEIVER_FAILED", error);
                        Log.w(TAG, "WatchLink calendar adapter unavailable", error);
                    }
                }
            }
            if (watchLinkModule != null) {
                watchLinkModule.onPackageReady(param);
                Log.i(TAG, "WatchLink engine dispatched for " + param.getPackageName());
            }
        } catch (Throwable t) {
            LinkageDiagnostics.failure("CLOCK_ENGINE_FAILED", t);
            Log.e(TAG, "WatchLink engine start failed", t);
        }
    }

    private void startLinkExtras(XposedModuleInterface.PackageReadyParam param) {
        ClassLoader loader = param.getClassLoader();
        try {
            dev.wristkit.wristlink.WatchStatusBridge.install(this, loader);
        } catch (RuntimeException | LinkageError error) {
            LinkageDiagnostics.failure("WATCH_STATUS_INSTALL_FAILED", error);
            Log.w(TAG, "Watch status bridge unavailable", error);
        }
        try {
            hook(android.app.Application.class.getDeclaredMethod("onCreate"))
                    .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        android.app.Application app = (android.app.Application) chain.getThisObject();
                        try {
                            dev.wristkit.wristlink.WatchStatusBridge.get().onContext(app);
                            dev.wristkit.wristlink.BatteryAlertBridge.get().onContext(this, app, loader);
                            dev.wristkit.wristlink.SleepLinkBridge.get().install(this, app, loader);
                        } catch (RuntimeException | LinkageError error) {
                            LinkageDiagnostics.failure("LINK_EXTRAS_START_FAILED", error);
                            Log.w(TAG, "Link extras could not start", error);
                        }
                        return result;
                    });
            Log.i(TAG, "Link extras hooks registered in " + processName);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            LinkageDiagnostics.failure("LINK_EXTRAS_HOOK_FAILED", error);
            Log.w(TAG, "Could not hook Application.onCreate for link extras", error);
        }
    }

    private boolean isWatchLinkEnabled() {
        try {
            File cfg = new File("/data/user/" + (android.os.Process.myUid() / 100000) + "/com.huawei.health/no_backup/huawei_trim/config.json");
            if (!cfg.isFile()) {
                cfg = new File("/data/data/com.huawei.health/no_backup/huawei_trim/config.json");
            }
            if (!cfg.isFile() || cfg.length() > 131072) return true;
            JSONObject doc = new JSONObject(new String(
                    Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8));
            JSONObject layout = doc.optJSONObject("layout");
            return layout == null || layout.optBoolean("watchlink.enabled", true);
        } catch (Throwable ignored) {
            return true;
        }
    }
}
