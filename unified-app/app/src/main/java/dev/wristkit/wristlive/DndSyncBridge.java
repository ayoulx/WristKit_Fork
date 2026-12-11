package dev.wristkit.wristlive;

import dev.wristkit.LinkageDiagnostics;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public final class DndSyncBridge extends XposedModule {
    private static final String HOST = "com.huawei.health";
    private static final String TAG = "FitDndSync";
    private static final String DEVICE = "com.huawei.health.devicemgr.business.entity.DeviceInfo";
    private static final String CAPABILITY = "com.huawei.health.devicemgr.business.entity.DeviceCapability";
    private static final String CALLBACK = "com.huawei.hwbasemgr.IBaseResponseCallback";
    private static final String STATUS_MANAGER =
            "com.huawei.hwdevice.phoneprocess.mgr.hwdevicestatusmgr.HwDeviceStatusPushManager";
    private static final int AVOID_DISTURB_COMMAND = 12;
    private static final int CAPABILITY_DISTURB_SYNC = 346;
    private static final byte[] WATCH_HOME = "com.huawei.watch.home".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WEAR_ENGINE = "com.huawei.wearengine".getBytes(StandardCharsets.US_ASCII);
    private static final int WATCH_DND_EVENT = 900100013;
    private static final long COMMAND_TIMEOUT = 6_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable readPhone = this::observePhone;
    private String process;
    private ClassLoader loader;
    private Context context;
    private boolean phoneDnd;
    private Object extraDisturbListener;
    private long phoneSyncRequest;
    private int requestObserverAttempts;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam params) {
        process = params.getProcessName();
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam params) {
        if (!params.isFirstPackage() || !HOST.equals(params.getPackageName())) return;
        loader = params.getClassLoader();
        try {
            if (HOST.equals(process)) {
                hook(Application.class.getDeclaredMethod("onCreate"))
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            startPhoneObserver((Application) chain.getThisObject());
                            return result;
                        });
            } else if ((HOST + ":PhoneService").equals(process)) {
                installWatchObservers();
                hook(Application.class.getDeclaredMethod("onCreate"))
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            startPhoneObserver((Application) chain.getThisObject());
                            return result;
                        });
            }
        } catch (Throwable error) {
            LinkageDiagnostics.failure("DND_HOOK_FAILED", error);
            Log.w(TAG, "Could not start DND bridge in " + process, error);
        }
    }

    /**
     * Suppresses non-priority notification and Live Window pushes to the watch while Xiaomi
     * system DND is active and Phone -> Watch DND linkage is enabled. Priority exceptions
     * permitted by the user's system DND rules (e.g. alarms, starred contacts, repeat callers)
     * continue to pass through via Ranking.matchesInterruptionFilter().
     */
    static boolean shouldSuppressForPhoneDnd(
            NotificationListenerService service, StatusBarNotification sbn) {
        if (service == null || sbn == null) return false;
        // 勿扰联动仅小米系提供；OPPO 系已整体移除，任何情况下都不拦截推送。
        if (!dev.wristkit.PlatformProfile.supportsDndLinkage()) return false;
        if (!SourceSettings.isPhoneDndActive(service)) return false;
        Bundle config = call(service, "dnd_config", null);
        if (!SourceSettings.sendsToWatch(config.getInt("mode"))) return false;
        // 用户显式指定的穿透应用优先于勿扰规则：家人消息这类提醒不该被静音吞掉。
        String[] passApps = config.getStringArray("passApps");
        if (passApps != null) {
            String packageName = sbn.getPackageName();
            for (String allowed : passApps) {
                if (packageName.equals(allowed)) {
                    Log.i(TAG, "DND pass-through push: " + packageName);
                    return false;
                }
            }
        }
        try {
            NotificationListenerService.RankingMap rankingMap = service.getCurrentRanking();
            if (rankingMap != null) {
                NotificationListenerService.Ranking ranking = new NotificationListenerService.Ranking();
                if (rankingMap.getRanking(sbn.getKey(), ranking)) {
                    if (ranking.matchesInterruptionFilter()) return false;
                    Log.i(TAG, "Suppressed watch push during phone DND: " + sbn.getPackageName());
                    return true;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not evaluate notification DND ranking", error);
        }
        Notification notification = sbn.getNotification();
        if (notification != null && Notification.CATEGORY_ALARM.equals(notification.category)) {
            return false;
        }
        Log.i(TAG, "Suppressed watch push during phone DND: " + sbn.getPackageName());
        return true;
    }

    private boolean isPhoneServiceProcess() {
        return (HOST + ":PhoneService").equals(process);
    }

    private void startPhoneObserver(Context app) {
        if (context != null) return;
        context = app.getApplicationContext();
        phoneDnd = SourceSettings.isPhoneDndActive(context);
        context.getContentResolver().registerContentObserver(Settings.Global.getUriFor("zen_mode"),
                false, new ContentObserver(handler) {
                    @Override public void onChange(boolean selfChange) {
                        handler.removeCallbacks(readPhone);
                        handler.postDelayed(readPhone, 180);
                    }
                });
        // 界面广播配置快照：Provider 不可达时 callHost 的兜底数据源。
        try {
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context receiverContext, Intent intent) {
                    if (intent == null) return;
                    Bundle config = intent.getBundleExtra(SourceSettings.EXTRA_CONFIG);
                    if (config == null) config = intent.getExtras();
                    if (config != null && !config.isEmpty()) SourceSettings.notePushedConfig(receiverContext, config);
                }
            }, new IntentFilter(SourceSettings.ACTION_PUSH_CONFIG), Context.RECEIVER_EXPORTED);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not register config push receiver", error);
        }
        registerSyncRequestObserver();
        Log.i(TAG, "Phone DND observer ready in " + process);
    }

    private void registerSyncRequestObserver() {
        Bundle config = call(context, "dnd_config", null);
        if (!config.containsKey("request")) {
            if (++requestObserverAttempts <= 10) handler.postDelayed(this::registerSyncRequestObserver, 2_000);
            return;
        }
        phoneSyncRequest = config.getLong("request");
        try {
            context.getContentResolver().registerContentObserver(SourceSettings.DND_REQUEST_URI,
                    false, new ContentObserver(handler) {
                        @Override public void onChange(boolean selfChange) {
                            long request = call(context, "dnd_config", null).getLong("request");
                            if (request == phoneSyncRequest) return;
                            phoneSyncRequest = request;
                            enqueuePhone(SourceSettings.isPhoneDndActive(context));
                        }
                    });
        } catch (RuntimeException error) {
            // Provider 可见性受限时手动同步观察器挂不上；勿扰主链路不受影响。
            LinkageDiagnostics.mark("DND_REQUEST_OBSERVER_UNAVAILABLE");
            Log.w(TAG, "Could not observe manual DND sync requests", error);
            return;
        }
        Log.i(TAG, "Manual DND sync observer ready in " + process);
    }

    private void observePhone() {
        boolean current = SourceSettings.isPhoneDndActive(context);
        if (current == phoneDnd) return;
        phoneDnd = current;
        if (!call(context, "phone_changed", flag(current)).getBoolean("echo")) {
            enqueuePhone(current);
        }
    }

    private void enqueuePhone(boolean state) {
        // 手机→手表方向不再有原生通道（华为未预留接口，界面已禁用该方向）；
        // 替代方案是「勿扰时手表静默收通知」（installSilentPushHook），与写表无关。
    }

            /**
     * 构造勿扰状态样例并寻找宿主的发送入口下发。
     *
     * <p>该通道实测是 JSON 载荷（手表上报 {@code {"disturbStatus":0/1}}），
     * 先按 JSON 命令样例发，再试二进制 TLV 镜像。发送入口按签名特征找，
     * 排除接收形状（onDataReceived 一族——上一轮就是误调了它，本地空转）。</p>
     */
        /** 类的公开实例方法面（名字+参数个数），压缩成一行供日志拓印。 */
        /** watchHomeDndState 的镜像布局：magic|0x0504|event|0x06010207|0x0301|len=1|state|0x0808。 */
        /** 构造 erp 样例对象：优先 (String,int,byte[]) 构造器，退回无参 + setter。 */
                /** 在目标对象上找发送形态的实例方法并调用；排除接收一族。 */
                private Object deviceCapability(String id) {
        try {
            Object cap = type("err").getMethod("b", String.class).invoke(null, id);
            if (cap != null) return cap;
        } catch (ReflectiveOperationException ignored) { }
        try {
            Object cyl = type("cyl").getMethod("c").invoke(null);
            return cyl.getClass().getMethod("c", String.class).invoke(cyl, id);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

                private void unregister(Object manager, Class<?> callback, Object proxy) {
        try {
            manager.getClass().getMethod("b", int.class, callback).invoke(manager, AVOID_DISTURB_COMMAND, proxy);
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not release watch DND callback", error);
        }
    }

        private void status(String state) {
        call(context, "dnd_status", state);
        Log.i(TAG, state);
    }

    private void installWatchObservers() throws ReflectiveOperationException {
        Class<?> statusManager = type(STATUS_MANAGER);
        Method parse = statusManager.getDeclaredMethod("d", type(DEVICE), String.class);
        hook(parse).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object device = chain.getArg(0);
                    String json = (String) chain.getArg(1);
                    handler.post(() -> inspectWatchReport(device, json, "doNotDisturbMode", "dDMd"));
                    return chain.proceed();
                });
        try {
            Class<?> disturb = type("nir");
            Method connected = disturb.getDeclaredMethod("d", type(DEVICE));
            hook(connected).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        Object device = chain.getArg(0);
                        if (device != null) {
                            listenForDisturbSamples();
                        }
                        return result;
                    });
            Method data = disturb.getDeclaredMethod("onDataReceived", int.class, type(DEVICE), type("ero"));
            hook(data).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object device = chain.getArg(1);
                        Object sample = chain.getArg(2);
                        if ((int) chain.getArg(0) == 0 && type("erp").isInstance(sample)) {
                            byte[] raw = (byte[]) sample.getClass().getMethod("e").invoke(sample);
                            if (raw != null && raw.length <= 4096) {
                                String json = new String(raw, StandardCharsets.UTF_8);
                                handler.post(() -> inspectWatchReport(device, json, "disturbStatus", "disturbStatus"));
                            }
                        }
                        return chain.proceed();
                    });
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Native watch DND sample observer unavailable", error);
        }
        try {
            installWatchHomeObserver();
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Watch home DND observer unavailable", error);
        }
        installSilentPushHook();
        LinkageDiagnostics.mark("DND_READY");
        Log.i(TAG, "Watch DND report observers ready");
    }

    /**
     * 「手机勿扰时手表静默收通知」（WatchLink 作者的下位替代方案：
     * 华为没预留手表勿扰写入接口，改为手机勿扰期间推表通知静音）。
     *
     * <p>拦截宿主进程的 sendBroadcast：凡带 data_extra_reminder_status 的
     * 推表通知（com.huawei.bone.ACTION_NOTIFICATION_PUSH），手机勿扰开启时
     * 把提醒位清零（0=不响铃不振动，通知本体照常送达）。</p>
     */
    private void installSilentPushHook() {
        try {
            Class<?> wrapper = Class.forName("android.content.ContextWrapper", false, loader);
            Method send = wrapper.getDeclaredMethod("sendBroadcast", Intent.class);
            hook(send).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        if (args[0] instanceof Intent intent
                                && "com.huawei.bone.ACTION_NOTIFICATION_PUSH".equals(intent.getAction())
                                && intent.hasExtra("data_extra_reminder_status")) {
                            try {
                                Bundle config = call(context, "purge_config", null);
                                boolean silentPush = config != null && config.getBoolean("dnd_silent_push", true);
                                if (silentPush && SourceSettings.isPhoneDndActive(context)) {
                                    intent.putExtra("data_extra_reminder_status", 0);
                                    LinkageDiagnostics.mark("DND_SILENT_PUSH");
                                }
                            } catch (RuntimeException ignored) {
                            }
                        }
                        return chain.proceed(args);
                    });
            LinkageDiagnostics.mark("DND_SILENT_PUSH_HOOK_READY");
        } catch (Throwable error) {
            LinkageDiagnostics.failure("DND_SILENT_PUSH_HOOK", error);
            Log.w(TAG, "Silent push hook failed", error);
        }
    }

    private void installWatchHomeObserver() throws ReflectiveOperationException {
        Class<?> sdkDevice = type("com.huawei.devicesdk.entity.DeviceInfo");
        Class<?> frame = type("cxl");
        Method getBytes = frame.getDeclaredMethod("c");
        Method getMac = sdkDevice.getMethod("getDeviceMac");
        Method receive = type("cym").getDeclaredMethod("e", sdkDevice, frame, int.class, boolean.class);
        hook(receive).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object incoming = chain.getArg(1);
                    if (incoming != null) {
                        byte[] raw = (byte[]) getBytes.invoke(incoming);
                        int state = watchHomeDndState(raw);
                        if (state >= 0) {
                            String sender = (String) getMac.invoke(chain.getArg(0));
                            handler.post(() -> applyWatchHomeReport(sender, state == 1));
                        }
                    }
                    return chain.proceed();
                });
    }

    private static int watchHomeDndState(byte[] data) {
        // Watch Home publishes its system switch as a Wear Engine sample with a one-byte state.
        if (data == null || data.length != 76 || data[0] != 55 || data[1] != 1
                || data[2] != 1 || data[3] != WATCH_HOME.length || data[25] != 2
                || data[26] != WEAR_ENGINE.length
                || !Arrays.equals(Arrays.copyOfRange(data, 4, 25), WATCH_HOME)
                || !Arrays.equals(Arrays.copyOfRange(data, 27, 48), WEAR_ENGINE)) {
            return -1;
        }
        ByteBuffer sample = ByteBuffer.wrap(data, 48, data.length - 48);
        if (sample.getInt() != 0x831a8418 || sample.getShort() != 0x0504
                || sample.getInt() != WATCH_DND_EVENT || sample.getInt() != 0x06010207
                || sample.getShort() != 0x0301 || sample.get() != 1) {
            return -1;
        }
        int state = sample.get();
        return (state == 0 || state == 1) && sample.getShort() == 0x0808 ? state : -1;
    }

    private void applyWatchHomeReport(String sender, boolean on) {
        try {
            String connected = deviceId(connectedDevice());
            if (sender == null || connected == null || !sender.equalsIgnoreCase(connected)) {
                LinkageDiagnostics.mark("DND_DEVICE_MISMATCH");
                Log.i(TAG, "Ignored watch home DND report from an unmatched device");
                return;
            }
            Context app = (Context) type("com.huawei.hwcommonmodel.application.BaseApplication")
                    .getMethod("getContext").invoke(null);
            if (app != null) {
                LinkageDiagnostics.mark("DND_WATCH_REPORTED");
                Log.i(TAG, "Watch home reported system DND on=" + on);
                applyWatchState(app, on);
            }
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not apply watch home DND report", error);
        }
    }

    private void listenForDisturbSamples() throws ReflectiveOperationException {
        Class<?> callback = type("com.huawei.health.devicemgr.business.callback.DataReceiveCallback");
        if (extraDisturbListener == null) {
            extraDisturbListener = Proxy.newProxyInstance(loader, new Class<?>[]{callback}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "onDataReceived":
                        if ((int) args[0] == 0) {
                            Object device = args[1];
                            Object sample = args[2];
                            if (type("erp").isInstance(sample)
                                    && "hw.device.disturb".equals(sample.getClass().getMethod("getSrcPkgName").invoke(sample))
                                    && (int) sample.getClass().getMethod("getCommandId").invoke(sample) == 2) {
                                byte[] raw = (byte[]) sample.getClass().getMethod("e").invoke(sample);
                                if (raw != null && raw.length <= 4096) {
                                    String json = new String(raw, StandardCharsets.UTF_8);
                                    handler.post(() -> inspectWatchReport(device, json, "disturbStatus", "disturbStatus"));
                                }
                            }
                        }
                        return null;
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return proxy == args[0];
                    case "toString":
                        return TAG + " watch listener";
                    default:
                        return null;
                }
            });
        }
        Class<?> broker = type("eqe");
        Object registry = broker.getMethod("b").invoke(null);
        broker.getMethod("registerDeviceSampleListener", String.class, callback).invoke(registry,
                "hw.unitedevice.disturb", extraDisturbListener);
        LinkageDiagnostics.mark("DND_SUBSCRIBED");
        Log.i(TAG, "Subscribed to watch DND reports");
    }

    private void inspectWatchReport(Object device, String json, String field, String alias) {
        if (json == null || json.length() > 4096) return;
        try {
            JSONObject report = new JSONObject(json);
            int value = report.optInt(field, report.optInt(alias, -1));
            if (value != 0 && value != 1) return;
            String incoming = deviceId(device);
            if (incoming == null || !incoming.equals(deviceId(connectedDevice()))) return;
            Context app = (Context) type("com.huawei.hwcommonmodel.application.BaseApplication")
                    .getMethod("getContext").invoke(null);
            if (app != null) {
                LinkageDiagnostics.mark("DND_WATCH_REPORTED");
                Log.i(TAG, "Watch reported DND on=" + (value == 1));
                applyWatchState(app, value == 1);
            }
        } catch (Exception error) {
            LinkageDiagnostics.failure("DND_REPORT_FAILED", error);
            Log.w(TAG, "Could not process watch DND report", error);
        }
    }

    private void applyWatchState(Context app, boolean desired) {
        if (!call(app, "watch_changed", flag(desired)).getBoolean("apply")) {
            LinkageDiagnostics.mark(SourceSettings.isPhoneDndActive(app) == desired
                    ? "DND_ALREADY_MATCHED" : "DND_APPLY_SKIPPED");
            return;
        }
        requestPhoneDnd(app, desired);
        handler.postDelayed(() -> {
            boolean matched = SourceSettings.isPhoneDndActive(app) == desired;
            call(app, matched ? "report_watch_dnd" : "watch_apply_failed", flag(desired));
            LinkageDiagnostics.mark(matched ? "DND_PHONE_APPLIED" : "DND_PHONE_NOT_CONFIRMED");
            Log.i(TAG, "Watch->phone DND on=" + desired + " confirmed=" + matched);
        }, 450);
    }

    /**
     * 应用手机勿扰。
     *
     * <p>主路径走通知监听器的 {@code requestInterruptionFilter}（由 :DaemonService
     * 的 WristLiveBridge 执行）——不需要「勿扰控制」授权，HyperWatchLink 验证过；
     * 有授权时同时直调 {@code setInterruptionFilter} 作双保险，两边幂等。
     */
    private void requestPhoneDnd(Context app, boolean on) {
        int filter = on ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                : NotificationManager.INTERRUPTION_FILTER_ALL;
        try {
            Intent req = new Intent(WristLiveBridge.ACTION_DND_APPLY)
                    .setPackage("com.huawei.health")
                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                    .putExtra(WristLiveBridge.EXTRA_DND_FILTER, filter);
            app.sendBroadcast(req);
        } catch (RuntimeException error) {
            Log.w(TAG, "DND apply broadcast failed", error);
        }
        try {
            NotificationManager manager = app.getSystemService(NotificationManager.class);
            if (manager != null && manager.isNotificationPolicyAccessGranted()) {
                manager.setInterruptionFilter(filter);
            }
        } catch (RuntimeException ignored) {
            // 没有勿扰授权就只靠监听器路径，不再当失败。
        }
    }

    private Object connectedDevice() throws ReflectiveOperationException {
        Class<?> devices = type("eqd");
        Class<?> mode = type("com.huawei.health.devicemgr.api.constant.GetDeviceInfoMode");
        Class<?> parameter = type("com.huawei.health.devicemgr.business.entity.HwGetDevicesParameter");
        Object registry = devices.getMethod("c").invoke(null);
        return devices.getMethod("getDeviceInfo", mode, parameter, String.class).invoke(registry,
                mode.getField("CONNECTED_MAIN_DEVICES_WITHOUT_AW70").get(null), null, TAG);
    }

    private static String deviceId(Object device) throws ReflectiveOperationException {
        return device == null ? null : (String) device.getClass().getMethod("getDeviceIdentify").invoke(device);
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private interface Response {
        void onResponse(int code, Object data);
    }

    private Object response(Class<?> callback, Response body) {
        return Proxy.newProxyInstance(loader, new Class<?>[]{callback}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "onResponse":
                    handler.post(() -> body.onResponse((int) args[0], args[1]));
                    return null;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return TAG + " callback";
                default:
                    return null;
            }
        });
    }

    private static Bundle call(Context context, String method, String arg) {
        Bundle result = SourceSettings.callHost(context, method, arg, null);
        if (result != null) return result;
        if (!unavailableLogged) {
            unavailableLogged = true;
            LinkageDiagnostics.mark("DND_SETTINGS_UNAVAILABLE");
            Log.w(TAG, "Settings provider unreachable for " + method);
        }
        return Bundle.EMPTY;
    }

    /** 诊断只报一次，避免每 2 秒刷同一条日志。 */
    private static volatile boolean unavailableLogged;

    private static String flag(boolean value) {
        return value ? "1" : "0";
    }
}
