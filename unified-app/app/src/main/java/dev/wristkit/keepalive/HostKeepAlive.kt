package dev.wristkit.keepalive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.wristkit.LinkageDiagnostics
import dev.wristkit.wristlive.SourceSettings
import java.util.concurrent.TimeUnit

object HostKeepAlive {
    private const val ACTION = "dev.wristkit.HOST_KEEPALIVE"
    private const val INTERVAL_MS = 5 * 60_000L
    private const val HOST = "com.huawei.health"
    private const val PHONE_SERVICE = "com.huawei.health/com.huawei.hwservicesmgr.PhoneService"

    fun schedule(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(context)
        if (!SourceSettings.isKeepalive(context)) {
            manager.cancel(pi)
            return
        }
        try {
            manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS, pi)
        } catch (_: SecurityException) {
            manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS, pi)
        }
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 42, Intent(context, AlarmReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    class AlarmReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!SourceSettings.isKeepalive(context)) return
            val pending = goAsync()
            Thread {
                try {
                    checkAndRevive(context)
                } catch (error: Throwable) {
                    LinkageDiagnostics.failure("KEEPALIVE_APP_FAILED", error)
                } finally {
                    schedule(context)
                    pending.finish()
                }
            }.start()
        }
    }

    private fun checkAndRevive(context: Context) {
        if (hostAlive()) return
        val started = runRoot("am startservice -n $PHONE_SERVICE")
        if (waitAlive()) {
            LinkageDiagnostics.mark("KEEPALIVE_APP_REVIVED")
            return
        }
        val foreground = runRoot("am start-foreground-service -n $PHONE_SERVICE")
        if (waitAlive()) {
            LinkageDiagnostics.mark("KEEPALIVE_APP_REVIVED_FG")
            return
        }
        LinkageDiagnostics.detail("KEEPALIVE_APP_FAILED", "start=$started fg=$foreground")
    }

    private fun hostAlive(): Boolean =
        runRoot("pidof $HOST").isNullOrBlank().not()

    private fun waitAlive(): Boolean {
        repeat(6) {
            Thread.sleep(400)
            if (hostAlive()) return true
        }
        return false
    }

    private fun runRoot(command: String): String? {
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                process.destroy()
                return null
            }
            output.trim()
        } catch (_: Throwable) {
            null
        }
    }
}
