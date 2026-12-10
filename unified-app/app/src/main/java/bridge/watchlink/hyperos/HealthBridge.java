package bridge.watchlink.hyperos;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.RequiresApi;

import dev.wristkit.LinkageDiagnostics;
import dev.wristkit.PlatformProfile;
import dev.wristkit.wristlive.SourceSettings;
import io.github.libxposed.api.XposedInterface;

@RequiresApi(34)
final class HealthBridge {
    private static final String FROM_WATCH = "alarm_clock_msg_from_device";
    private static final String NOTIFICATION_ID = "notification_id";
    private static final String NOTIFY = "com.huawei.synergy.NOTIFY_MSG";

    private final Context app;
    private final ClassLoader loader;
    private final Module module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Wire.Session active;
    private boolean activeCalendar;
    private long lastStart;

    HealthBridge(Module module, Context app, ClassLoader loader) {
        this.module = module;
        this.app = app;
        this.loader = loader;
    }

    void install() throws ReflectiveOperationException {
        Class<?> service = loader.loadClass(Module.HEALTH_SERVICE);
        XposedInterface.HookHandle hook = module.hook(Module.hostMethod(
                service, "onStartCommand", int.class, false, Intent.class, int.class, int.class))
                .intercept(chain -> {
                    Object result = chain.proceed();
                    Intent intent = (Intent) chain.getArg(0);
                    if (intent != null && FROM_WATCH.equals(intent.getAction())) watchAction(intent);
                    return result;
                });
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (Wire.fromSystemClock(this)) clockEvent(intent);
                }
            }, new IntentFilter(Wire.EVENT), Context.RECEIVER_EXPORTED);
            LinkageDiagnostics.mark("CLOCK_RECEIVER_READY");
        } catch (LinkageError | RuntimeException error) {
            hook.unhook();
            throw error;
        }
    }

    private void clockEvent(Intent intent) {
        boolean calendar = intent.getBooleanExtra("wristtrim.calendar", false);
        try {
            Wire.Session session = Wire.Session.read(intent);
            if (session == null) return;
            int operation = intent.getIntExtra("op", 0);
            if (operation == Wire.CLOSE) {
                close(session);
                return;
            }
            if (operation != Wire.OPEN || !session.fresh() || session.born() <= lastStart) return;
            if (!calendar) LinkageDiagnostics.mark("CLOCK_RECEIVED");
            if (!SourceSettings.hostLinkageEnabled(app)) {
                if (!calendar) LinkageDiagnostics.mark("CLOCK_LINKAGE_BLOCKED");
                return;
            }
            long time = intent.getLongExtra("time", 0L);
            int minutes = intent.getIntExtra("minutes", 0);
            if (time <= 0 || minutes < 1 || minutes > 60) return;

            close(active);
            String label = intent.getStringExtra("label");
            Bundle details = new Bundle();
            details.putString("title", label == null || label.isBlank() ? "闹钟" : label);
            details.putLong("time", time);
            details.putInt("snooze_delay", minutes);
            dispatch(session, 0, details);
            active = session;
            activeCalendar = calendar;
            lastStart = session.born();
            main.postDelayed(() -> close(session), Wire.SESSION_MS);
            if (!calendar) LinkageDiagnostics.mark("CLOCK_SUBMITTED");
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure(calendar ? "CALENDAR_RELAY_FAILED" : "CLOCK_RELAY_FAILED", error);
            Log.w(Module.TAG, "Health could not open watch alarm", error);
        }
    }

    private void watchAction(Intent intent) {
        Wire.Session session = active;
        if (session == null) return;
        try {
            if (!session.fresh() || intent.getIntExtra(NOTIFICATION_ID, 0) != session.id()) return;
            int operation;
            switch (intent.getIntExtra("action", 0)) {
                case 1: operation = Wire.SNOOZE; break;
                case 2: operation = Wire.DISMISS; break;
                default: return;
            }
            // 回传目标是持有会话的进程：系统闹钟回时钟包，日历闹钟回日历包。
            // 不能写死小米 deskclock——日历会话的关闭/延后没人接，手表上关不掉。
            String target = activeCalendar
                    ? PlatformProfile.calendarPackage(app)
                    : PlatformProfile.clockPackage(app);
            Wire.send(app, session.message(Wire.REPLY, target, operation));
            LinkageDiagnostics.mark("WATCH_ALARM_ACTION_RECEIVED");
            close(session);
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("CLOCK_WATCH_ACTION_FAILED", error);
            Log.w(Module.TAG, "Health could not relay watch action", error);
        }
    }

    private void close(Wire.Session session) {
        if (session == null || !session.equals(active)) return;
        active = null;
        try {
            dispatch(session, 1, new Bundle());
        } catch (RuntimeException error) {
            LinkageDiagnostics.failure("CLOCK_CLOSE_FAILED", error);
            Log.w(Module.TAG, "Health could not close watch alarm", error);
        }
    }

    private void dispatch(Wire.Session session, int operation, Bundle details) {
        details.putInt(NOTIFICATION_ID, session.id());
        details.putInt("type", operation);
        Intent notification = new Intent(NOTIFY).setComponent(new ComponentName(Module.HEALTH, Module.HEALTH_SERVICE))
                .setIdentifier(session.token() + "-" + operation).putExtra("attribute", details);
        if (app.startService(notification) == null) throw new IllegalStateException("Huawei alarm service unavailable");
    }
}
