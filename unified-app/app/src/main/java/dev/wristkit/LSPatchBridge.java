package dev.wristkit;

import android.app.AppComponentFactory;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileNotFoundException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModuleInterface;

public final class LSPatchBridge implements IXposedHookZygoteInit, IXposedHookLoadPackage {
    private static volatile String modulePath = "";

    @Override
    public void initZygote(StartupParam startupParam) {
        if (startupParam != null && startupParam.modulePath != null) {
            modulePath = startupParam.modulePath;
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;
        if (!DetailTrimModule.HOST.equals(lpparam.packageName)) return;
        String proc = lpparam.processName != null ? lpparam.processName : lpparam.packageName;
        if (!DetailTrimModule.HOST.equals(proc)) return;

        try {
            DiagLogger.markFramework("LSPatch / XposedBridge Embedded");
            LegacyXposedAdapter adapter = new LegacyXposedAdapter(modulePath, lpparam.appInfo);
            DetailTrimModule trimModule = new DetailTrimModule();
            trimModule.attachFramework(adapter, () -> {});
            trimModule.onModuleLoaded(new XposedModuleInterface.ModuleLoadedParam() {
                @Override public boolean isSystemServer() { return false; }
                @Override public String getProcessName() { return proc; }
            });
            trimModule.onPackageReady(new XposedModuleInterface.PackageReadyParam() {
                @Override public ClassLoader getClassLoader() { return lpparam.classLoader; }
                @Override public AppComponentFactory getAppComponentFactory() { return null; }
                @Override public String getPackageName() { return lpparam.packageName; }
                @Override public ApplicationInfo getApplicationInfo() { return lpparam.appInfo; }
                @Override public boolean isFirstPackage() { return true; }
                @Override public ClassLoader getDefaultClassLoader() { return lpparam.classLoader; }
            });
            Log.i(DetailTrimModule.TAG, "LSPatch embedded bridge dispatched for " + lpparam.packageName);
        } catch (Throwable t) {
            Log.e(DetailTrimModule.TAG, "LSPatch bridge init failed", t);
        }
    }

    private static final class LegacyXposedAdapter implements XposedInterface {
        private final ApplicationInfo moduleAppInfo;

        LegacyXposedAdapter(String path, ApplicationInfo fallbackInfo) {
            ApplicationInfo info = new ApplicationInfo();
            if (fallbackInfo != null) {
                info.nativeLibraryDir = fallbackInfo.nativeLibraryDir;
            }
            info.sourceDir = path != null ? path : "";
            info.publicSourceDir = info.sourceDir;
            this.moduleAppInfo = info;
        }

        @Override public String getFrameworkName() { return "LSPatchBridge"; }
        @Override public String getFrameworkVersion() { return "1.0"; }
        @Override public long getFrameworkVersionCode() { return 100L; }
        @Override public long getFrameworkProperties() { return 0L; }

        @Override
        public HookBuilder hook(Executable origin) {
            return new LegacyHookBuilder(origin);
        }

        @Override
        public HookBuilder hookClassInitializer(Class<?> origin) {
            throw new UnsupportedOperationException("hookClassInitializer unsupported");
        }

        @Override
        public boolean deoptimize(Executable method) {
            return false;
        }

        @Override
        public Invoker<?, Method> getInvoker(Method method) {
            throw new UnsupportedOperationException("getInvoker unsupported");
        }

        @Override
        public <T> CtorInvoker<T> getInvoker(Constructor<T> constructor) {
            throw new UnsupportedOperationException("getInvoker unsupported");
        }

        @Override
        public void log(int priority, String tag, String msg) {
            Log.println(priority, tag != null ? tag : DetailTrimModule.TAG, msg);
        }

        @Override
        public void log(int priority, String tag, String msg, Throwable tr) {
            Log.println(priority, tag != null ? tag : DetailTrimModule.TAG,
                    msg + "\n" + Log.getStackTraceString(tr));
        }

        @Override
        public ApplicationInfo getModuleApplicationInfo() {
            return moduleAppInfo;
        }

        @Override
        public SharedPreferences getRemotePreferences(String group) {
            throw new UnsupportedOperationException("RemotePreferences unused");
        }

        @Override
        public String[] listRemoteFiles() {
            return new String[0];
        }

        @Override
        public ParcelFileDescriptor openRemoteFile(String name) throws FileNotFoundException {
            throw new FileNotFoundException(name);
        }
    }

    private static final class LegacyHookBuilder implements XposedInterface.HookBuilder {
        private final Executable executable;
        private int priority = XC_MethodHook.PRIORITY_DEFAULT;
        private XposedInterface.ExceptionMode exceptionMode = XposedInterface.ExceptionMode.DEFAULT;
        private String id = "";

        LegacyHookBuilder(Executable executable) {
            this.executable = executable;
        }

        @Override
        public XposedInterface.HookBuilder setPriority(int priority) {
            this.priority = priority;
            return this;
        }

        @Override
        public XposedInterface.HookBuilder setExceptionMode(XposedInterface.ExceptionMode mode) {
            if (mode != null) this.exceptionMode = mode;
            return this;
        }

        @Override
        public XposedInterface.HookBuilder setId(String id) {
            if (id != null) this.id = id;
            return this;
        }

        @Override
        public XposedInterface.HookHandle intercept(XposedInterface.Hooker hooker) {
            final Holder holder = new Holder(hooker);
            final XC_MethodHook.Unhook unhook = XposedBridge.hookMethod(executable, new XC_MethodReplacement(priority) {
                @Override
                protected Object replaceHookedMethod(MethodHookParam param) throws Throwable {
                    LegacyChain chain = new LegacyChain(executable, param);
                    try {
                        return holder.current.intercept(chain);
                    } catch (Throwable t) {
                        DiagLogger.warn("Protective fallback in " + executable, t);
                        if (exceptionMode == XposedInterface.ExceptionMode.PROTECTIVE && !chain.proceeded) {
                            Log.w(DetailTrimModule.TAG, "Protective fallback in hook " + executable, t);
                            return chain.proceed();
                        }
                        throw t;
                    }
                }
            });
            return new XposedInterface.HookHandle() {
                @Override public Executable getExecutable() { return executable; }
                @Override public void unhook() { if (unhook != null) unhook.unhook(); }
                @Override public String getId() { return id; }
                @Override
                public XposedInterface.HookHandle replaceHook(XposedInterface.Hooker next) {
                    holder.current = next;
                    return this;
                }
            };
        }

        private static final class Holder {
            volatile XposedInterface.Hooker current;
            Holder(XposedInterface.Hooker initial) { this.current = initial; }
        }
    }

    private static final class LegacyChain implements XposedInterface.Chain {
        private final Executable executable;
        private final XC_MethodHook.MethodHookParam param;
        private final Object[] safeArgs;
        boolean proceeded;

        LegacyChain(Executable executable, XC_MethodHook.MethodHookParam param) {
            this.executable = executable;
            this.param = param;
            this.safeArgs = param.args != null ? param.args : new Object[0];
        }

        @Override public Executable getExecutable() { return executable; }
        @Override public Object getThisObject() { return param.thisObject; }

        @Override
        public List<Object> getArgs() {
            return Collections.unmodifiableList(Arrays.asList(safeArgs));
        }

        @Override
        public Object getArg(int index) {
            return safeArgs[index];
        }

        @Override
        public Object proceed() throws Throwable {
            return proceedWith(param.thisObject, safeArgs);
        }

        @Override
        public Object proceed(Object[] args) throws Throwable {
            return proceedWith(param.thisObject, args);
        }

        @Override
        public Object proceedWith(Object thisObject) throws Throwable {
            return proceedWith(thisObject, safeArgs);
        }

        @Override
        public Object proceedWith(Object thisObject, Object[] args) throws Throwable {
            proceeded = true;
            try {
                return XposedBridge.invokeOriginalMethod(param.method, thisObject, args);
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getTargetException();
                throw cause != null ? cause : ite;
            }
        }
    }
}
