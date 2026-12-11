package dev.wristkit.wristlink;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import dev.wristkit.LinkageDiagnostics;
import dev.wristkit.wristlive.SourceSettings;
import io.github.libxposed.api.XposedInterface;

/**
 * 入睡联动（移植自 HyperWatchLink {@code HealthSleepDndBridge} / {@code SleepDndCoordinator}）。
 *
 * <p>挂载点是华为健康的 {@code BtProxySleepStatusManager.dealDeviceSleepAction(String, int)}：
 * {@code action == 16} 手表判定入睡、{@code action == 4} 判定醒来。契约按结构校验
 * （持有 {@code BtProxySleepCallback} 字段 + 唯一 {@code void(String,int)} 公开实例方法），
 * 类名只作首选锚点，不匹配就整体降级，不硬猜混淆名。</p>
 *
 * <ul>
 *   <li>入睡 → 开勿扰（可选）：手机勿扰未开时切到优先打扰模式。</li>
 *   <li>醒来 → 关勿扰（可选）：仅当当前勿扰是本桥打开的或仍处于开启时关闭，
 *       用户手动开的勿扰不抢（记 SKIP_NOT_OWNED 语义）。</li>
 *   <li>入睡 → 暂停媒体（可选）：发媒体暂停键，30 秒冷却，通话中不打断。</li>
 * </ul>
 */
public final class SleepLinkBridge {
    static final String TAG = "FitSleepLink";
    private static final String SLEEP_MGR_CLASS =
            "com.huawei.hwdevice.phoneprocess.mgr.btproxy.BtProxySleepStatusManager";
    private static final String SLEEP_CALLBACK_CLASS =
            "com.huawei.hwdevice.phoneprocess.mgr.btproxy.callback.BtProxySleepCallback";
    static final int ACTION_WAKE_UP = 4;
    static final int ACTION_FALL_ASLEEP = 16;
    private static final long MEDIA_PAUSE_COOLDOWN_MS = 30_000L;

    private static final SleepLinkBridge INSTANCE = new SleepLinkBridge();

    private Context app;
    private boolean hookReady;
    private boolean dndOwnedByUs;
    private long lastMediaPauseElapsed;

    private SleepLinkBridge() {}

    public static SleepLinkBridge get() {
        return INSTANCE;
    }

    public boolean isHookReady() {
        return hookReady;
    }

    /** 由 {@code UnifiedModule} 在 :PhoneService 调用。 */
    public void install(XposedInterface framework, Context context, ClassLoader loader) {
        if (hookReady || context == null) return;
        app = context.getApplicationContext();
        try {
            Class<?> callback = resolveSleepCallback(loader, app);
            if (callback == null) {
                LinkageDiagnostics.mark("SLEEP_HOOK_UNAVAILABLE");
                Log.w(TAG, "Sleep callback class not found");
                return;
            }
            Class<?> sleepMgr = resolveSleepManager(loader, callback, app);
            if (sleepMgr == null) {
                LinkageDiagnostics.mark("SLEEP_HOOK_UNAVAILABLE");
                Log.w(TAG, "Sleep status manager contract not found");
                return;
            }
            Method dealAction = uniqueSleepActionMethod(sleepMgr);
            if (dealAction == null) {
                LinkageDiagnostics.mark("SLEEP_HOOK_UNAVAILABLE");
                return;
            }
            framework.hook(dealAction).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        Object raw = chain.getArg(1);
                        if (raw instanceof Integer action
                                && (action == ACTION_FALL_ASLEEP || action == ACTION_WAKE_UP)) {
                            int code = action;
                            new Thread(() -> onSleepAction(code), "wristkit-sleep").start();
                        }
                        return result;
                    });
            hookReady = true;
            LinkageDiagnostics.mark("SLEEP_HOOK_READY");
            Log.i(TAG, "Sleep linkage hook ready on " + sleepMgr.getName());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            LinkageDiagnostics.failure("SLEEP_HOOK_FAILED", error);
            Log.w(TAG, "Could not install sleep linkage hook", error);
        }
    }

    private static Class<?> resolveSleepCallback(ClassLoader loader, Context context) {
        // 快路径：文档实测的回调接口名。
        try {
            return Class.forName(SLEEP_CALLBACK_CLASS, false, loader);
        } catch (ClassNotFoundException ignored) {
        }
        // 退化路径 1：btproxy 包下按契约找；退化路径 2：全 dex 里名字带 sleep 的类。
        // 无论成败都把计数拓印进日志——之前这里静默返回 null，诊断上只能看到
        // 「不可用」，看不出扫到了什么。
        List<String> all = DexClassScanner.listClassNames(context);
        List<String> btproxy = DexClassScanner.filter(all, "btproxy");
        List<String> sleepish = DexClassScanner.filter(all, "sleep");
        LinkageDiagnostics.detail("SLEEP_SCAN", "all=" + all.size()
                + " btproxy=" + btproxy.size() + " sleepish=" + sleepish.size());
        List<String> pool = new ArrayList<>(btproxy);
        for (String name : sleepish) {
            if (!pool.contains(name)) pool.add(name);
        }
        int checked = 0;
        for (String name : pool) {
            if (++checked > 240) break;
            try {
                Class<?> candidate = Class.forName(name, false, loader);
                if (candidate.isInterface() && uniqueSleepActionMethod(candidate) != null) {
                    LinkageDiagnostics.detail("SLEEP_CALLBACK_FOUND", name);
                    Log.i(TAG, "Sleep callback resolved by contract: " + name);
                    return candidate;
                }
            } catch (Throwable ignored) {
            }
        }
        LinkageDiagnostics.detail("SLEEP_SCAN_DONE", "checked=" + checked + " none matched");
        return null;
    }

    private static Class<?> resolveSleepManager(ClassLoader loader, Class<?> callback, Context context)
            throws ReflectiveOperationException {
        // 快路径：文档实测的类名。
        try {
            Class<?> candidate = Class.forName(SLEEP_MGR_CLASS, false, loader);
            if (hasFieldOfType(candidate, callback)) return candidate;
        } catch (ClassNotFoundException ignored) {
        }
        // 按契约扫 DEX（HyperWatchLink 的做法）：「持有回调字段 + 唯一 void(String,int)
        // 公开实例方法」。管理类可能被混淆成无意义名字，所以只按包过滤不按类名。
        List<String> candidates = DexClassScanner.filter(
                DexClassScanner.listClassNames(context), "btproxy");
        LinkageDiagnostics.detail("SLEEP_SCAN", "btproxy candidates=" + candidates.size()
                + " sample=" + String.join(",", candidates.subList(0, Math.min(6, candidates.size()))));
        for (String name : candidates) {
            try {
                Class<?> candidate = Class.forName(name, false, loader);
                if (candidate != callback && hasFieldOfType(candidate, callback)
                        && uniqueSleepActionMethod(candidate) != null) {
                    Log.i(TAG, "Sleep manager resolved by contract: " + name);
                    return candidate;
                }
            } catch (Throwable ignored) {
            }
        }
        Log.w(TAG, "No sleep manager among candidates " + candidates.size() + " btproxy classes");
        return null;
    }

    private static boolean hasFieldOfType(Class<?> owner, Class<?> fieldType) {
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType() == fieldType) return true;
        }
        return false;
    }

    private static Method uniqueSleepActionMethod(Class<?> cls) {
        Method found = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())
                    || m.isSynthetic()) continue;
            if (m.getReturnType() != void.class || m.getParameterCount() != 2) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p[0] == String.class && p[1] == int.class) {
                if (found != null) return null;
                found = m;
            }
        }
        return found;
    }

    private void onSleepAction(int action) {
        try {
            Bundle config = hostConfig();
            if (!config.getBoolean("linkage_enabled", true)) return;
            boolean sleepOn = config.getBoolean("sleep_dnd_on_sleep", false);
            boolean wakeOff = config.getBoolean("sleep_dnd_off_on_wake", false);
            boolean pauseMedia = config.getBoolean("sleep_pause_media", false);
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            boolean dndActive = nm != null && isDndActive(app, nm);

            if (action == ACTION_FALL_ASLEEP) {
                LinkageDiagnostics.mark("SLEEP_FALL_ASLEEP");
                if (sleepOn && !dndActive) {
                    applyDnd(nm, true);
                    dndOwnedByUs = true;
                    LinkageDiagnostics.mark("SLEEP_DND_ON");
                }
                if (pauseMedia) {
                    maybePauseMedia();
                }
            } else if (action == ACTION_WAKE_UP) {
                LinkageDiagnostics.mark("SLEEP_WAKE_UP");
                if (wakeOff && dndActive && dndOwnedByUs) {
                    applyDnd(nm, false);
                    dndOwnedByUs = false;
                    LinkageDiagnostics.mark("SLEEP_DND_OFF");
                }
            }
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("SLEEP_ACTION_FAILED", error);
            Log.w(TAG, "Could not apply sleep linkage action", error);
        }
    }

    private static boolean isDndActive(Context context, NotificationManager nm) {
        int zen = Settings.Global.getInt(context.getContentResolver(), "zen_mode", -1);
        if (zen >= 0) return zen != 0;
        int filter = nm.getCurrentInterruptionFilter();
        return filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                && filter != NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    private void applyDnd(NotificationManager nm, boolean on) {
        try {
            nm.setInterruptionFilter(on ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    : NotificationManager.INTERRUPTION_FILTER_ALL);
        } catch (RuntimeException error) {
            LinkageDiagnostics.mark("SLEEP_NO_POLICY_ACCESS");
            Log.w(TAG, "No notification policy access for sleep DND", error);
        }
    }

    /** 入睡暂停播放：发一次媒体暂停键，带冷却；通话 / 通话保持中不动。 */
    private void maybePauseMedia() {
        AudioManager am = app.getSystemService(AudioManager.class);
        if (am == null) return;
        int mode = am.getMode();
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            LinkageDiagnostics.mark("SLEEP_MEDIA_SKIP_IN_CALL");
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastMediaPauseElapsed > 0 && now - lastMediaPauseElapsed < MEDIA_PAUSE_COOLDOWN_MS) {
            return;
        }
        if (!am.isMusicActive()) return;
        long eventTime = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
        lastMediaPauseElapsed = now;
        LinkageDiagnostics.mark("SLEEP_MEDIA_PAUSED");
    }

    private Bundle hostConfig() {
        try {
            Bundle result = SourceSettings.callHost(app, "sleep_config", null, null);
            return result != null ? result : Bundle.EMPTY;
        } catch (RuntimeException error) {
            return Bundle.EMPTY;
        }
    }
}
