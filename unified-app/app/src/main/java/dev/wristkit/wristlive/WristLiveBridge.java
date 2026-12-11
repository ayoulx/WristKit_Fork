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

/**
 * 手表实况窗桥：挂在华为运动健康 {@code com.huawei.health:DaemonService} 的通知监听上，
 * 把手机侧的实况活动翻译成华为实况窗。
 *
 * <p>来源侧与品牌无关：
 * <ul>
 *   <li>小米：额外 hook {@code com.miui.notification} 采集超级岛来源名单；</li>
 *   <li>ColorOS：无来源目录，靠流体云标记 {@code op_fluid_*} 或用户勾选的来源识别，
 *       详见 {@link XiaomiLiveRelay#post}（类名沿用历史命名，现同时服务两个平台）。</li>
 * </ul>
 *
 * <p>链路只有一条：把组好的实况包交给宿主内部的 {@code crt.b(StatusBarNotification)}，
 * 由宿主自己下发到手表。不要在这里放行普通通知的原生推表——那会把实况窗退化成
 * 通知推送，不是本模块要的东西。
 */
public final class WristLiveBridge extends XposedModule {
    private static final String HOST = "com.huawei.health";
    private static final String TAG = "FitWristLive";
    /** 勿扰应用请求：DndSyncBridge（:PhoneService）→ 本监听服务（:DaemonService）执行。 */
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
                    // :DaemonService 守护 :PhoneService（宿主保活）。
                    dev.wristkit.wristlink.KeepAliveBridge.install(currentListener);
                    settingsObserver = new ContentObserver(main) {
                        @Override public void onChange(boolean selfChange) {
                            if (currentListener == null) return;
                            main.removeCallbacks(replay);
                            main.post(replay);
                        }
                    };
                    // 宿主受包可见性限制时这里会抛 SecurityException（Failed to find provider），
                    // 不能让它把后面的配置接收器注册一并炸掉——配置广播才是主通道。
                    try {
                        currentListener.getContentResolver().registerContentObserver(
                                SourceSettings.LINKAGE_URI, false, settingsObserver);
                    } catch (RuntimeException error) {
                        settingsObserver = null;
                        LinkageDiagnostics.mark("LIVE_CONFIG_OBSERVER_UNAVAILABLE");
                        Log.w(TAG, "Could not observe linkage config URI", error);
                    }
                    // 界面侧广播推送配置（Provider 不可达时的主通道），
                    // 这里动态注册接收器把它收进进程内缓存。
                    configReceiver = new BroadcastReceiver() {
                        @Override public void onReceive(Context context, Intent intent) {
                            if (intent == null) return;
                            Bundle config = intent.getBundleExtra(SourceSettings.EXTRA_CONFIG);
                            // 扁平 extras 用于 adb 手工下发与调试，字段名与整包一致。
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
                        // 勿扰应用请求是宿主内部广播（:PhoneService → :DaemonService），
                        // 只允许同包送达——否则任何应用都能广播它来翻手机勿扰。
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
                    // The notification listener can bind before the paired-device service.
                    main.postDelayed(replay, 7_000L);
                    return result;
                });

        // 华为健康可能只覆写带 RankingMap 的重载，也可能两个都覆写。
        // 逐个列出来并全部挂钩，避免只挂单参版本时回调根本不经过我们。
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
                            // 实况来源被成功转成实况窗后吞掉这次回调，避免手表上
                            // 同时出现“实况卡 + 普通通知”两条。其余通知原样放行，
                            // 由宿主自己按它的规则处理，我们不介入。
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

        // ColorOS 流体云接收链已随 OPPO 系适配一并移除（小米侧走焦点通知）。
    }

    /**
     * 执行勿扰应用请求。
     *
     * <p>用 {@link NotificationListenerService#requestInterruptionFilter}——监听器
     * 通道不需要「勿扰控制」授权（HyperWatchLink 验证过的路径），宿主侧
     * {@code setInterruptionFilter} 在没有授权时会抛 SecurityException。
     */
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
        // 不依赖 hostLinkageEnabled：ColorOS 的包可见性会让宿主完全拿不到配置
        // Provider，若在这里提前返回，重放永远不会发生。逐条交给 relay 判定，
        // 它会依次尝试广播配置、Provider、进程内缓存。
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
                // 未注册成功时注销会抛 IllegalArgumentException，忽略。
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
