package dev.wristkit;

import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

final class HostSecurityGuard {
    private static final String CHECKER_CLASS =
            "com.huawei.hwcommonmodel.security.SecurityChecker";

    private static final Set<String> TAMPER_CALLERS = new LinkedHashSet<>();

    static {
        TAMPER_CALLERS.add("com.huawei.health.interactor.MainInteractors");
        TAMPER_CALLERS.add("com.huawei.ui.homehealth.device.DeviceFragment");
        TAMPER_CALLERS.add("com.huawei.ui.homehealth.device.NewDeviceFragment");
        TAMPER_CALLERS.add(
                "com.huawei.ui.main.stories.userprofile.activity.PersonalCenterFragment");
        TAMPER_CALLERS.add(CHECKER_CLASS);
    }

    private static volatile boolean installed;

    private HostSecurityGuard() {}

    static synchronized void install(XposedInterface framework, ClassLoader loader) {
        if (installed) return;
        installed = true;
        hookVerdicts(framework, loader);
        hookProcessExit(framework);
    }

    private static void hookVerdicts(XposedInterface framework, ClassLoader loader) {
        Class<?> checker;
        try {
            checker = Class.forName(CHECKER_CLASS, false, loader);
        } catch (Throwable t) {
            DiagLogger.warn("SecurityChecker 不存在，跳过自毁校验修复", t);
            return;
        }
        int hooked = 0;
        for (Method method : checker.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) continue;
            if (method.getParameterCount() != 0) continue;
            Class<?> returnType = method.getReturnType();
            if (returnType != boolean.class && returnType != Boolean.class) continue;
            try {
                framework.hook(method)
                        .setId("healthdetails:security:verdict")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> Boolean.FALSE);
                hooked++;
                Log.i(DetailTrimModule.TAG, "security verdict neutralised: " + method.getName());
            } catch (Throwable t) {
                DiagLogger.warn("判定方法挂载失败: " + method.getName(), t);
            }
        }
        DiagLogger.logAndRecord("SecurityChecker 自毁判定已接管（" + hooked + " 个方法）");
    }

    private static void hookProcessExit(XposedInterface framework) {
        hookExit(framework, System.class, "exit", int.class);
        hookExit(framework, Runtime.class, "exit", int.class);
        hookExit(framework, Runtime.class, "halt", int.class);
        hookExit(framework, android.os.Process.class, "killProcess", int.class);
    }

    private static void hookExit(XposedInterface framework, Class<?> owner, String name,
                                 Class<?>... params) {
        try {
            Method target = owner.getDeclaredMethod(name, params);
            framework.hook(target)
                    .setId("healthdetails:security:exit:" + owner.getSimpleName() + "." + name)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!invokedByTamperCheck()) return chain.proceed();
                        DiagLogger.logAndRecord("已拦截自毁式退出：" + owner.getSimpleName()
                                + "." + name + "(" + chain.getArg(0) + ")");
                        return null;
                    });
        } catch (Throwable t) {
            DiagLogger.warn("退出拦截挂载失败: " + owner.getSimpleName() + "." + name, t);
        }
    }

    private static boolean invokedByTamperCheck() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        int limit = Math.min(stack.length, 24);
        for (int i = 1; i < limit; i++) {
            String className = stack[i].getClassName();
            if (TAMPER_CALLERS.contains(className)) return true;
        }
        return false;
    }
}
