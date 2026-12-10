package dev.wristkit.wristlink;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import dev.wristkit.LinkageDiagnostics;
import dev.wristkit.wristlive.SourceSettings;
import io.github.libxposed.api.XposedInterface;

/**
 * 充电 / 电量双向提醒（移植自 HyperWatchLink {@code HealthBatteryAlertBridge}，小米系裁剪版）。
 *
 * <ul>
 *   <li>手机→手表：监听 {@code ACTION_BATTERY_CHANGED}，触发「手机已充满 / 手机电量较低」
 *       时经健康自带的 {@code IntegratedServicesReceiver} 推一张手表通知。</li>
 *   <li>手表→手机：订阅 {@link WatchStatusBridge} 的状态快照，触发「手表电量较低 / 充到阈值」
 *       时在手机本地发通知（走健康的通知权限，独立通道）。</li>
 * </ul>
 *
 * <p>全部事件驱动，零轮询、零定时器（100% 涓流判满的 20 秒持续判定除外，它只在
 * 已观察到 100% 时排一次一次性检查）。</p>
 */
public final class BatteryAlertBridge {
    static final String TAG = "FitBatteryAlert";
    private static final String ACTION_NOTIFICATION_PUSH = "com.huawei.bone.ACTION_NOTIFICATION_PUSH";
    private static final String INTEGRATED_RECEIVER =
            "com.huawei.hwdevice.phoneprocess.receiver.IntegratedServicesReceiver";
    private static final int MSG_TYPE_OTHER_APP = 0x7F;
    private static final int TITLE_TYPE_NORMAL = 3;
    private static final int TEXT_TYPE_NORMAL = 1;
    private static final int REMINDER_STATUS_NORMAL = 15;
    private static final String CHANNEL_ID = "wristkit_watch_battery";
    private static final String CHANNEL_NAME = "手表电量提醒";
    private static final long FULL_SUSTAIN_CHECK_MS = BatteryAlertPolicy.FULL_NOT_CHARGING_SUSTAIN_MS;

    private static final BatteryAlertBridge INSTANCE = new BatteryAlertBridge();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final BatteryAlertPolicy policy = new BatteryAlertPolicy();
    private final AtomicInteger watchNotifySeq = new AtomicInteger(1);
    private final Runnable sustainCheck = this::onSustainCheck;

    private Context app;
    private ClassLoader loader;
    private Method integratedOnReceive;
    private WeakReference<Object> integratedRef = new WeakReference<>(null);
    private boolean installed;

    private BatteryAlertBridge() {}

    public static BatteryAlertBridge get() {
        return INSTANCE;
    }

    /** 由 {@code UnifiedModule} 在 :PhoneService 调用（Application.onCreate 之后）。 */
    public void onContext(XposedInterface framework, Context context, ClassLoader loader) {
        if (installed) return;
        installed = true;
        this.app = context.getApplicationContext();
        this.loader = loader;
        installIntegratedReceiverHook(framework);
        WatchStatusBridge.addListener(this::onWatchStatus);
        registerPhoneBatteryReceiver();
        LinkageDiagnostics.mark("BATTERY_ALERT_READY");
        Log.i(TAG, "Battery alert bridge ready");
    }

    // —— 手机侧 ——

    private void registerPhoneBatteryReceiver() {
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    onPhoneBattery(intent);
                }
            };
            app.registerReceiver(receiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("BATTERY_ALERT_PHONE_RECEIVER_FAILED", error);
            Log.w(TAG, "Could not register phone battery receiver", error);
        }
    }

    private void onPhoneBattery(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) return;
        int percent = Math.round(level * 100f / scale);
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS,
                BatteryManager.BATTERY_STATUS_UNKNOWN);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        Bundle config = hostConfig();
        if (!config.getBoolean("battery_enabled", true)) return;

        BatteryAlertPolicy.PhoneAlert alert = policy.evaluatePhone(
                new BatteryAlertPolicy.PhoneSample(percent, plugged, status,
                        SystemClock.elapsedRealtime()),
                config.getBoolean("phone_full_enabled", true),
                config.getBoolean("phone_low_enabled", true),
                config.getInt("phone_low_threshold", BatteryAlertPolicy.DEFAULT_LOW_THRESHOLD));
        if (alert == null) {
            // 100% 且仍在充电（涓流）：20 秒后复查是否转为真正满电。
            if (percent >= 100 && status == BatteryManager.BATTERY_STATUS_CHARGING) {
                main.removeCallbacks(sustainCheck);
                main.postDelayed(sustainCheck, FULL_SUSTAIN_CHECK_MS);
            }
            return;
        }
        dispatchPhoneAlertToWatch(alert);
    }

    private void onSustainCheck() {
        if (app == null) return;
        Intent sticky = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) onPhoneBattery(sticky);
    }

    private void dispatchPhoneAlertToWatch(BatteryAlertPolicy.PhoneAlert alert) {
        String title;
        String text;
        String eventTag;
        if (alert.kind() == BatteryAlertPolicy.PhoneAlertKind.FULL) {
            title = "手机已充满";
            text = "当前电量 " + alert.level() + "%，可拔下充电器";
            eventTag = "PHONE_FULL";
        } else {
            title = "手机电量较低";
            text = "当前电量 " + alert.level() + "%，请及时充电";
            eventTag = "PHONE_LOW";
        }
        int seq = watchNotifySeq.getAndIncrement();
        long nowWall = System.currentTimeMillis();
        Bundle extras = new Bundle();
        extras.putInt("type", MSG_TYPE_OTHER_APP);
        extras.putString("packagename", "dev.wristkit");
        extras.putString("data_package_name", "dev.wristkit");
        extras.putInt("title_type", TITLE_TYPE_NORMAL);
        extras.putString("title", title);
        extras.putInt("text_type", TEXT_TYPE_NORMAL);
        extras.putString("text", text);
        extras.putString("data_category", "status");
        extras.putString("data_channel_id", CHANNEL_ID);
        extras.putInt("data_noty_id", 0x574B0000 + (seq & 0xFFFF));
        extras.putString("data_extra_noty_key", "wristkit:battery:" + eventTag + ":" + seq);
        extras.putLong("data_extra_noty_when", nowWall);
        extras.putLong("data_extra_noty_posttime", nowWall);
        extras.putInt("data_extra_reminder_status", REMINDER_STATUS_NORMAL);

        Intent push = new Intent(ACTION_NOTIFICATION_PUSH).putExtras(extras);
        boolean dispatched = dispatchSyntheticWatchNotification(push);
        if (dispatched) {
            LinkageDiagnostics.mark("BATTERY_PHONE_ALERT_SENT");
            Log.i(TAG, "Phone battery alert pushed to watch: " + eventTag + " " + alert.level() + "%");
        } else {
            LinkageDiagnostics.mark("BATTERY_ALERT_DEGRADED");
            Log.w(TAG, "Could not dispatch phone battery alert to watch");
        }
    }

    // —— 手表侧 ——

    private void onWatchStatus(WatchStatusBridge.HostStatus status) {
        if (!installed || app == null) return;
        Bundle config = hostConfig();
        if (!config.getBoolean("battery_enabled", true)) return;
        BatteryAlertPolicy.WatchAlert alert = policy.evaluateWatch(
                new BatteryAlertPolicy.WatchSample(status.connected(), status.battery(),
                        status.charging(), SystemClock.elapsedRealtime()),
                config.getBoolean("watch_charged_enabled", false),
                config.getBoolean("watch_low_enabled", true),
                config.getInt("watch_charged_threshold", BatteryAlertPolicy.DEFAULT_CHARGE_THRESHOLD),
                config.getInt("watch_low_threshold", BatteryAlertPolicy.DEFAULT_LOW_THRESHOLD));
        if (alert != null) {
            postWatchAlertNotification(alert, status.name());
        }
    }

    /**
     * 手表侧提醒在手机本地发通知。通知归宿主（华为运动健康）所有——
     * 与 HyperWatchLink 相同，腕刻在健康进程内没有自己的通知身份。
     */
    private void postWatchAlertNotification(BatteryAlertPolicy.WatchAlert alert, String watchName) {
        try {
            if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                LinkageDiagnostics.mark("BATTERY_ALERT_DEGRADED");
                return;
            }
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm == null || !nm.areNotificationsEnabled()) {
                LinkageDiagnostics.mark("BATTERY_ALERT_DEGRADED");
                return;
            }
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT);
                channel.setDescription("腕刻：手表充电完成与低电量提醒");
                nm.createNotificationChannel(channel);
            }
            String display = watchName == null || watchName.trim().isEmpty() ? "华为手表" : watchName.trim();
            String title;
            String text;
            if (alert.kind() == BatteryAlertPolicy.WatchAlertKind.CHARGED) {
                title = display + " 已充到 " + alert.chargeThreshold() + "%";
                text = "当前电量 " + alert.level() + "%";
            } else {
                title = display + " 电量较低";
                text = "当前电量 " + alert.level() + "%，请及时充电";
            }
            Notification notification = new Notification.Builder(app, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build();
            nm.notify(0x574B1000 + (alert.kind() == BatteryAlertPolicy.WatchAlertKind.CHARGED ? 1 : 2),
                    notification);
            LinkageDiagnostics.mark("BATTERY_WATCH_ALERT_SENT");
            Log.i(TAG, "Watch battery alert posted: " + title);
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("BATTERY_ALERT_DEGRADED", error);
            Log.w(TAG, "Could not post watch battery alert", error);
        }
    }

    // —— 合成推送：走健康自带的通知上行通道 ——

    private void installIntegratedReceiverHook(XposedInterface framework) {
        try {
            Class<?> receiver = Class.forName(INTEGRATED_RECEIVER, false, loader);
            for (Method m : receiver.getDeclaredMethods()) {
                if ("onReceive".equals(m.getName()) && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == Context.class
                        && m.getParameterTypes()[1] == Intent.class) {
                    integratedOnReceive = m;
                    m.setAccessible(true);
                    break;
                }
            }
            if (integratedOnReceive != null) {
                framework.hook(integratedOnReceive)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            integratedRef = new WeakReference<>(chain.getThisObject());
                            return chain.proceed();
                        });
                LinkageDiagnostics.mark("BATTERY_ALERT_PUSH_HOOK_READY");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            LinkageDiagnostics.mark("BATTERY_ALERT_PUSH_HOOK_UNAVAILABLE");
            Log.w(TAG, "IntegratedServicesReceiver hook unavailable", error);
        }
    }

    /**
     * 派发合成的手表通知：优先用捕获到的存活接收器实例直调，
     * 其次 new 一个 {@code IntegratedServicesReceiver(Context)} 兜底。
     */
    private boolean dispatchSyntheticWatchNotification(Intent push) {
        Method onReceive = integratedOnReceive;
        if (onReceive == null || app == null) return false;
        Object live = integratedRef.get();
        if (live != null) {
            try {
                onReceive.invoke(live, app, push);
                return true;
            } catch (Throwable error) {
                Log.w(TAG, "Live IntegratedServicesReceiver dispatch failed", error);
            }
        }
        try {
            Class<?> receiver = Class.forName(INTEGRATED_RECEIVER, false, loader);
            Object fresh = receiver.getDeclaredConstructor(Context.class).newInstance(app);
            onReceive.invoke(fresh, app, push);
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Fresh IntegratedServicesReceiver dispatch failed", error);
            return false;
        }
    }

    // —— 配置读取（跨进程，走 SourceSettings Provider）——

    private Bundle hostConfig() {
        try {
            Bundle result = app.getContentResolver().call(
                    SourceSettings.URI, "battery_config", null, null);
            return result != null ? result : Bundle.EMPTY;
        } catch (RuntimeException error) {
            return Bundle.EMPTY;
        }
    }
}
