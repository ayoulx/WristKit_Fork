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
    private Boolean pendingWatchWrite;
    private boolean retryingWatch;
    private Object extraDisturbListener;
    private boolean writingWatch;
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
        if (!SourceSettings.sendsToWatch(call(context, "dnd_config", null).getInt("mode"))) return;
        pendingWatchWrite = state;
        retryingWatch = false;
        sendPending();
    }

    private void sendPending() {
        if (writingWatch || pendingWatchWrite == null) return;
        boolean desired = pendingWatchWrite;
        pendingWatchWrite = null;
        if (!SourceSettings.sendsToWatch(call(context, "dnd_config", null).getInt("mode"))) return;
        try {
            Object device = connectedDevice();
            String id = deviceId(device);
            if (device == null || id == null || id.isEmpty()) {
                if (isPhoneServiceProcess()) {
                    LinkageDiagnostics.mark("DND_PUSH_NO_DEVICE");
                    status("watch_disconnected");
                }
                return;
            }
            boolean supportsSampleDisturb = supportsDisturbSyncSample(device);
            Object capability = deviceCapability(id);
            boolean supportsLegacyAvoid = isLegacyAvoidDisturbSupported(capability);

            if (isPhoneServiceProcess()) {
                if (supportsSampleDisturb) {
                    LinkageDiagnostics.mark("DND_PUSH_SAMPLE");
                    sendNativeDisturbSample(device, desired);
                } else {
                    // 能力位没报 disturb_sync_sample 的表（GT 6 Pro 等）也要试发：
                    // 样例 TLV 是设置写入，不支持的表会忽略；按能力位静默跳过
                    // 等于手机→手表方向在新表上永远缺失（实测确实如此）。
                    LinkageDiagnostics.mark("DND_PUSH_BEST_EFFORT");
                    sendNativeDisturbSample(device, desired);
                    if (!supportsLegacyAvoid) {
                        call(context, "report_phone_guard", flag(desired));
                    }
                }
                return;
            }

            if (supportsSampleDisturb || !supportsLegacyAvoid) {
                // Handled in :PhoneService so background sync works even when main UI is closed.
                return;
            }

            writingWatch = true;
            Class<?> callback = type(CALLBACK);
            Class<?> managerType = type("nak");
            Object manager = managerType.getMethod("e").invoke(null);
            Object read = response(callback, (code, data) ->
                    readDeviceSetting(id, manager, callback, desired, code, data));
            managerType.getMethod("c", callback).invoke(manager, read);
        } catch (Throwable error) {
            Log.w(TAG, "Watch DND request failed in " + process, error);
            if (writingWatch) {
                finishPhone("watch_error");
            } else if (isPhoneServiceProcess()) {
                status("watch_error");
            }
        }
    }

    private void sendNativeDisturbSample(Object device, boolean desired) {
        if (!call(context, "begin_watch_write", flag(desired)).getBoolean("allowed")) {
            LinkageDiagnostics.mark("DND_PUSH_NOT_ALLOWED");
            return;
        }
        try {
            // 旧移植只调了 nir.a(device)（把设备挂上扰动管理器），从未构造并发送
            // 样例本身——手表当然不理。这里补全：按 watchHomeDndState 观察到的
            // TLV 结构构造状态样例，经样例总线/扰动管理器的发送方法下发，
            // 同时保留旧调用（部分固件由它触发同步）。
            Object disturbMgr = type("nir").getMethod("b").invoke(null);
            type("nir").getMethod("a", type(DEVICE)).invoke(disturbMgr, device);
            boolean sent = sendDisturbCommand(device, disturbMgr, desired);
            call(context, "report_phone_dnd", flag(desired));
            LinkageDiagnostics.mark(sent ? "DND_PUSH_SENT" : "DND_PUSH_NO_SEND_PATH");
            Log.i(TAG, "Phone->watch DND sync on=" + desired + " sent=" + sent);
        } catch (Throwable error) {
            call(context, "end_watch_write", null);
            LinkageDiagnostics.failure("DND_PUSH_FAILED", error);
            Log.w(TAG, "Failed sending watch DND sync", error);
            status("watch_error");
        }
    }

    /**
     * 构造勿扰状态样例并寻找宿主的发送入口下发。
     *
     * <p>该通道实测是 JSON 载荷（手表上报 {@code {"disturbStatus":0/1}}），
     * 先按 JSON 命令样例发，再试二进制 TLV 镜像。发送入口按签名特征找，
     * 排除接收形状（onDataReceived 一族——上一轮就是误调了它，本地空转）。</p>
     */
    private boolean sendDisturbCommand(Object device, Object disturbMgr, boolean desired) {
        String json = "{\"disturbStatus\":" + (desired ? 1 : 0) + "}";
        byte[][] payloads = new byte[][]{
                json.getBytes(StandardCharsets.UTF_8),
                buildDisturbPayload(desired)
        };
        String[] tags = new String[]{"json", "tlv"};
        for (Object target : new Object[]{disturbMgr, sampleBroker()}) {
            if (target == null) continue;
            for (int i = 0; i < payloads.length; i++) {
                Object sample = createDisturbSample(desired, payloads[i]);
                if (sample == null) continue;
                if (tryInvokeSend(target, device, sample)) {
                    LinkageDiagnostics.mark("DND_PUSH_VIA_" + tags[i] + "_" + target.getClass().getSimpleName());
                    return true;
                }
            }
        }
        // 没找到发送入口：把两个通道对象的公开方法面拓印进日志——下一轮按
        // 真实 API 形状定发送入口，不再盲猜。
        if (disturbMgr != null) {
            LinkageDiagnostics.detail("DND_API_" + disturbMgr.getClass().getSimpleName(),
                    surfaceDump(disturbMgr));
        }
        Object broker = sampleBroker();
        if (broker != null) {
            LinkageDiagnostics.detail("DND_API_" + broker.getClass().getSimpleName(),
                    surfaceDump(broker));
        }
        return false;
    }

    /** 类的公开实例方法面（名字+参数个数），压缩成一行供日志拓印。 */
    private static String surfaceDump(Object target) {
        StringBuilder out = new StringBuilder();
        for (Method method : target.getClass().getMethods()) {
            if (method.getDeclaringClass() == Object.class) continue;
            if (out.length() > 220) break;
            out.append(method.getName()).append('(').append(method.getParameterCount()).append(") ");
        }
        return out.toString().trim();
    }

    /** watchHomeDndState 的镜像布局：magic|0x0504|event|0x06010207|0x0301|len=1|state|0x0808。 */
    private static byte[] buildDisturbPayload(boolean desired) {
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(20);
        buffer.putInt(0x831a8418);
        buffer.putShort((short) 0x0504);
        buffer.putInt(WATCH_DND_EVENT);
        buffer.putInt(0x06010207);
        buffer.putShort((short) 0x0301);
        buffer.put((byte) 1);
        buffer.put((byte) (desired ? 1 : 0));
        buffer.putShort((short) 0x0808);
        return buffer.array();
    }

    /** 构造 erp 样例对象：优先 (String,int,byte[]) 构造器，退回无参 + setter。 */
    private Object createDisturbSample(boolean desired, byte[] payload) {
        try {
            Class<?> sampleType = type("erp");
            for (java.lang.reflect.Constructor<?> ctor : sampleType.getDeclaredConstructors()) {
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length == 3 && params[0] == String.class
                        && params[1] == int.class && params[2] == byte[].class) {
                    ctor.setAccessible(true);
                    return ctor.newInstance("hw.device.disturb", 1, payload);
                }
            }
            for (java.lang.reflect.Constructor<?> ctor : sampleType.getDeclaredConstructors()) {
                if (ctor.getParameterTypes().length == 0) {
                    ctor.setAccessible(true);
                    Object sample = ctor.newInstance();
                    invokeSetter(sample, "setSrcPkgName", String.class, "hw.device.disturb");
                    invokeSetter(sample, "setCommandId", int.class, 1);
                    invokeSetter(sample, "setData", byte[].class, payload);
                    invokeSetter(sample, "a", byte[].class, payload);
                    return sample;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "Could not build disturb sample", error);
        }
        return null;
    }

    private static void invokeSetter(Object target, String name, Class<?> type, Object value) {
        try {
            target.getClass().getMethod(name, type).invoke(target, value);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private Object sampleBroker() {
        try {
            return type("eqe").getMethod("b").invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 在目标对象上找发送形态的实例方法并调用；排除接收一族。 */
    private boolean tryInvokeSend(Object target, Object device, Object sample) {
        Class<?> sampleType = sample.getClass();
        // 先按名字偏好（send/write/push/notify/transmit），再退到形状匹配。
        for (int pass = 0; pass < 2; pass++) {
            for (Method method : target.getClass().getMethods()) {
                if (method.getDeclaringClass() == Object.class) continue;
                String name = method.getName().toLowerCase(java.util.Locale.ROOT);
                // 接收/解析一族绝不能调：onDataReceived 的形状 (int,Device,ero) 与
                // 发送一致，误调等于本地分发、手表毫无感知（上一轮的假 SENT）。
                if (name.contains("receive") || name.contains("ondata")
                        || name.contains("parse") || name.contains("read")
                        || name.contains("get") || name.contains("regist")) continue;
                boolean preferred = name.contains("send") || name.contains("write")
                        || name.contains("push") || name.contains("notify") || name.contains("transmit");
                if (pass == 0 && !preferred) continue;
                Class<?>[] params = method.getParameterTypes();
                if (!matchesSendShape(params, sampleType)) continue;
                try {
                    method.setAccessible(true);
                    // 按参数类型逐位填充：Device→设备、样例型→样例、String→来源标识、数值→0。
                    Object[] args = new Object[params.length];
                    for (int i = 0; i < params.length; i++) {
                        Class<?> p = params[i];
                        if (p.isAssignableFrom(device.getClass()) || DEVICE.equals(p.getName())) {
                            args[i] = device;
                        } else if (p.isAssignableFrom(sampleType)) {
                            args[i] = sample;
                        } else if (p == String.class) {
                            args[i] = "hw.device.disturb";
                        } else if (p == int.class || p == Integer.class) {
                            args[i] = 0;
                        } else if (p == long.class || p == Long.class) {
                            args[i] = 0L;
                        } else {
                            args[i] = null;
                        }
                    }
                    method.invoke(target, args);
                    Log.i(TAG, "Disturb sample sent via " + target.getClass().getName()
                            + "#" + method.getName());
                    LinkageDiagnostics.detail("DND_SEND_METHOD", target.getClass().getSimpleName()
                            + "#" + method.getName());
                    return true;
                } catch (Throwable ignored) {
                    // 签名像但语义不对，继续试下一个候选。
                }
            }
        }
        return false;
    }

    private boolean matchesSendShape(Class<?>[] params, Class<?> sampleType) {
        try {
            Class<?> deviceType = type(DEVICE);
            Class<?> base = type("ero");
            boolean devFirst = params.length >= 2
                    && (params[0].isAssignableFrom(deviceType) || deviceType.isAssignableFrom(params[0]))
                    && (params[1].isAssignableFrom(sampleType) || base.isAssignableFrom(params[1]));
            // (Device, 样例) / (Device, 样例, …)
            if (devFirst) return true;
            // (String, Device, 样例)：srcPkgName 打头的发送面。
            if (params.length >= 3 && params[0] == String.class) {
                boolean dev = params[1].isAssignableFrom(deviceType) || deviceType.isAssignableFrom(params[1]);
                boolean smp = params[2].isAssignableFrom(sampleType) || base.isAssignableFrom(params[2]);
                if (dev && smp) return true;
            }
            // (int/long, Device, 样例)
            if (params.length == 3 && (params[0] == int.class || params[0] == long.class)) {
                boolean dev = params[1].isAssignableFrom(deviceType) || deviceType.isAssignableFrom(params[1]);
                boolean smp = params[2].isAssignableFrom(sampleType) || base.isAssignableFrom(params[2]);
                return dev && smp;
            }
        } catch (ClassNotFoundException ignored) {
        }
        return false;
    }

    private boolean supportsDisturbSyncSample(Object device) {
        try {
            return (boolean) type("esi").getMethod("c", type(DEVICE), int.class)
                    .invoke(null, device, CAPABILITY_DISTURB_SYNC);
        } catch (ReflectiveOperationException error) {
            return false;
        }
    }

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

    private boolean isLegacyAvoidDisturbSupported(Object capability) {
        if (capability == null) return false;
        try {
            return (boolean) type(CAPABILITY).getMethod("isAvoidDisturb").invoke(capability);
        } catch (ReflectiveOperationException error) {
            return false;
        }
    }

    private void readDeviceSetting(String id, Object manager, Class<?> callback,
            boolean desired, int code, Object data) {
        if (pendingWatchWrite != null
                || !SourceSettings.sendsToWatch(call(context, "dnd_config", null).getInt("mode"))) {
            finishPhone(null);
            return;
        }
        try {
            if (!id.equals(deviceId(connectedDevice()))) {
                finishPhone("watch_disconnected");
                return;
            }
            Class<?> setting = type("com.huawei.datatype.DataDeviceAvoidDisturbInfo");
            Object record;
            if (code == 0 && data instanceof List && ((List<?>) data).size() == 1) {
                record = ((List<?>) data).get(0);
            } else if (code == 100001 && data instanceof List && ((List<?>) data).isEmpty()) {
                record = setting.getDeclaredConstructor().newInstance();
                setting.getMethod("setDeviceAvoidDisturbIndex", int.class).invoke(record, 1);
                setting.getMethod("setDeviceAvoidDisturbCycle", int.class).invoke(record, 127);
            } else {
                finishPhone("watch_setting_unavailable");
                return;
            }
            if ((int) setting.getMethod("getDeviceAvoidDisturbTimeSwitch").invoke(record) == 1) {
                // The legacy packet uses a single slot for both the schedule and the manual switch.
                finishPhone("watch_schedule");
                return;
            }
            setting.getMethod("setDeviceAvoidDisturbSwitch", int.class).invoke(record, desired ? 1 : 0);
            sendDeviceCommand(id, manager, callback, record, desired);
        } catch (Throwable error) {
            Log.w(TAG, "Could not prepare watch DND command", error);
            finishPhone("watch_error");
        }
    }

    private void sendDeviceCommand(String id, Object manager, Class<?> callback,
            Object record, boolean desired) throws ReflectiveOperationException {
        Object capability = deviceCapability(id);
        if (capability == null) {
            finishPhone("watch_setting_unavailable");
            return;
        }
        Class<?> capabilityType = type(CAPABILITY);
        boolean extended = (boolean) capabilityType.getMethod("isSupportQueryAllowDisturbContent")
                .invoke(capability);
        ByteBuffer payload = ByteBuffer.allocate(extended ? 26 : 22);
        Method encode = manager.getClass().getDeclaredMethod("b", ByteBuffer.class,
                type("com.huawei.datatype.DataDeviceAvoidDisturbInfo"), capabilityType);
        encode.setAccessible(true);
        encode.invoke(manager, payload, record, capability);
        Class<?> commandType = type("com.huawei.datatype.DeviceCommand");
        Object command = commandType.getDeclaredConstructor().newInstance();
        commandType.getMethod("setServiceID", int.class).invoke(command, 1);
        commandType.getMethod("setCommandID", int.class).invoke(command, AVOID_DISTURB_COMMAND);
        commandType.getMethod("setmIdentify", String.class).invoke(command, id);

        if (!call(context, "begin_watch_write", flag(desired)).getBoolean("allowed")) {
            finishPhone(null);
            return;
        }
        long deadline = SystemClock.elapsedRealtime() + COMMAND_TIMEOUT;
        Object[] registered = new Object[1];
        Runnable timeout = () -> {
            unregister(manager, callback, registered[0]);
            call(context, "end_watch_write", null);
            if (pendingWatchWrite == null && !retryingWatch
                    && SourceSettings.isPhoneDndActive(context) == desired) {
                retryingWatch = true;
                pendingWatchWrite = desired;
                finishPhone(null);
            } else {
                finishPhone("watch_no_ack");
            }
        };
        registered[0] = response(callback, (code, data) -> {
            if (SystemClock.elapsedRealtime() >= deadline) return;
            handler.removeCallbacks(timeout);
            unregister(manager, callback, registered[0]);
            if (code == 0 && data instanceof Number && ((Number) data).intValue() == 100000) {
                call(context, "report_phone_dnd", flag(desired));
                Log.i(TAG, "Watch acknowledged DND on=" + desired);
                finishPhone(null);
            } else {
                call(context, "end_watch_write", null);
                Log.i(TAG, "Watch DND response code=" + code
                        + " result=" + (data instanceof Number ? data : "unavailable"));
                finishPhone("watch_rejected");
            }
        });
        handler.postDelayed(timeout, COMMAND_TIMEOUT);
        try {
            type("mos").getMethod("d").invoke(null);
            manager.getClass().getMethod("c", commandType, ByteBuffer.class, int.class, callback, boolean.class)
                    .invoke(manager, command, payload, AVOID_DISTURB_COMMAND, registered[0], true);
            Log.i(TAG, "Sent watch DND command, on=" + desired);
        } catch (ReflectiveOperationException | RuntimeException error) {
            handler.removeCallbacks(timeout);
            unregister(manager, callback, registered[0]);
            call(context, "end_watch_write", null);
            throw error;
        }
    }

    private void unregister(Object manager, Class<?> callback, Object proxy) {
        try {
            manager.getClass().getMethod("b", int.class, callback).invoke(manager, AVOID_DISTURB_COMMAND, proxy);
        } catch (ReflectiveOperationException error) {
            Log.w(TAG, "Could not release watch DND callback", error);
        }
    }

    private void finishPhone(String status) {
        if (status != null) status(status);
        writingWatch = false;
        sendPending();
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
                        if (device != null && !supportsDisturbSyncSample(device)) {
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
