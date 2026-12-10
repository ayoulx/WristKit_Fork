package dev.wristkit.ui

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.widget.Toast
import dev.wristkit.PlatformProfile
import java.io.File
import java.nio.file.Files

enum class LsposedState {
    ACTIVE,
    MODULE_DISABLED,
    TARGET_NOT_SCOPED,
    MODULE_MISSING,
    NO_ROOT,
    DB_NOT_FOUND
}

data class LsposedCheckResult(
    val state: LsposedState = LsposedState.NO_ROOT,
    val moduleEnabled: Boolean = false,
    val scopedHealth: Boolean = false,
    val scopedNotification: Boolean = false,
    val scopedClock: Boolean = false,
    val scopedCalendar: Boolean = false,
    val headline: String = "尚未检测 LSPosed 作用域",
    val detail: String = "正在向各作用域发起挂载自证…"
) {
    val isCoreReady: Boolean
        get() = state == LsposedState.ACTIVE || (moduleEnabled && scopedHealth)
}

/**
 * Directly modeled on HomeDocks (`com.miui.home.docks.core.Lsposed`):
 * Stages LSPosed's SQLite `modules_config.db` (+ `-wal` / `-shm`) via Root into app cache,
 * verifies SQLite magic header, and queries `modules` & `scope` tables to accurately guide users.
 */
object LsposedProbe {
    private const val MODULE_PKG = "dev.wristkit"
    private const val SCOPE_HEALTH = "com.huawei.health"
    private const val SCOPE_NOTIFICATION = "com.miui.notification"
    private const val SCOPE_CALENDAR = "com.android.calendar"

    /** 系统时钟作用域（小米系）。 */
    private val CLOCK_SCOPES = setOf("com.android.deskclock")

    private val CANDIDATE_DBS = listOf(
        "/data/adb/lspd/config/modules_config.db",
        "/data/adb/lsposed/config/modules_config.db",
        "/data/adb/vector/config/modules_config.db",
        "/data/adb/lspd/config/modules_config_lsposed.db"
    )

    fun check(
        context: Context,
        rootAvailable: Boolean,
        runRootBytes: (String) -> ByteArray?,
        runRootText: (String) -> String?
    ): LsposedCheckResult {
        // 主路径：挂载自证（无 Root）。每个被本模块 hook 的进程都注册了
        // ScopeSelfCheck 应答器，收到应答 = 该作用域确实挂载，比读配置库更硬。
        val pingHealth = dev.wristkit.wristlive.ScopeSelfCheck.queryBlocking(context, SCOPE_HEALTH)
        val pingNotif = dev.wristkit.wristlive.ScopeSelfCheck.queryBlocking(context, SCOPE_NOTIFICATION)
        val pingClock = dev.wristkit.wristlive.ScopeSelfCheck.queryBlocking(context, CLOCK_SCOPES.first())
        val pingCalendar = dev.wristkit.wristlive.ScopeSelfCheck.queryBlocking(context, SCOPE_CALENDAR)
        // 与 Root 读库取并集：自证瞬时失败（进程刚重启、应答器还没挂上）时不误报。
        var dbHealth = false
        var dbNotif = false
        var dbClock = false
        var dbCalendar = false
        if (rootAvailable) {
            val db = runCatching {
                val foundDbPath = findDbPath(runRootText) ?: return@runCatching null
                val stageDir = Files.createTempDirectory(context.cacheDir.toPath(), "lspdb_").toFile()
                val localDb = java.io.File(stageDir, "modules_config.db")
                val dbBytes = runRootBytes("cat '$foundDbPath' 2>/dev/null")
                if (dbBytes == null || !looksLikeSqlite(dbBytes)) {
                    stageDir.delete()
                    return@runCatching null
                }
                localDb.writeBytes(dbBytes)
                val walBytes = runRootBytes("if [ -f '$foundDbPath-wal' ]; then cat '$foundDbPath-wal' 2>/dev/null; fi")
                if (walBytes != null && walBytes.isNotEmpty()) {
                    java.io.File(stageDir, "modules_config.db-wal").writeBytes(walBytes)
                }
                val result = queryWithFallback(
                    localDb,
                    java.io.File(stageDir, "modules_config.db-wal"),
                    java.io.File(stageDir, "modules_config.db-shm"),
                    android.os.Process.myUid() / 100000
                )
                localDb.delete()
                stageDir.delete()
                result
            }.getOrNull()
            if (db != null) {
                dbHealth = db.scopedHealth
                dbNotif = db.scopedNotification
                dbClock = db.scopedClock
                dbCalendar = db.scopedCalendar
            }
        }
        val health = pingHealth || dbHealth
        val notif = pingNotif || dbNotif
        val clock = pingClock || dbClock
        val calendar = pingCalendar || dbCalendar
        if (health) {
            return LsposedCheckResult(
                state = LsposedState.ACTIVE,
                moduleEnabled = true,
                scopedHealth = true,
                scopedNotification = notif,
                scopedClock = clock,
                scopedCalendar = calendar,
                headline = "LSPosed 运行正常",
                detail = buildString {
                    append("挂载自证通过。")
                    append(if (notif) "通知管理✓　" else "通知管理✗　")
                    append(if (clock) "时钟✓　" else "时钟✗　")
                    append(if (calendar) "日历✓" else "日历✗")
                    append("。✗ 的作用域在 LSPosed 里补勾后重启对应应用即可。")
                }
            )
        }

        // 补充路径：自证没通时用 Root 读 LSPosed 配置库，区分「模块没启用」和「没勾作用域」。
        if (!rootAvailable) {
            return LsposedCheckResult(
                state = LsposedState.NO_ROOT,
                headline = "未检测到模块挂载",
                detail = "请在 LSPosed 启用本模块并勾选「华为运动健康」，重启运动健康后重新检测"
            )
        }

        val foundDbPath = findDbPath(runRootText) ?: return LsposedCheckResult(
            state = LsposedState.DB_NOT_FOUND,
            headline = "未找到 LSPosed 配置数据库",
            detail = "请确认已安装并激活 Zygisk / LSPosed（≥ 1.9.2），并在管理器中启用本模块"
        )

        val stageDir = runCatching { Files.createTempDirectory(context.cacheDir.toPath(), "lspdb_").toFile() }
            .getOrElse {
                return LsposedCheckResult(
                    state = LsposedState.DB_NOT_FOUND,
                    headline = "无法准备 LSPosed 配置快照",
                    detail = "请在 LSPosed 管理器中手动核对作用域"
                )
            }
        val localDb = File(stageDir, "modules_config.db")
        val localWal = File(stageDir, "modules_config.db-wal")
        val localShm = File(stageDir, "modules_config.db-shm")

        try {
            localDb.delete()
            localWal.delete()
            localShm.delete()

            val dbBytes = runRootBytes("cat '$foundDbPath' 2>/dev/null")
            if (dbBytes == null || !looksLikeSqlite(dbBytes)) {
                return LsposedCheckResult(
                    state = LsposedState.DB_NOT_FOUND,
                    headline = "无法读取 LSPosed 配置库",
                    detail = "请在 LSPosed 管理器中确认已启用本模块并勾选「华为运动健康」"
                )
            }
            localDb.writeBytes(dbBytes)

            val walBytes = runRootBytes("if [ -f '$foundDbPath-wal' ]; then cat '$foundDbPath-wal' 2>/dev/null; fi")
            if (walBytes != null && walBytes.isNotEmpty()) {
                localWal.writeBytes(walBytes)
            }
            val shmBytes = runRootBytes("if [ -f '$foundDbPath-shm' ]; then cat '$foundDbPath-shm' 2>/dev/null; fi")
            if (shmBytes != null && shmBytes.isNotEmpty()) {
                localShm.writeBytes(shmBytes)
            }

            return queryWithFallback(localDb, localWal, localShm, android.os.Process.myUid() / 100000)
        } catch (_: Throwable) {
            return LsposedCheckResult(
                state = LsposedState.DB_NOT_FOUND,
                headline = "解析 LSPosed 作用域时出错",
                detail = "请手动打开 LSPosed 检查本模块开关与作用域设置"
            )
        } finally {
            localDb.delete()
            localWal.delete()
            localShm.delete()
            stageDir.delete()
        }
    }

    private fun findDbPath(runRootText: (String) -> String?): String? {
        val script = buildString {
            for (p in CANDIDATE_DBS) {
                append("if [ -f '$p' ]; then echo 'FOUND:$p'; exit 0; fi; ")
            }
            append("find /data/adb -maxdepth 4 -name 'modules_config*.db' 2>/dev/null | head -n 1 | sed 's/^/FOUND:/'")
        }
        val out = runRootText(script)?.trim().orEmpty()
        return out.lineSequence()
            .firstOrNull { it.startsWith("FOUND:") }
            ?.removePrefix("FOUND:")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun looksLikeSqlite(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        val header = String(bytes, 0, 15, Charsets.US_ASCII)
        return header == "SQLite format 3"
    }

    private fun queryWithFallback(dbFile: File, walFile: File, shmFile: File, userId: Int): LsposedCheckResult {
        runCatching { return querySqlite(dbFile, userId) }
        // Fallback just like HomeDocks:带 WAL 打不开时移除 WAL 重试主文件
        walFile.delete()
        shmFile.delete()
        return querySqlite(dbFile, userId)
    }

    private fun querySqlite(dbFile: File, userId: Int): LsposedCheckResult {
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val tables = mutableSetOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                while (c.moveToNext()) tables.add(c.getString(0))
            }
            if (!tables.contains("modules")) {
                return LsposedCheckResult(
                    state = LsposedState.DB_NOT_FOUND,
                    headline = "LSPosed 数据库缺少 modules 表",
                    detail = "请手动在 LSPosed 管理器中核对作用域"
                )
            }

            val moduleCols = columnsOf(db, "modules")
            var exists = false
            var enabled = false

            if (moduleCols.contains("enabled")) {
                db.rawQuery(
                    "SELECT enabled FROM modules WHERE module_pkg_name = ? LIMIT 1",
                    arrayOf(MODULE_PKG)
                ).use { c ->
                    if (c.moveToFirst()) {
                        exists = true
                        enabled = c.getInt(0) != 0
                    }
                }
            } else {
                db.rawQuery(
                    "SELECT 1 FROM modules WHERE module_pkg_name = ? LIMIT 1",
                    arrayOf(MODULE_PKG)
                ).use { c ->
                    exists = c.moveToFirst()
                }
                if (exists && tables.contains("modules_state")) {
                    db.rawQuery(
                        "SELECT enabled FROM modules_state WHERE module_pkg_name = ? LIMIT 1",
                        arrayOf(MODULE_PKG)
                    ).use { c ->
                        enabled = if (c.moveToFirst()) c.getInt(0) != 0 else true
                    }
                } else {
                    enabled = exists
                }
            }

            if (!exists) {
                return LsposedCheckResult(
                    state = LsposedState.MODULE_MISSING,
                    headline = "未在 LSPosed 中启用本模块",
                    detail = "LSPosed 模块列表尚未激活本应用，请打开 LSPosed 启用模块并勾选「华为运动健康」"
                )
            }
            if (!enabled) {
                return LsposedCheckResult(
                    state = LsposedState.MODULE_DISABLED,
                    headline = "LSPosed 模块总开关未打开",
                    detail = "模块已在 LSPosed 列表中，但总开关处于关闭状态，请打开后重启运动健康"
                )
            }

            if (!tables.contains("scope")) {
                return LsposedCheckResult(
                    state = LsposedState.DB_NOT_FOUND,
                    headline = "LSPosed 数据库缺少作用域表",
                    detail = "请在 LSPosed 管理器中核对当前用户空间的作用域"
                )
            }
            val scopedApps = mutableSetOf<String>()
            val scopeCols = columnsOf(db, "scope")
            val args = mutableListOf(MODULE_PKG)
            val sql = buildString {
                if ("mid" in scopeCols && "mid" in moduleCols) {
                    append("SELECT s.app_pkg_name FROM scope s JOIN modules m ON s.mid = m.mid WHERE m.module_pkg_name = ?")
                } else {
                    append("SELECT s.app_pkg_name FROM scope s WHERE s.module_pkg_name = ?")
                }
                if ("user_id" in scopeCols) {
                    append(" AND s.user_id = ?")
                    args.add(userId.toString())
                }
            }
            db.rawQuery(sql, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) cursor.getString(0)?.let(scopedApps::add)
            }

            val hasHealth = scopedApps.contains(SCOPE_HEALTH)
            // 来源采集作用域：小米超级岛查「通知管理」（com.miui.notification）。
            val hasNotif = scopedApps.contains(SCOPE_NOTIFICATION)
            val sourceScopeName = "通知管理"
            val hasClock = CLOCK_SCOPES.any { scopedApps.contains(it) }
            val hasCalendar = scopedApps.contains(SCOPE_CALENDAR)

            if (!hasHealth) {
                return LsposedCheckResult(
                    state = LsposedState.TARGET_NOT_SCOPED,
                    moduleEnabled = true,
                    scopedHealth = false,
                    scopedNotification = hasNotif,
                    scopedClock = hasClock,
                    scopedCalendar = hasCalendar,
                    headline = "未勾选「华为运动健康」核心作用域",
                    detail = "请在 LSPosed → 模块 → 作用域 中勾选「华为运动健康」" +
                        "（超级岛来源名单建议同时勾选「通知管理」）"
                )
            }

            val optionalMissing = buildList {
                if (!hasNotif) add(sourceScopeName)
                if (!hasClock && PlatformProfile.supportsAlarmLinkage()) add("时钟")
            }
            val featureHint = if (PlatformProfile.supportsAlarmLinkage()) "实况窗/闹钟同步" else "实况窗同步"
            val detailMsg = if (optionalMissing.isEmpty()) {
                "已完整勾选所需作用域，重启运动健康即可生效"
            } else {
                "核心作用域「华为运动健康」已勾选；如需$featureHint，可按需勾选：${optionalMissing.joinToString("、")}"
            }

            return LsposedCheckResult(
                state = LsposedState.ACTIVE,
                moduleEnabled = true,
                scopedHealth = true,
                scopedNotification = hasNotif,
                scopedClock = hasClock,
                scopedCalendar = hasCalendar,
                headline = "已在 LSPosed 中启用并勾选作用域",
                detail = detailMsg
            )
        }
    }

    private fun columnsOf(db: SQLiteDatabase, table: String): Set<String> {
        val cols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val idx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (idx >= 0) c.getString(idx)?.let { cols.add(it) }
            }
        }
        return cols
    }

    fun openLsposedManager(context: Context) {
        val packages = listOf(
            "org.lsposed.manager",
            "io.github.lsposed.manager",
            "com.sukisu.ultra",
            "me.weishu.kernelsu",
            "com.topjohnwu.magisk"
        )
        for (pkg in packages) {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                runCatching {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                    return
                }
            }
        }
        Toast.makeText(
            context,
            "未检测到独立 LSPosed 管理器图标，请从通知栏寄生管理器或拨号盘打开 LSPosed",
            Toast.LENGTH_LONG
        ).show()
    }
}
