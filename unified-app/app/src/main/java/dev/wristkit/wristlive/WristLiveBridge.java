package dev.wristkit.wristlive;

import dev.wristkit.LinkageDiagnostics;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.lang.reflect.Method;

import dev.wristkit.DiagLogger;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public final class WristLiveBridge extends XposedModule {
    private static final String HOST = "com.huawei.health";
    private static final String TAG = "FitWristLive";
    public static final String ACTION_DND_APPLY = "dev.wristkit.DND_APPLY";
    public static final String EXTRA_DND_FILTER = "filter";
    private String process = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private ContentObserver settingsObserver;
    private BroadcastReceiver configReceiver;
    private BroadcastReceiver dndApplyReceiver;
    private NotificationListenerService currentListener;
    private final Runnable replay = () -> replayNotifications();
    private XiaomiLiveRelay relay;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam params) {
        process = params.getProcessName() != null ? params.getProcessName() : "";
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam params) {
        if (!params.isFirstPackage() || Build.VERSION.SDK_INT < 33) return;
        try {
            ClassLoader loader = params.getClassLoader();
            if ("com.miui.notification".equals(params.getPackageName())
                    && "com.miui.notification".equals(process)) {
                new XiaomiCatalog(this, loader);
                return;
            }
            if (!HOST.equals(params.getPackageName())) return;
            if ((HOST + ":DaemonService").equals(process)) {
                installDaemonRelay(loader);
            }
        } catch (Throwable error) {
            LinkageDiagnostics.failure("LIVE_HOOK_FAILED", error);
            Log.w(TAG, "Host live-window interface unavailable", error);
            DiagLogger.warn("WristLiveBridge init failed in " + process, error);
        }
    }

    private void installDaemonRelay(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> listener = Class.forName("com.huawei.bone.ui.setting.NotificationPushListener", false, loader);
        Class<?> handler = Class.forName("crt", false, loader);
        Object liveHandler = handler.getDeclaredConstructor().newInstance();
        Method forward = handler.getDeclaredMethod("b", StatusBarNotification.class);
        relay = new XiaomiLiveRelay(liveHandler, forward);

        Method connected = listener.getDeclaredMethod("onListenerConnected");
        hook(connected).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object result = chain.proceed();
                    detachListener();
                    currentListener = (NotificationListenerService) chain.getThisObject();
                    LinkageDiagnostics.mark("LIVE_LISTENER_CONNECTED");
                    dev.wristkit.wristlink.KeepAliveBridge.install(currentListener);
                    settingsObserver = new ContentObserver(main) {
                        @Override public void onChange(boolean selfChange) {
                            if (currentListener == null) return;
                            main.removeCallbacks(replay);
                            main.post(replay);
                        }
                    };
                    try {
                        currentListener.getContentResolver().registerContentObserver(
                                SourceSettings.LINKAGE_URI, false, settingsObserver);
                    } catch (RuntimeException error) {
                        settingsObserver = null;
                        LinkageDiagnostics.mark("LIVE_CONFIG_OBSERVER_UNAVAILABLE");
                        Log.w(TAG, "Could not observe linkage config URI", error);
                    }
                    configReceiver = new BroadcastReceiver() {
                        @Override public void onReceive(Context context, Intent intent) {
                            if (intent == null) return;
                            Bundle config = intent.getBundleExtra(SourceSettings.EXTRA_CONFIG);
                            if (config == null) config = intent.getExtras();
                            if (config == null || config.isEmpty()) return;
                            SourceSettings.notePushedConfig(context, config);
                            XiaomiLiveRelay.applyPushed(config);
                            LinkageDiagnostics.mark("LIVE_CONFIG_PUSHED");
                            Log.i(TAG, "Config pushed, enabled=" + config.get("enabledPackages"));
                            main.removeCallbacks(replay);
                            main.post(replay);
                        }
                    };
                    try {
                        IntentFilter pushFilter = new IntentFilter(SourceSettings.ACTION_PUSH_CONFIG);
                        currentListener.registerReceiver(configReceiver,
                                pushFilter,
                                Context.RECEIVER_EXPORTED);
                        dndApplyReceiver = new BroadcastReceiver() {
                            @Override public void onReceive(Context context, Intent intent) {
                                if (intent != null && ACTION_DND_APPLY.equals(intent.getAction())) {
                                    applyDndFromBridge(intent);
                                }
                            }
                        };
                        currentListener.registerReceiver(dndApplyReceiver,
                                new IntentFilter(ACTION_DND_APPLY),
                                Context.RECEIVER_NOT_EXPORTED);
                    } catch (RuntimeException error) {
                        Log.w(TAG, "Could not register config receiver", error);
                    }
                    main.postDelayed(replay, 7_000L);
                    return result;
                });

        int postedHooks = 0;
        for (Method method : listener.getDeclaredMethods()) {
            String name = method.getName();
            Class<?>[] types = method.getParameterTypes();
            boolean posted = "onNotificationPosted".equals(name)
                    && types.length >= 1 && types[0] == StatusBarNotification.class;
            boolean removed = "onNotificationRemoved".equals(name)
                    && types.length >= 1 && types[0] == StatusBarNotification.class;
            if (!posted && !removed) continue;
            Log.i(TAG, "hook " + name + "(" + types.length + " args)");
            if (posted) postedHooks++;
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        StatusBarNotification notification = (StatusBarNotification) chain.getArg(0);
                        if (notification == null) return chain.proceed();
                        NotificationListenerService service =
                                (NotificationListenerService) chain.getThisObject();
                        if (posted) {
                            if (relay.post(service, notification)) return null;
                        } else if (relay.remove(notification)) {
                            return null;
                        }
                        return chain.proceed();
                    });
        }
        if (postedHooks == 0) {
            LinkageDiagnostics.mark("LIVE_HOOK_MISSING");
            Log.w(TAG, "No onNotificationPosted overload found on NotificationPushListener");
        }
        for (String method : new String[]{"onListenerDisconnected", "onDestroy"}) {
            hook(listener.getDeclaredMethod(method)).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (chain.getThisObject() == currentListener) detachListener();
                        return chain.proceed();
                    });
        }
        LinkageDiagnostics.mark("LIVE_READY");
        Log.i(TAG, "Notification bridge listening for live-window sources");

    }

    private void applyDndFromBridge(Intent intent) {
        NotificationListenerService listener = currentListener;
        if (listener == null) return;
        int filter = intent.getIntExtra(EXTRA_DND_FILTER, 0);
        if (filter != NotificationManager.INTERRUPTION_FILTER_PRIORITY
                && filter != NotificationManager.INTERRUPTION_FILTER_ALL) return;
        Thread worker = new Thread(() -> {
            try {
                listener.requestInterruptionFilter(filter);
                LinkageDiagnostics.mark("DND_LISTENER_APPLIED");
                Log.i(TAG, "DND applied via listener filter=" + filter);
            } catch (RuntimeException error) {
                LinkageDiagnostics.failure("DND_LISTENER_APPLY_FAILED", error);
                Log.w(TAG, "Listener DND apply failed", error);
            }
        }, "wristkit-dnd-apply");
        worker.setDaemon(true);
        worker.start();
    }

    private void replayNotifications() {
        NotificationListenerService service = currentListener;
        if (service == null) return;
        try {
            StatusBarNotification[] items = service.getActiveNotifications();
            if (items == null) return;
            for (StatusBarNotification notification : items) {
                try {
                    relay.post(service, notification);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    Log.w(TAG, "Could not replay live window", error);
                }
            }
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("LIVE_NOTIFICATION_READ_FAILED", error);
            Log.w(TAG, "Could not read active notifications", error);
        }
    }

    private void detachListener() {
        main.removeCallbacks(replay);
        if (currentListener != null && settingsObserver != null) {
            currentListener.getContentResolver().unregisterContentObserver(settingsObserver);
        }
        if (currentListener != null && configReceiver != null) {
            try {
                currentListener.unregisterReceiver(configReceiver);
            } catch (RuntimeException ignored) {
            }
        }
        if (currentListener != null && dndApplyReceiver != null) {
            try {
                currentListener.unregisterReceiver(dndApplyReceiver);
            } catch (RuntimeException ignored) {
            }
        }
        currentListener = null;
        settingsObserver = null;
        configReceiver = null;
        dndApplyReceiver = null;
        if (relay != null) relay.finishAll();
    }
}
