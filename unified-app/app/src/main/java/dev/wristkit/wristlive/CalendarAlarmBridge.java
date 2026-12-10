package dev.wristkit.wristlive;

import dev.wristkit.LinkageDiagnostics;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.github.libxposed.api.XposedInterface;

public final class CalendarAlarmBridge {
    public static final String CALENDAR = "com.android.calendar";
    private static final String HOST = "com.huawei.health";
    private static final String EVENT = "dev.wristkit.action.CALENDAR_ALARM";
    private static final String CLOCK_EVENT = "bridge.watchlink.hyperos.CLOCK_EVENT";
    private static final String WATCH_ACTION = "bridge.watchlink.hyperos.WATCH_ACTION";
    private static final String TAG = "FitCalendarAlarm";
    private static final long MAX_AGE = 10 * 60_000L;

    private CalendarAlarmBridge() {}

    public static void installCalendar(XposedInterface framework, ClassLoader loader)
            throws ReflectiveOperationException {
        if (Build.VERSION.SDK_INT < 34) return;
        // Xiaomi Calendar 18.0.2.0 starts and stops its alarm separately from normal reminders.
        Class<?> klaxon = Class.forName("u1.b", false, loader);
        Method play;
        Method stop;
        try {
            play = klaxon.getDeclaredMethod("k", Context.class, MediaPlayer.class);
            stop = klaxon.getDeclaredMethod("m");
        } catch (NoSuchMethodException missing) {
            // 诊断里要能看出是哪个签名没对上（日历小版本改混淆名）。
            throw new ReflectiveOperationException(
                    "klaxon anchor mismatch in " + klaxon.getName()
                            + " (want k(Context,MediaPlayer)+m())", missing);
        }
        Handler main = new Handler(Looper.getMainLooper());
        class Session {
            Context context;
            Intent opened;
            Object activeKlaxon;
            BroadcastReceiver replyReceiver;

            void send(int operation) {
                if (opened == null) return;
                Intent event = new Intent(opened).putExtra("op", operation);
                try {
                    context.sendBroadcast(event, null, BroadcastOptions.makeBasic()
                            .setShareIdentityEnabled(true).toBundle());
                } catch (RuntimeException error) {
                    LinkageDiagnostics.failure("CALENDAR_BROADCAST_FAILED", error);
                    Log.w(TAG, "Could not relay calendar alarm", error);
                }
                if (operation == 2) {
                    opened = null;
                    activeKlaxon = null;
                }
            }

            void open(Context app, Object klaxonInstance) {
                if (opened != null) return;
                context = app.getApplicationContext();
                activeKlaxon = klaxonInstance;
                opened = new Intent(EVENT).setPackage(HOST).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                        .putExtra("id", ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE))
                        .putExtra("token", UUID.randomUUID().toString())
                        .putExtra("born", SystemClock.elapsedRealtime())
                        .putExtra("time", System.currentTimeMillis());
                registerReplyReceiver();
                LinkageDiagnostics.mark("CALENDAR_CAPTURED");
                send(1);
            }

            /**
             * 手表上的「关闭 / 延后」回传到日历进程后在这里落地。日历没有独立的
             * 延后 API，两个动作都以停响（stop 钩子会顺带发 close）收尾。
             */
            void applyWatchAction(int operation) {
                if (opened == null || (operation != 3 && operation != 4)) return;
                Object klaxonInstance = activeKlaxon;
                if (klaxonInstance != null) {
                    try {
                        stop.invoke(klaxonInstance);
                        LinkageDiagnostics.mark("CALENDAR_WATCH_ACTION_APPLIED");
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        LinkageDiagnostics.failure("CALENDAR_WATCH_ACTION_FAILED", error);
                        Log.w(TAG, "Could not stop calendar alarm from watch action", error);
                        send(2);
                    }
                } else {
                    send(2);
                }
            }

            private void registerReplyReceiver() {
                if (replyReceiver != null) return;
                replyReceiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context receiverContext, Intent intent) {
                        // 只认华为健康回传的手表动作（shareIdentity 可得发送方）。
                        if (getSentFromUid() < 10_000 || !HOST.equals(getSentFromPackage())) return;
                        Intent current = opened;
                        if (current == null) return;
                        String token = intent.getStringExtra("token");
                        long born = intent.getLongExtra("born", 0L);
                        if (!current.getStringExtra("token").equals(token)
                                || current.getLongExtra("born", 0L) != born) return;
                        int operation = intent.getIntExtra("op", 0);
                        main.post(() -> applyWatchAction(operation));
                    }
                };
                try {
                    context.registerReceiver(replyReceiver, new IntentFilter(WATCH_ACTION),
                            Context.RECEIVER_EXPORTED);
                    LinkageDiagnostics.mark("CALENDAR_REPLY_READY");
                } catch (RuntimeException error) {
                    replyReceiver = null;
                    LinkageDiagnostics.failure("CALENDAR_REPLY_REGISTER_FAILED", error);
                    Log.w(TAG, "Could not register calendar watch-action receiver", error);
                }
            }
        }
        Session session = new Session();
        framework.hook(play).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object result = chain.proceed();
                    Context app = (Context) chain.getArg(0);
                    MediaPlayer player = (MediaPlayer) chain.getArg(1);
                    if (player.isPlaying()) {
                        Object klaxonInstance = chain.getThisObject();
                        main.post(() -> session.open(app, klaxonInstance));
                    }
                    return result;
                });
        framework.hook(stop).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object result = chain.proceed();
                    main.post(() -> session.send(2));
                    return result;
                });
        LinkageDiagnostics.mark("CALENDAR_READY");
        Log.i(TAG, "Xiaomi Calendar alarm hooks ready");
    }

    public static void installWatchLink(XposedInterface framework, ClassLoader loader)
            throws ReflectiveOperationException {
        Class<?> bridge = loader.loadClass("bridge.watchlink.hyperos.HealthBridge");
        Method install = bridge.getDeclaredMethod("install");
        Method clockEvent = bridge.getDeclaredMethod("clockEvent", Intent.class);
        clockEvent.setAccessible(true);
        java.lang.reflect.Field appField = bridge.getDeclaredField("app");
        appField.setAccessible(true);
        if (Build.VERSION.SDK_INT < 34) return;
        java.lang.reflect.Field activeField = bridge.getDeclaredField("active");
        activeField.setAccessible(true);

        framework.hook(install).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object result = chain.proceed();
                    Object watchLink = chain.getThisObject();
                    Context app = (Context) appField.get(watchLink);
                    app.registerReceiver(new BroadcastReceiver() {
                        private Object calendarSession;

                        @Override public void onReceive(Context context, Intent intent) {
                            if (getSentFromUid() < 10_000 || !CALENDAR.equals(getSentFromPackage())) return;
                            int operation = intent.getIntExtra("op", 0);
                            int id = intent.getIntExtra("id", 0);
                            long born = intent.getLongExtra("born", 0);
                            String token = intent.getStringExtra("token");
                            if (id <= 0 || born <= 0 || token == null || token.length() != 36) return;
                            long age = SystemClock.elapsedRealtime() - born;
                            if (age < 0 || age >= MAX_AGE || (operation != 1 && operation != 2)) return;
                            Intent event = new Intent(CLOCK_EVENT).putExtras(intent)
                                    .putExtra("label", "日历闹钟").putExtra("minutes", 5)
                                    .putExtra("wristtrim.calendar", true);
                            try {
                                Object active = activeField.get(watchLink);
                                if (operation == 1) {
                                    LinkageDiagnostics.mark("CALENDAR_RECEIVED");
                                    if (active != null || !isEnabled(app)) {
                                        LinkageDiagnostics.mark(active != null ? "CALENDAR_SESSION_BUSY" : "CALENDAR_DISABLED");
                                        return;
                                    }
                                    clockEvent.invoke(watchLink, event);
                                    calendarSession = activeField.get(watchLink);
                                    if (calendarSession != null) {
                                        LinkageDiagnostics.mark("CALENDAR_SUBMITTED");
                                        Log.i(TAG, "Calendar alarm submitted to watch");
                                    } else {
                                        LinkageDiagnostics.mark("CALENDAR_SUBMIT_UNCONFIRMED");
                                    }
                                } else if (calendarSession != null && calendarSession == active) {
                                    clockEvent.invoke(watchLink, event);
                                    if (activeField.get(watchLink) == null) {
                                        calendarSession = null;
                                        Log.i(TAG, "Calendar alarm close submitted to watch");
                                    }
                                }
                            } catch (ReflectiveOperationException | RuntimeException error) {
                                LinkageDiagnostics.failure("CALENDAR_RELAY_FAILED", error);
                                Log.w(TAG, "WatchLink could not handle calendar alarm", error);
                            }
                        }
                    }, new IntentFilter(EVENT), Context.RECEIVER_EXPORTED);
                    LinkageDiagnostics.mark("CALENDAR_RECEIVER_READY");
                    Log.i(TAG, "WatchLink calendar receiver ready");
                    return result;
                });
    }

    private static boolean isEnabled(Context app) {
        try {
            Bundle result = SourceSettings.callHost(app, "calendar_config", null, null);
            return result != null && result.getBoolean("enabled");
        } catch (RuntimeException error) {
            Log.w(TAG, "Calendar alarm setting unavailable", error);
            return false;
        }
    }
}
