package dev.wristkit.wristlink;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import dev.wristkit.LinkageDiagnostics;
import io.github.libxposed.api.XposedInterface;

/**
 * 华为健康 {@code :PhoneService} 内的手表状态桥。
 *
 * <p>职责：采集连接态 / 名称 / 电量 / 充电状态，应答小组件与磁贴的查询广播，
 * 并把电量变化分发给 {@link BatteryAlertBridge}。</p>
 *
 * <p>电量来源（与 HyperWatchLink 的 {@code HealthWatchStatusCollector} 同构，去掉主动 TLV 查询）：
 * ① 被动收 {@code com.huawei.bone.action.BATTERY_LEVEL} / {@code CONNECTION_STATE_CHANGED}；
 * ② hook {@code HwDeviceStatusPushManager} 的充电状态入册；
 * ③ 进程内 SharedPreferences 缓存，热重启不丢。</p>
 */
public final class WatchStatusBridge {
    static final String TAG = "FitWatchStatus";
    private static final String HOST = "com.huawei.health";
    private static final String APP_PKG = "dev.wristkit";
    private static final String ACTION_BATTERY_LEVEL = "com.huawei.bone.action.BATTERY_LEVEL";
    private static final String ACTION_CONNECTION_CHANGED = "com.huawei.bone.action.CONNECTION_STATE_CHANGED";
    private static final String CHARGE_MGR_CLASS =
            "com.huawei.hwdevice.phoneprocess.mgr.hwdevicestatusmgr.HwDeviceStatusPushManager";
    private static final String CACHE_PREFS = "wristkit_watch_status_cache";
    private static final String KEY_NAME = "name";
    private static final String KEY_BATTERY = "battery";
    private static final String KEY_CHARGING = "charging";
    private static final String KEY_UPDATED_AT = "updated_at";

    /** 宿主侧实时快照；{@code battery < 0} 表示未测到。 */
    public record HostStatus(boolean connected, String name, int battery, boolean charging, long at) {}

    private static final WatchStatusBridge INSTANCE = new WatchStatusBridge();
    private static final List<Consumer<HostStatus>> LISTENERS = new CopyOnWriteArrayList<>();

    private final Handler main = new Handler(Looper.getMainLooper());
    private Context app;
    private ClassLoader loader;
    private String cachedName = "";
    private volatile int cachedBattery = -1;
    private volatile boolean cachedCharging;
    private volatile long lastUpdatedAt;
    private volatile HostStatus lastStatus = new HostStatus(false, "", -1, false, 0L);

    private WatchStatusBridge() {}

    public static WatchStatusBridge get() {
        return INSTANCE;
    }

    /** 电量 / 连接变化监听（例如电量提醒桥）。 */
    public static void addListener(Consumer<HostStatus> listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    /** 由 {@code UnifiedModule} 在 :PhoneService 进程调用；Context 到手后再完成安装。 */
    public static void install(XposedInterface framework, ClassLoader loader) {
        INSTANCE.loader = loader;
        try {
            Class<?> chargeMgr = Class.forName(CHARGE_MGR_CLASS, false, loader);
            installChargeHook(framework, chargeMgr);
        } catch (ReflectiveOperationException error) {
            LinkageDiagnostics.mark("WATCH_STATUS_CHARGE_HOOK_UNAVAILABLE");
            Log.w(TAG, "Charge status hook unavailable", error);
        }
    }

    /** Application.onCreate 之后调用：注册接收器并触发首次刷新。 */
    public void onContext(Context context) {
        if (app != null) return;
        app = context.getApplicationContext();
        loadCache();
        registerStatusReceiver();
        registerQueryReceiver();
        main.post(() -> refresh(false));
        LinkageDiagnostics.mark("WATCH_STATUS_READY");
        Log.i(TAG, "Watch status bridge ready");
    }

    // —— 采集 ——

    private void registerStatusReceiver() {
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent == null || intent.getAction() == null) return;
                    if (ACTION_BATTERY_LEVEL.equals(intent.getAction())) {
                        int level = intent.getIntExtra("BATTERY_LEVEL", -1);
                        if (level >= 0 && level <= 100) {
                            onBatteryObserved(level);
                        } else {
                            main.post(() -> refresh(false));
                        }
                    } else if (ACTION_CONNECTION_CHANGED.equals(intent.getAction())) {
                        main.post(() -> refresh(true));
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_BATTERY_LEVEL);
            filter.addAction(ACTION_CONNECTION_CHANGED);
            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("WATCH_STATUS_RECEIVER_FAILED", error);
            Log.w(TAG, "Could not register bone status receiver", error);
        }
    }

    private static void installChargeHook(XposedInterface framework, Class<?> chargeMgr) {
        try {
            Field mapField = null;
            for (Field f : chargeMgr.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    mapField = f;
                    break;
                }
            }
            Method putCharge = null;
            for (Method m : chargeMgr.getDeclaredMethods()) {
                if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())
                        || m.isSynthetic()) continue;
                Class<?>[] p = m.getParameterTypes();
                if (m.getReturnType() == void.class && p.length == 2
                        && p[0] == String.class && p[1] == int.class) {
                    if (putCharge != null) {
                        putCharge = null;
                        break;
                    }
                    putCharge = m;
                }
            }
            Field chargeMap = mapField;
            if (putCharge != null) {
                framework.hook(putCharge)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            if (chain.getArg(1) instanceof Integer status) {
                                INSTANCE.onChargeObserved(status == 1);
                            }
                            return result;
                        });
                LinkageDiagnostics.mark("WATCH_STATUS_CHARGE_HOOK_READY");
            }
            if (chargeMap != null || putCharge != null) {
                INSTANCE.chargeMapField = chargeMap;
            }
        } catch (RuntimeException | LinkageError error) {
            LinkageDiagnostics.failure("WATCH_STATUS_CHARGE_HOOK_FAILED", error);
            Log.w(TAG, "Could not install charge hook", error);
        }
    }

    private volatile Field chargeMapField;

    private void onBatteryObserved(int level) {
        boolean changed = cachedBattery != level;
        cachedBattery = level;
        lastUpdatedAt = System.currentTimeMillis();
        persistCache();
        refresh(changed);
    }

    private void onChargeObserved(boolean charging) {
        if (cachedCharging == charging) return;
        cachedCharging = charging;
        lastUpdatedAt = System.currentTimeMillis();
        persistCache();
        refresh(true);
    }

    /**
     * 刷新连接态 / 名称并发布快照。
     *
     * @param forceNotify {@code true} 时即使快照没变也通知监听者（电量提醒桥需要逐次判定）
     */
    private void refresh(boolean forceNotify) {
        HostStatus previous = lastStatus;
        HostStatus status = readHostStatus();
        lastStatus = status;
        if (status.name() != null && !status.name().isEmpty() && !status.name().equals(cachedName)) {
            cachedName = status.name();
            persistCache();
        }
        if (forceNotify || status.battery() != previous.battery()
                || status.charging() != previous.charging()
                || status.connected() != previous.connected()) {
            for (Consumer<HostStatus> listener : LISTENERS) {
                try {
                    listener.accept(status);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private HostStatus readHostStatus() {
        String name = cachedName;
        boolean connected = false;
        try {
            Object device = connectedDevice();
            if (device != null) {
                connected = true;
                Object rawName = device.getClass().getMethod("getDeviceName").invoke(device);
                if (rawName instanceof String s && !s.isBlank()) name = s.trim();
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 反射路径随宿主版本变化；拿不到就按未连接处理，绝不瞎猜。
        }
        return new HostStatus(connected, name, cachedBattery,
                connected && cachedCharging, lastUpdatedAt);
    }

    private Object connectedDevice() throws ReflectiveOperationException {
        Class<?> devices = Class.forName("eqd", false, loader);
        Class<?> mode = Class.forName("com.huawei.health.devicemgr.api.constant.GetDeviceInfoMode", false, loader);
        Class<?> parameter = Class.forName("com.huawei.health.devicemgr.business.entity.HwGetDevicesParameter", false, loader);
        Object registry = devices.getMethod("c").invoke(null);
        return devices.getMethod("getDeviceInfo", mode, parameter, String.class).invoke(registry,
                mode.getField("CONNECTED_MAIN_DEVICES_WITHOUT_AW70").get(null), null, TAG);
    }

    // —— 查询应答 ——

    private void registerQueryReceiver() {
        try {
            // 宿主进程受包可见性限制，getPackageUid("dev.wristkit") 会抛
            // NameNotFoundException。发送方带 shareIdentity 时按包名校验；
            // 取不到包名（旧发送端）时退回「非系统 UID」放行，响应里不带敏感数据。
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (!isOrderedBroadcast() || getSentFromUid() < 10_000) return;
                    String sender = getSentFromPackage();
                    if (sender != null && !APP_PKG.equals(sender)) return;
                    String request = intent.getStringExtra(WatchStatusQuery.EXTRA_REQUEST);
                    if (request == null || request.length() > 64) return;
                    // 现算连接态再应答；电量仍走被动缓存（与 HyperWatchLink 一致，不主动发 TLV 查询）。
                    HostStatus status = readHostStatus();
                    lastStatus = status;
                    setResultExtras(buildResult(request, status));
                    LinkageDiagnostics.mark("WATCH_STATUS_QUERY_ANSWERED");
                }
            };
            app.registerReceiver(receiver, new IntentFilter(WatchStatusQuery.ACTION),
                    Context.RECEIVER_EXPORTED);
            LinkageDiagnostics.mark("WATCH_STATUS_QUERY_READY");
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("WATCH_STATUS_QUERY_REGISTER_FAILED", error);
            Log.w(TAG, "Could not register watch status query receiver", error);
        }
    }

    private static android.os.Bundle buildResult(String request, HostStatus status) {
        android.os.Bundle data = new android.os.Bundle();
        data.putString(WatchStatusQuery.EXTRA_REQUEST, request);
        data.putBoolean(WatchStatusQuery.RESULT_CONNECTED, status.connected());
        data.putString(WatchStatusQuery.RESULT_NAME, status.name());
        data.putInt(WatchStatusQuery.RESULT_BATTERY, status.battery());
        data.putBoolean(WatchStatusQuery.RESULT_CHARGING, status.charging());
        data.putLong(WatchStatusQuery.RESULT_AT, status.at());
        return data;
    }

    // —— 进程内缓存 ——

    private SharedPreferences prefs() {
        return app.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
    }

    private void loadCache() {
        try {
            SharedPreferences sp = prefs();
            cachedName = sp.getString(KEY_NAME, "");
            int bat = sp.getInt(KEY_BATTERY, -1);
            if (bat >= 0 && bat <= 100) {
                cachedBattery = bat;
                cachedCharging = sp.getBoolean(KEY_CHARGING, false);
                lastUpdatedAt = Math.max(0L, sp.getLong(KEY_UPDATED_AT, 0L));
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void persistCache() {
        try {
            prefs().edit()
                    .putString(KEY_NAME, cachedName)
                    .putInt(KEY_BATTERY, cachedBattery)
                    .putBoolean(KEY_CHARGING, cachedCharging)
                    .putLong(KEY_UPDATED_AT, lastUpdatedAt)
                    .apply();
        } catch (RuntimeException ignored) {
        }
    }
}
