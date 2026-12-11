package dev.wristkit.ui

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object InAppMiuixHost {

    @Volatile
    private var moduleApkPath: String? = null
    private const val LOGO_PATH = "dev/wristkit/app-logo.png"

    @JvmStatic
    fun setModuleApkPath(path: String?) {
        moduleApkPath = path
    }

    /** 宿主内取模块自身资源（R.drawable 等在宿主上下文会解析落空）。 */
    @JvmStatic
    fun moduleResources(context: Context): android.content.res.Resources? {
        val path = moduleApkPath ?: return null
        return runCatching {
            val info = android.content.pm.ApplicationInfo()
            info.packageName = "dev.wristkit"
            info.sourceDir = path
            info.publicSourceDir = path
            context.packageManager.getResourcesForApplication(info)
        }.getOrNull()
    }

    fun loadAppLogo(): Bitmap? {
        InAppMiuixHost::class.java.classLoader?.getResourceAsStream(LOGO_PATH)?.use {
            BitmapFactory.decodeStream(it)?.let { logo -> return logo }
        }
        val path = moduleApkPath ?: return null
        return java.util.zip.ZipFile(path).use { archive ->
            val entry = archive.getEntry(LOGO_PATH) ?: return@use null
            archive.getInputStream(entry).use { BitmapFactory.decodeStream(it) }
        }
    }

    @JvmStatic
    fun openFromHostAbout(activity: Activity) {
        if (isLsposedHost() && runCatching { openStandaloneSettings(activity) }.isSuccess) return
        show(activity, startInSettings = true)
    }

    fun isLsposedHost(): Boolean = dev.wristkit.DiagLogger.framework().startsWith("LSPosed")

    fun openStandaloneSettings(context: Context) {
        val intent = Intent(OPEN_SETTINGS)
            .setClassName(ASSISTANT_PACKAGE, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    @JvmStatic
    @JvmOverloads
    fun show(hostActivity: Activity, startInSettings: Boolean = false) {
        if (hostActivity.isFinishing || hostActivity.isDestroyed) return
        val vmStore = ViewModelStore()
        val vmOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = vmStore
        }

        val dialog = object : ComponentDialog(
            hostActivity,
            android.R.style.Theme_DeviceDefault_NoActionBar
        ) {
            override fun dismiss() {
                super.dismiss()
                vmStore.clear()
            }
        }

        @Suppress("DEPRECATION")
        dialog.window?.let { win ->
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            win.statusBarColor = Color.TRANSPARENT
            win.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                win.setDecorFitsSystemWindows(false)
            }
        }

        dialog.initializeViewTreeOwners()
        dialog.window?.decorView?.setViewTreeViewModelStoreOwner(vmOwner)

        val prefs = hostActivity.getSharedPreferences("assistant_ui_prefs", Context.MODE_PRIVATE)
        val composeView = ComposeView(dialog.context).apply {
            setContent {
                val scope = rememberCoroutineScope()
                var themeMode by remember {
                    val saved = prefs.getString("theme_mode", AppThemeMode.SYSTEM.name)
                    val initial = runCatching { AppThemeMode.valueOf(saved!!) }.getOrDefault(AppThemeMode.SYSTEM)
                    mutableStateOf(initial)
                }
                val dark = when (themeMode) {
                    AppThemeMode.SYSTEM -> isSystemInDarkTheme()
                    AppThemeMode.LIGHT -> false
                    AppThemeMode.DARK -> true
                }
                MiuixTheme(colors = if (dark) darkColorScheme() else lightColorScheme()) {
                    AssistantApp(
                        themeMode = themeMode,
                        onChangeTheme = { next ->
                            themeMode = next
                            prefs.edit().putString("theme_mode", next.name).apply()
                        },
                        onCloseHost = { dialog.dismiss() },
                        startInSettings = startInSettings,
                        customBackupHandler = { currentState, currentTheme ->
                            scope.launch {
                                val fileName = "腕刻备份_" +
                                    SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".json"
                                val json = ConfigStore.exportFullBackupJson(hostActivity, currentState, currentTheme)
                                val savedPath = writeFileToDownloads(
                                    hostActivity,
                                    fileName,
                                    "application/json",
                                    json
                                )
                                Toast.makeText(
                                    hostActivity,
                                    if (savedPath != null) "已备份至 Download/$fileName" else "备份导出失败",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        customImportHandler = { currentState, onImported ->
                            scope.launch {
                                val raw = readLatestBackupFromDownloads(hostActivity)
                                if (raw.isNullOrBlank()) {
                                    Toast.makeText(
                                        hostActivity,
                                        "未在 Download 目录找到备份文件",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    return@launch
                                }
                                val (ok, nextState, restoredTheme) =
                                    ConfigStore.importBackupJson(hostActivity, currentState, raw)
                                if (ok) {
                                    onImported(nextState, restoredTheme)
                                    Toast.makeText(hostActivity, "已从 Download 恢复最新备份", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(hostActivity, "备份文件格式无效", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        customExportLogHandler = {
                            scope.launch {
                                val fileName = "腕刻诊断日志_" +
                                    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".txt"
                                val report = ConfigStore.collectDiagnosticReport(hostActivity)
                                val savedPath = writeFileToDownloads(
                                    hostActivity,
                                    fileName,
                                    "text/plain",
                                    report
                                )
                                Toast.makeText(
                                    hostActivity,
                                    if (savedPath != null) "诊断日志已导出至 Download/$fileName" else "导出诊断日志失败",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                }
            }
        }

        dialog.setContentView(
            composeView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        dialog.show()
    }

    private suspend fun writeFileToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        content: String
    ): String? = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use {
                        it.write(content.toByteArray(Charsets.UTF_8))
                        it.flush()
                    }
                    return@withContext fileName
                }
            }
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val out = File(dir, fileName)
            out.writeText(content, Charsets.UTF_8)
            out.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun readLatestBackupFromDownloads(context: Context): String? =
        withContext(Dispatchers.IO) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME)
                    val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                    resolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        projection,
                        "(${MediaStore.Downloads.DISPLAY_NAME} LIKE ? OR ${MediaStore.Downloads.DISPLAY_NAME} LIKE ? OR ${MediaStore.Downloads.DISPLAY_NAME} LIKE ?)",
                        arrayOf("腕刻备份_%.json", "腕带备份_%.json", "运动健康助手备份_%.json"),
                        sortOrder
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val id = cursor.getLong(0)
                            val uri = android.content.ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                id
                            )
                            return@withContext resolver.openInputStream(uri)
                                ?.bufferedReader(Charsets.UTF_8)
                                ?.use { it.readText() }
                        }
                    }
                }
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val latest = dir.listFiles { _, name ->
                    name.endsWith(".json") && listOf("腕刻备份_", "腕带备份_", "运动健康助手备份_").any(name::startsWith)
                }?.maxByOrNull { it.lastModified() }
                latest?.readText(Charsets.UTF_8)
            } catch (_: Throwable) {
                null
            }
        }
}
