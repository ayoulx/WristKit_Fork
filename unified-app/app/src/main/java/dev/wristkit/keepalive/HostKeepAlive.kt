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

/**
 * 宿主整包保活（应用侧，Root 拉起）。
 *
 * <p>模块内的 KeepAliveBridge 在 :DaemonService 内守护 :PhoneService；但用户划掉
 * 后台卡片时整个包会被系统杀掉，连 :DaemonService 一起——那时只有应用侧能救。
 * 这里用 AlarmManager 每 5 分钟检查一次（含 doze 放行），宿主进程没了就用 Root
 * 拉起 PhoneService（失败再退到前台服务/启动器，两级兜底）。</p>
 */
object HostKeepAlive {
    private const val ACTION = "dev.wristkit.HOST_KEEPALIVE"
    private const val INTERVAL_MS = 5 * 60_000L
    private const val HOST = "com.huawei.health"
    private const val PHONE_SERVICE = "com.huawei.health/com.huawei.hwservicesmgr.PhoneService"

    /** 在应用启动/开关变化时调用：按开关布置或撤掉闹钟。 */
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
            // 个别 ROM 限制精确闹钟；退到普通闹钟。
            manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS, pi)
        }
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 42, Intent(context, AlarmReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** 系统闹钟接收器：检查宿主 → 必要时 Root 拉起 → 重新布置下一次。 */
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
        // 一级：拉起 :PhoneService（联动命脉）。
        val started = runRoot("am startservice -n $PHONE_SERVICE")
        if (waitAlive()) {
            LinkageDiagnostics.mark("KEEPALIVE_APP_REVIVED")
            return
        }
        // 二级：前台服务方式（部分 ROM 拒绝普通 startservice）。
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

    /** 同步 Root 执行（后台线程使用）。 */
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
