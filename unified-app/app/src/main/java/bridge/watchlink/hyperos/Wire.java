package bridge.watchlink.hyperos;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import androidx.annotation.RequiresApi;

import dev.wristkit.PlatformProfile;

@RequiresApi(34)
final class Wire {
    static final String EVENT = "bridge.watchlink.hyperos.CLOCK_EVENT";
    static final String REPLY = "bridge.watchlink.hyperos.WATCH_ACTION";
    static final long SESSION_MS = 600_000;
    static final int OPEN = 1;
    static final int CLOSE = 2;
    static final int SNOOZE = 3;
    static final int DISMISS = 4;

    private Wire() {}

    record Session(int id, String token, long born) {
        boolean fresh() {
            long elapsed = SystemClock.elapsedRealtime() - born;
            return elapsed >= 0 && elapsed < SESSION_MS;
        }

        Intent message(String action, String receiver, int operation) {
            return new Intent(action).setPackage(receiver).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra("id", id).putExtra("token", token).putExtra("born", born).putExtra("op", operation);
        }

        static Session read(Intent intent) {
            int id = intent.getIntExtra("id", 0);
            String token = intent.getStringExtra("token");
            long born = intent.getLongExtra("born", 0L);
            return id > 0 && born > 0 && token != null && token.length() == 36
                    ? new Session(id, token, born) : null;
        }
    }

    static void send(Context context, Intent intent) {
        context.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }

    static boolean from(BroadcastReceiver receiver, String sender) {
        return receiver.getSentFromUid() >= 10_000 && sender.equals(receiver.getSentFromPackage());
    }

    /**
     * 发送方是否为系统时钟（小米 {@code com.android.deskclock}）。
     */
    static boolean fromSystemClock(BroadcastReceiver receiver) {
        return receiver.getSentFromUid() >= 10_000
                && PlatformProfile.isSystemClockPackage(receiver.getSentFromPackage());
    }
}
