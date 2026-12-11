package dev.wristkit.wristlive;

import android.content.ContentResolver;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import dev.wristkit.LinkageDiagnostics;
import io.github.libxposed.api.XposedInterface;

/**
 * 禁止宿主改动系统的自动旋转设置（方向锁定）。
 * 用户确认「重启运动健康后方向锁定被关」——宿主自身在启动路径上有写
 * ACCELEROMETER_ROTATION 的行为，这里在公开 API 锚点直接拦截。
 */
public final class RotationGuard {
    private static final String KEY = "accelerometer_rotation";

    private RotationGuard() {}

    public static void install(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> system = Class.forName("android.provider.Settings$System", false, loader);
            int hooked = 0;
            for (String name : new String[]{"putInt", "putIntForUser"}) {
                for (Method method : system.getDeclaredMethods()) {
                    if (!method.getName().equals(name) || !Modifier.isStatic(method.getModifiers())) continue;
                    Class<?>[] params = method.getParameterTypes();
                    if (params.length < 3 || params[0] != ContentResolver.class
                            || params[1] != String.class) continue;
                    int valueIndex = -1;
                    for (int i = 2; i < params.length; i++) {
                        if (params[i] == int.class) { valueIndex = i; break; }
                    }
                    if (valueIndex < 0) continue;
                    final int index = valueIndex;
                    framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object[] args = chain.getArgs().toArray();
                                if (KEY.equals(args[1])) {
                                    LinkageDiagnostics.mark("ROTATE_WRITE_BLOCKED");
                                    return false;
                                }
                                return chain.proceed();
                            });
                    hooked++;
                }
            }
            LinkageDiagnostics.mark(hooked > 0 ? "ROTATE_GUARD_READY" : "ROTATE_GUARD_EMPTY");
        } catch (Throwable error) {
            LinkageDiagnostics.failure("ROTATE_GUARD_FAILED", error);
        }
    }
}
