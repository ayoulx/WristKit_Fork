package dev.wristkit;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.libxposed.api.XposedInterface;

final class HmsLiteLoginGuard {
    private static final String COMMON_UTIL_CLASS = "health.compact.a.CommonUtil";
    private static final String IS_HMS_LITE_METHOD_1700010330 = "ab";
    private static final String HMS_LITE_PREFS = "hmslite";
    private static final String HMS_LITE_KEY = "use-status";

    private static volatile boolean installed;

    private HmsLiteLoginGuard() {}

    static synchronized void install(XposedInterface framework, Application app,
                                     ClassLoader loader, long hostVersion) {
        if (installed) return;
        installed = true;

        if (!isPatchedHost(app)) {
            Log.i(DetailTrimModule.TAG, "official host detected, skipping HmsLiteLoginGuard");
            return;
        }

        boolean spEnabled = enableHmsLitePreference(app);
        boolean hooked = hookIsHmsLiteEnable(framework, loader, hostVersion);
        DiagLogger.logAndRecord("HMS Lite 登录回退已启用（sp=" + spEnabled + ", hook=" + hooked + "）");
    }

    private static boolean isPatchedHost(Application app) {
        String resourcePath = null;
        String sourceDir = null;
        try {
            resourcePath = app.getPackageResourcePath();
        } catch (Throwable ignored) {
        }
        try {
            if (app.getApplicationInfo() != null) {
                sourceDir = app.getApplicationInfo().sourceDir;
            }
        } catch (Throwable ignored) {
        }
        return containsPatchMarker(resourcePath) || containsPatchMarker(sourceDir);
    }

    private static boolean containsPatchMarker(String path) {
        if (path == null) return false;
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("lspatch") || lower.contains("npatch");
    }

    private static boolean enableHmsLitePreference(Application app) {
        try {
            SharedPreferences sp = app.getSharedPreferences(HMS_LITE_PREFS, Context.MODE_PRIVATE);
            if (!sp.getBoolean(HMS_LITE_KEY, false)) {
                sp.edit().putBoolean(HMS_LITE_KEY, true).apply();
            }
            Log.i(DetailTrimModule.TAG, "hmslite use-status preference enabled");
            return true;
        } catch (Throwable t) {
            DiagLogger.warn("写入 hmslite 偏好失败", t);
            return false;
        }
    }

    private static boolean hookIsHmsLiteEnable(XposedInterface framework, ClassLoader loader,
                                               long hostVersion) {
        if (hostVersion != DetailTrimModule.VERIFIED_HOST_VERSION) {
            DiagLogger.logAndRecord("宿主版本 " + hostVersion
                    + " 非已验证版本，仅通过 hmslite 偏好启用网页登录");
            return false;
        }
        try {
            Class<?> commonUtil = Class.forName(COMMON_UTIL_CLASS, false, loader);
            Method target = commonUtil.getDeclaredMethod(IS_HMS_LITE_METHOD_1700010330, Context.class);
            if (!Modifier.isStatic(target.getModifiers())
                    || (target.getReturnType() != boolean.class && target.getReturnType() != Boolean.class)) {
                DiagLogger.warn("CommonUtil.ab 签名不符，跳过 hook", null);
                return false;
            }
            framework.hook(target)
                    .setId("healthdetails:login:hmslite")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> Boolean.TRUE);
            Log.i(DetailTrimModule.TAG, "hmslite switch hooked: CommonUtil." + target.getName());
            return true;
        } catch (Throwable t) {
            DiagLogger.warn("CommonUtil.ab 挂载失败", t);
            return false;
        }
    }
}
