package dev.wristkit.ui

import android.content.ClipData
import android.content.ComponentName
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import dev.wristkit.PlatformProfile
import dev.wristkit.ui.glass.LiquidGlassBarView
import dev.wristkit.wristlive.SourceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperDropdown
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val PREF_ONBOARDING_ACK = "onboarding_ack_v260"
private const val PREF_UI_STYLE = "ui_style"
internal const val OPEN_SETTINGS = "dev.wristkit.OPEN_SETTINGS"
internal const val ASSISTANT_PACKAGE = "dev.wristkit"
private const val LAUNCHER_ALIAS = "$ASSISTANT_PACKAGE.Launcher"

private enum class AssistantUiStyle(val label: String) {
    GLASS("液态玻璃"), MIUIX("Miuix")
}

private enum class DetailsPage {
    ISLAND_SOURCES,
    LOGS,
    ABOUT
}

class MainActivity : ComponentActivity() {
    private var settingsRequests by mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == OPEN_SETTINGS) settingsRequests++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == OPEN_SETTINGS) settingsRequests++
        enableEdgeToEdge()
        // 打开界面即把最新配置广播给宿主进程（包可见性受限时广播是可靠的下发通道）；
        // 设置项变更时 SourceSettings 的 setter 也会再推一次。
        // ensureDefaults：首次运行给常用应用（时钟/外卖/打车）预勾选，之后尊重用户改动。
        runCatching {
            dev.wristkit.wristlive.SourceSettings.ensureDefaults(this)
            dev.wristkit.wristlive.SourceSettings.pushConfig(this)
        }
        val prefs = getSharedPreferences("assistant_ui_prefs", Context.MODE_PRIVATE)
        setContent {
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
                StandaloneAssistantHost(
                    settingsRequests = settingsRequests,
                    themeMode = themeMode,
                    onChangeTheme = { next ->
                        themeMode = next
                        prefs.edit().putString("theme_mode", next.name).apply()
                    }
                )
            }
        }
    }
}

@Composable
private fun StandaloneAssistantHost(
    settingsRequests: Int,
    themeMode: AppThemeMode,
    onChangeTheme: (AppThemeMode) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var latestState by remember { mutableStateOf(UnifiedConfigState()) }
    var stateUpdater by remember { mutableStateOf<((UnifiedConfigState, AppThemeMode?) -> Unit)?>(null) }

    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val json = ConfigStore.exportFullBackupJson(context, latestState, themeMode)
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } != null
                    }.getOrDefault(false)
                }
                Toast.makeText(
                    context,
                    if (ok) "已导出配置备份" else "导出备份失败",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                            it.readText()
                        }
                    }.getOrNull()
                }
                if (raw.isNullOrBlank()) {
                    Toast.makeText(context, "读取备份文件失败", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val (ok, nextState, restoredTheme) = ConfigStore.importBackupJson(context, latestState, raw)
                if (ok) {
                    stateUpdater?.invoke(nextState, restoredTheme)
                    Toast.makeText(context, "已导入并应用配置", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "导入失败，请确认文件格式或权限", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val diagLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val report = ConfigStore.collectDiagnosticReport(context)
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(report.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } != null
                    }.getOrDefault(false)
                }
                Toast.makeText(
                    context,
                    if (ok) "已导出诊断日志" else "导出诊断日志失败",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    AssistantApp(
        themeMode = themeMode,
        onChangeTheme = onChangeTheme,
        onCloseHost = null,
        settingsRequests = settingsRequests,
        customBackupHandler = { currentState, _ ->
            latestState = currentState
            val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            backupLauncher.launch("腕刻备份_$ts.json")
        },
        customImportHandler = { currentState, onImported ->
            latestState = currentState
            stateUpdater = onImported
            importLauncher.launch(arrayOf("application/json", "*/*"))
        },
        customExportLogHandler = {
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            diagLogLauncher.launch("腕刻诊断日志_$ts.txt")
        }
    )
}

@Composable
fun AssistantApp(
    themeMode: AppThemeMode,
    onChangeTheme: (AppThemeMode) -> Unit,
    onCloseHost: (() -> Unit)? = null,
    startInSettings: Boolean = false,
    settingsRequests: Int = 0,
    customBackupHandler: (UnifiedConfigState, AppThemeMode) -> Unit,
    customImportHandler: (UnifiedConfigState, (UnifiedConfigState, AppThemeMode?) -> Unit) -> Unit,
    customExportLogHandler: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiPrefs = remember { context.getSharedPreferences("assistant_ui_prefs", Context.MODE_PRIVATE) }

    val hostSettings = onCloseHost != null
    val pageOrder = remember(hostSettings) { if (hostSettings) listOf(0, 1, 3) else listOf(0, 1, 2, 3) }
    val firstPage = if (startInSettings || settingsRequests > 0) pageOrder.lastIndex else 0
    val pagerState = rememberPagerState(initialPage = firstPage, pageCount = { pageOrder.size })
    var selectedTab by remember { mutableIntStateOf(firstPage) }
    var uiStyle by remember(uiPrefs) {
        val saved = uiPrefs.getString(PREF_UI_STYLE, AssistantUiStyle.GLASS.name)
        mutableStateOf(AssistantUiStyle.entries.firstOrNull { it.name == saved } ?: AssistantUiStyle.GLASS)
    }
    val launcherAlias = remember { ComponentName(ASSISTANT_PACKAGE, LAUNCHER_ALIAS) }
    val ownLauncher = context.packageName == ASSISTANT_PACKAGE
    var launcherHidden by remember(context) {
        mutableStateOf(ownLauncher && context.packageManager.getComponentEnabledSetting(launcherAlias) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }
    var selectedTrimPage by remember { mutableIntStateOf(0) }
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }
    var state by remember { mutableStateOf(UnifiedConfigState(loading = true, statusMessage = "检测中…")) }

    val showOnboarding = remember { mutableStateOf(false) }
    var autoPromptedThisSession by remember { mutableStateOf(false) }
    var checkingHealth by remember { mutableStateOf(false) }

    var showDetails by remember { mutableStateOf(false) }
    var detailsPage by remember { mutableStateOf(DetailsPage.ABOUT) }
    val detailsTransition = remember { MutableTransitionState(false) }
    detailsTransition.targetState = showDetails
    val detailsVisible = detailsTransition.currentState || detailsTransition.targetState

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage to pagerState.isScrollInProgress }
            .collect { (page, scrolling) -> if (!scrolling) selectedTab = page }
    }

    val navigateToTab: (Int) -> Unit = { index ->
        if (!showOnboarding.value && !detailsVisible) {
            selectedTab = index
            scope.launch {
                val pageSize = pagerState.layoutInfo.pageSize.toFloat()
                val pageSpacing = pagerState.layoutInfo.pageSpacing.toFloat()
                if (pageSize <= 0f) {
                    pagerState.scrollToPage(index)
                } else {
                    val currentPos = pagerState.currentPage + pagerState.currentPageOffsetFraction
                    val delta = index - currentPos
                    if (kotlin.math.abs(delta) >= 0.001f) {
                        val duration = (kotlin.math.abs(delta) * 150f).coerceAtLeast(200f).toInt()
                        pagerState.animateScrollBy(
                            value = delta * (pageSize + pageSpacing),
                            animationSpec = tween(durationMillis = duration, easing = FastOutSlowInEasing)
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(settingsRequests) {
        if (settingsRequests > 0) {
            showDetails = false
            pagerState.scrollToPage(pageOrder.lastIndex)
            selectedTab = pageOrder.lastIndex
        }
    }

    BackHandler(enabled = !showOnboarding.value && !detailsVisible && selectedTab != 0) {
        navigateToTab(0)
    }

    val refreshAll: (Boolean) -> Unit = { showToast ->
        scope.launch {
            state = state.copy(loading = true)
            val loaded = ConfigStore.load(context)
            state = loaded
            if (!autoPromptedThisSession) {
                autoPromptedThisSession = true
                val acked = uiPrefs.getBoolean(PREF_ONBOARDING_ACK, false)
                val hasBlocker = !loaded.canWrite || !loaded.hostInstalled ||
                    (!loaded.inProcessMode && (!loaded.lsposed.isCoreReady
                        || loaded.hookStatus !in setOf("ready", "paused")))
                if (!acked || hasBlocker) {
                    showOnboarding.value = true
                }
            }
            if (showToast) {
                Toast.makeText(context, "已完成状态检测", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        // 应用启动即布置宿主保活闹钟（开关关闭时内部会自动撤掉）。
        dev.wristkit.keepalive.HostKeepAlive.schedule(context)
        refreshAll(false)
    }

    val navItems = remember(pageOrder) {
        val allItems = listOf(
            NavigationItem("首页", iconHome()),
            NavigationItem("净化", iconTrim()),
            NavigationItem("联动", iconWatchOutline()),
            NavigationItem("设置", iconSettings())
        )
        pageOrder.map(allItems::get)
    }

    val onSetTargets: (List<SwitchTarget>, Boolean) -> Unit = { targets, checked ->
        scope.launch {
            state = ConfigStore.setTargets(context, state, targets, checked)
        }
    }

    val glass = uiStyle == AssistantUiStyle.GLASS
    val backdropRoot = LocalView.current
    val backdrop = rememberGraphicsLayer()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val backdropRenderer: (android.graphics.Canvas) -> Unit = remember(backdrop, density, layoutDirection) {
        val drawScope = CanvasDrawScope()
        val renderer: (android.graphics.Canvas) -> Unit = { canvas ->
            drawScope.draw(density, layoutDirection, Canvas(canvas), backdrop.size.toSize()) {
                drawLayer(backdrop)
            }
        }
        renderer
    }
    var glassBar by remember { mutableStateOf<LiquidGlassBarView?>(null) }
    val isPageDragged by pagerState.interactionSource.collectIsDraggedAsState()
    val overlayClearance = if (glass) glassBarHeight + 12.dp else 0.dp
    val scrollBackdrop = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed != Offset.Zero) glassBar?.refreshBackdrop()
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(glassBar, pagerState) {
        val bar = glassBar ?: return@LaunchedEffect
        snapshotFlow { (pagerState.currentPage + pagerState.currentPageOffsetFraction) to isPageDragged }
            .collect { (progress, dragged) ->
                if (dragged) bar.setPageSwipeProgress(progress) else bar.refreshBackdrop()
            }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!glass) {
                    NavigationBar {
                        navItems.forEachIndexed { index, item ->
                            NavigationBarItem(
                                selected = index == selectedTab,
                                onClick = { navigateToTab(index) },
                                icon = item.icon,
                                label = item.label
                            )
                        }
                    }
                }
            }
        ) { paddingValues ->
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = pageOrder.lastIndex,
                userScrollEnabled = !showOnboarding.value && !detailsVisible,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues)
                    .then(if (glass) Modifier.nestedScroll(scrollBackdrop).drawWithContent {
                        backdrop.record { this@drawWithContent.drawContent() }
                        drawLayer(backdrop)
                    } else Modifier)
            ) { page ->
                when (pageOrder[page]) {
                    0 -> CollapsingPage(
                        title = "腕刻",
                        onBack = onCloseHost,
                        extraBottomPadding = overlayClearance
                    ) { insets, scrollModifier ->
                        HomeTabScreen(
                            insets = insets,
                            scrollModifier = scrollModifier,
                            state = state,
                            onSetTargets = onSetTargets,
                            onOpenLinkage = if (hostSettings) null else ({ navigateToTab(2) }),
                            onOpenGuide = { showOnboarding.value = true },
                            onRefresh = { refreshAll(true) }
                        )
                    }

                    1 -> CollapsingPage(
                        title = "净化",
                        onBack = onCloseHost,
                        extraBottomPadding = overlayClearance
                    ) { insets, scrollModifier ->
                        TrimTabScreen(
                            insets = insets,
                            scrollModifier = scrollModifier,
                            selectedPage = selectedTrimPage,
                            onSelectPage = { selectedTrimPage = it },
                            expandedGroups = expandedGroups,
                            state = state,
                            onSetTargets = onSetTargets
                        )
                    }

                    2 -> CollapsingPage(
                        title = "手表联动",
                        onBack = onCloseHost,
                        extraBottomPadding = overlayClearance
                    ) { insets, scrollModifier ->
                        LinkageTabScreen(
                            insets = insets,
                            scrollModifier = scrollModifier,
                            state = state,
                            onOpenIslandSources = {
                                detailsPage = DetailsPage.ISLAND_SOURCES
                                showDetails = true
                            },
                            onSetTargets = onSetTargets,
                            // 开关类操作只触碰轻状态：全量 refreshAll 会重跑
                            // Root 探测与 LSPosed 检测（几秒的「正在检查 Root 权限」）。
                            onRefreshState = { state = state.copy(loading = false) }
                        )
                    }

                    else -> CollapsingPage(
                        title = "设置",
                        onBack = onCloseHost,
                        extraBottomPadding = overlayClearance
                    ) { insets, scrollModifier ->
                        SettingsTabScreen(
                            insets = insets,
                            scrollModifier = scrollModifier,
                            themeMode = themeMode,
                            onChangeTheme = onChangeTheme,
                            uiStyle = uiStyle,
                            onChangeStyle = { style ->
                                uiStyle = style
                                uiPrefs.edit().putString(PREF_UI_STYLE, style.name).apply()
                            },
                            launcherHidden = launcherHidden.takeIf { ownLauncher },
                            onChangeLauncherHidden = { hidden ->
                                runCatching {
                                    context.packageManager.setComponentEnabledSetting(
                                        launcherAlias,
                                        if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                                        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                                        PackageManager.DONT_KILL_APP
                                    )
                                    launcherHidden = hidden
                                }.onFailure {
                                    Toast.makeText(context, "无法切换桌面图标", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onOpenStandalone = if (hostSettings && InAppMiuixHost.isLsposedHost()) ({
                                runCatching { InAppMiuixHost.openStandaloneSettings(context) }.onFailure {
                                    Toast.makeText(context, "未安装腕刻独立模块", Toast.LENGTH_SHORT).show()
                                }
                            }) else null,
                            state = state,
                            onSaveConfig = {
                                scope.launch {
                                    val (ok, updated) = ConfigStore.saveAll(context, state)
                                    state = updated
                                    Toast.makeText(
                                        context,
                                        if (ok) "设置已保存生效" else "保存失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onResetDefaults = {
                                scope.launch {
                                    val (ok, resetState) = ConfigStore.resetDefaultRules(context, state)
                                    state = resetState
                                    Toast.makeText(
                                        context,
                                        if (ok) "已恢复默认精简规则" else "恢复默认失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onBackupConfig = { customBackupHandler(state, themeMode) },
                            onImportConfig = {
                                customImportHandler(state) { nextState, restoredTheme ->
                                    state = nextState
                                    if (restoredTheme != null) onChangeTheme(restoredTheme)
                                }
                            },
                            onOpenGuide = { showOnboarding.value = true },
                            checkingHealth = checkingHealth,
                            onRunHealthCheck = {
                                if (!checkingHealth) {
                                    scope.launch {
                                        checkingHealth = true
                                        try {
                                            val saved = ConfigStore.runHealthCheckAndExport(context)
                                            Toast.makeText(
                                                context, if (saved == null) "体检报告保存失败" else "体检报告已保存到$saved",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        } finally {
                                            checkingHealth = false
                                        }
                                    }
                                }
                            },
                            onOpenLogs = {
                                detailsPage = DetailsPage.LOGS
                                showDetails = true
                            },
                            onOpenAbout = {
                                detailsPage = DetailsPage.ABOUT
                                showDetails = true
                            }
                        )
                    }
                }
            }
        }

        if (glass) {
            GlassNavigation(
                pages = pageOrder,
                selected = selectedTab,
                backdropRoot = backdropRoot,
                renderer = backdropRenderer,
                onBarChanged = { glassBar = it },
                onSelect = navigateToTab,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        AnimatedVisibility(
            visibleState = detailsTransition,
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut()
        ) {
            when (detailsPage) {
                DetailsPage.ISLAND_SOURCES -> SuperIslandSourcesSubPage(
                    onBack = {
                        showDetails = false
                        refreshAll(false)
                    }
                )
                DetailsPage.LOGS -> LogsSubPage(
                    onExportFile = customExportLogHandler,
                    onBack = { showDetails = false }
                )
                DetailsPage.ABOUT -> AboutSubPage(
                    onBack = { showDetails = false }
                )
            }
        }

        OnboardingCheckDialog(
            showState = showOnboarding,
            state = state,
            onRefresh = { refreshAll(false) },
            onAcknowledge = {
                uiPrefs.edit().putBoolean(PREF_ONBOARDING_ACK, true).apply()
                showOnboarding.value = false
            }
        )

        // 联动 Beta 确认弹窗挂根层：遮罩要盖住标题栏与底栏。
        LinkageBetaDialog(
            show = LinkageBetaGate.show.value,
            onCancel = { LinkageBetaGate.show.value = false },
            onConfirm = {
                LinkageBetaGate.show.value = false
                LinkageBetaGate.onConfirm()
            }
        )
    }
}

// =========================================================================
// Tab 0: 首页（对标 腕镜状态大卡 + HomeDocks 开关/权限横幅/重启按钮 一体卡片）
// =========================================================================

@Composable
private fun HomeTabScreen(
    insets: PaddingValues,
    scrollModifier: Modifier,
    state: UnifiedConfigState,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit,
    onOpenLinkage: (() -> Unit)?,
    onOpenGuide: () -> Unit,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val globalTarget = remember { SwitchTarget.Layout("enabled", defaultEnabled = true) }
    val globalEnabled = ConfigStore.isTargetChecked(state, globalTarget)

    var restartingHealth by remember { mutableStateOf(false) }
    var restartingClock by remember { mutableStateOf(false) }

    val lsp = state.lsposed
    val coreReady = !state.loading && state.canWrite && state.hostInstalled &&
        (state.inProcessMode || lsp.isCoreReady)
    val permsOk = state.healthNotificationListenerEnabled &&
        (state.dndPolicyGranted || !PlatformProfile.supportsDndLinkage())

    val heroTitle = when {
        state.loading -> "正在检测"
        !state.hostInstalled -> "未安装运动健康"
        !state.canWrite -> "Root 未授权"
        !state.inProcessMode && !lsp.isCoreReady -> "待配置作用域"
        !globalEnabled -> "精简已暂停"
        !state.inProcessMode && state.hookStatus == "failed" -> "模块初始化失败"
        !state.inProcessMode && state.hookStatus == "partial" -> "部分功能初始化失败"
        // 轨迹里的 HOOK 标记会被轮转/清理，读不到不等于没挂载：作用域自证通过
        // （ping 有应答）就是实打实的挂载证据。
        !state.inProcessMode && state.hookStatus.isEmpty() && lsp.isCoreReady -> "运行正常"
        else -> "运行正常"
    }

    val heroSubtitle = when {
        !state.hostInstalled -> "请先安装官方版华为运动健康"
        state.hostVersionMatched -> "华为运动健康 ${state.hostVersionName}"
        else -> "华为运动健康 ${state.hostVersionName}（兼容模式）"
    }

    val heroBottom = buildString {
        append("应用版本 ${ConfigStore.APP_VERSION_NAME}")
        if (state.statusMessage.isNotBlank()) {
            append("  ")
            append(state.statusMessage)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(insets)
            .overScrollVertical()
            .then(scrollModifier),
        contentPadding = pageContentPadding(insets),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "status_header") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = heroTitle,
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = heroSubtitle,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Text(
                    text = heroBottom,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }

        item(key = "status_label") {
            SmallTitle(text = "状态", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }

        item(key = "status_group") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                StatusDotRow(
                    title = if (state.inProcessMode) "宿主内置直连模式" else "Root 权限",
                    detail = when {
                        state.inProcessMode -> "进程内直连可直接保存生效"
                        state.rootAvailable -> "支持写入配置并重启运动健康生效"
                        else -> "需要 Root 权限写入配置并重启运动健康"
                    },
                    ok = state.canWrite,
                    actionLabel = if (state.canWrite) null else "重新检测",
                    onAction = if (state.canWrite) null else onRefresh
                )
                if (!state.inProcessMode) {
                    ThinDivider()
                    StatusDotRow(
                        title = if (lsp.isCoreReady) "LSPosed 作用域" else lsp.headline,
                        detail = if (lsp.isCoreReady) {
                            buildString {
                                append("运动健康✓")
                                append(if (lsp.scopedNotification) "  通知管理✓" else "  通知管理未勾")
                                if (PlatformProfile.supportsAlarmLinkage()) {
                                    append(if (lsp.scopedClock) "  时钟✓" else "  时钟未勾")
                                }
                            }
                        } else {
                            "请在 LSPosed 中启用本模块并勾选运动健康"
                        },
                        ok = lsp.isCoreReady,
                        actionLabel = if (lsp.isCoreReady) "重新检测" else "去设置",
                        onAction = {
                            if (lsp.isCoreReady) onRefresh() else LsposedProbe.openLsposedManager(context)
                        }
                    )
                }
                if (onOpenLinkage != null) {
                    ThinDivider()
                    StatusDotRow(
                        title = if (permsOk) {
                            if (PlatformProfile.supportsDndLinkage()) "实况窗与勿扰权限" else "实况窗权限"
                        } else {
                            "通知使用权或勿扰权限缺失"
                        },
                        detail = if (permsOk) {
                            if (PlatformProfile.supportsDndLinkage()) "可接收通知，可控制手机勿扰" else "可接收通知，实况窗正常同步"
                        } else {
                            if (PlatformProfile.supportsDndLinkage()) {
                                "实况窗与勿扰联动需要通知使用权及勿扰控制权限"
                            } else {
                                "实况窗同步需要开启华为运动健康的通知使用权"
                            }
                        },
                        ok = permsOk,
                        actionLabel = if (permsOk) {
                            null
                        } else if (state.rootAvailable) {
                            "一键修复"
                        } else {
                            "去开启"
                        },
                        onAction = if (permsOk) {
                            null
                        } else {
                            {
                                if (state.rootAvailable) {
                                    scope.launch {
                                        ConfigStore.repairAllPermissionsViaRoot(context)
                                        onRefresh()
                                    }
                                } else {
                                    onOpenGuide()
                                }
                            }
                        }
                    )
                }
            }
        }

        item(key = "action_label") {
            SmallTitle(text = "操作", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }

        item(key = "action_group") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                SuperSwitch(
                    title = "启用模块",
                    summary = if (globalEnabled) {
                        "已开启，运动健康加载精简规则"
                    } else {
                        "已关闭，运动健康会还原为官方界面"
                    },
                    checked = globalEnabled,
                    enabled = state.canWrite,
                    onCheckedChange = { onSetTargets(listOf(globalTarget), it) }
                )
                ThinDivider()
                NavRow(
                    title = if (restartingHealth) "正在重启…" else "重启运动健康",
                    detail = when {
                        !state.canWrite -> "请先授予 Root 权限"
                        !state.hostInstalled -> "未安装华为运动健康"
                        else -> "让界面精简与联动改动生效"
                    },
                    enabled = state.canWrite && state.hostInstalled && !restartingHealth,
                    onClick = {
                        scope.launch {
                            restartingHealth = true
                            ConfigStore.saveAll(context, state)
                            val (_, msg) = ConfigStore.restartHealthWithDetail(context)
                            restartingHealth = false
                            if (!state.inProcessMode) {
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                )
                if (onOpenLinkage != null && PlatformProfile.supportsAlarmLinkage()) {
                    ThinDivider()
                    NavRow(
                        title = if (restartingClock) "正在重启…" else "重启系统时钟",
                        detail = if (state.rootAvailable && state.deskClockInstalled) {
                            "让闹钟同步改动生效"
                        } else if (!state.deskClockInstalled) {
                            "未检测到系统时钟"
                        } else {
                            "需要 Root 权限"
                        },
                        enabled = state.rootAvailable && state.deskClockInstalled && !restartingClock,
                        onClick = {
                            scope.launch {
                                restartingClock = true
                                val (_, msg) = ConfigStore.restartDeskClockWithDetail()
                                restartingClock = false
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        }
        if (onOpenLinkage != null) {
            item(key = "linkage_title") {
                SmallTitle(
                    text = "手表联动",
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 2.dp)
                )
            }
            item(key = "linkage_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperArrow(
                        title = "手表联动设置",
                        summary = "在联动页打开总开关后使用",
                        onClick = onOpenLinkage
                    )
                }
            }
        }
    }
}

// =========================================================================
// Tab 1: 界面（完整保留 v2.4.2 简洁分组与总开关逻辑 + Miuix 蓝色选中底色 + 零灰色分割线）
// =========================================================================

@Composable
private fun TrimTabScreen(
    insets: PaddingValues,
    scrollModifier: Modifier,
    selectedPage: Int,
    onSelectPage: (Int) -> Unit,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    val pages = remember { listOf("今日", "运动", "设备", "我的", "底栏", "进程", "任务") }
    val globalEnabled = state.canWrite && (state.layoutSwitches["enabled"] ?: true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                top = insets.calculateTopPadding() + 6.dp
            )
    ) {
        MiuixBlueTabRow(
            tabs = pages,
            selectedIndex = selectedPage,
            onSelected = onSelectPage,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        when (selectedPage) {
            0 -> InlineSectionList(
                sections = ConfigStore.todaySections,
                scrollModifier = scrollModifier,
                bottomPadding = insets.calculateBottomPadding(),
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = globalEnabled,
                onSetTargets = onSetTargets
            )

            1 -> InlineSportList(
                scrollModifier = scrollModifier,
                bottomPadding = insets.calculateBottomPadding(),
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = globalEnabled,
                onSetTargets = onSetTargets
            )

            2 -> InlineSectionList(
                sections = ConfigStore.deviceSections,
                scrollModifier = scrollModifier,
                bottomPadding = insets.calculateBottomPadding(),
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = globalEnabled,
                onSetTargets = onSetTargets
            )

            3 -> InlineSectionList(
                sections = ConfigStore.mineSections,
                scrollModifier = scrollModifier,
                bottomPadding = insets.calculateBottomPadding(),
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = globalEnabled,
                onSetTargets = onSetTargets
            )

            4 -> InlineSectionList(
                sections = ConfigStore.bottomNavSections,
                scrollModifier = scrollModifier,
                bottomPadding = insets.calculateBottomPadding(),
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = globalEnabled,
                onSetTargets = onSetTargets
            )

            5 -> PurgeProcessTab(scrollModifier, insets.calculateBottomPadding())
            6 -> PurgeTaskTab(scrollModifier, insets.calculateBottomPadding())
            else -> InlineSectionList(
                sections = ConfigStore.bottomNavSections,
                scrollModifier = scrollModifier,
                bottomPadding = insets.calculateBottomPadding(),
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = globalEnabled,
                onSetTargets = onSetTargets
            )
        }
    }
}

// —— 净化：进程 / 任务（移植自 HyperWatchLink 运动健康净化，开关默认全关）——

@Composable
private fun PurgeProcessTab(scrollModifier: Modifier, bottomPadding: Dp) {
    val context = LocalContext.current
    var keepalive by remember {
        mutableStateOf(SourceSettings.isKeepalive(context))
    }
    var releaseMain by remember {
        mutableStateOf(SourceSettings.getPurgeSwitch(context, "purge.release_main"))
    }
    var releaseOnTaskRemoved by remember {
        mutableStateOf(SourceSettings.getPurgeSwitch(context, "purge.release_on_task_removed"))
    }
    LazyColumn(
        modifier = scrollModifier.fillMaxSize().overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                SuperSwitch(
                    title = "保活华为运动健康",
                    summary = "守护 :PhoneService，被杀后自动拉起；与进程净化不冲突（净化只动主界面进程）",
                    checked = keepalive,
                    onCheckedChange = {
                        keepalive = it
                        SourceSettings.setKeepalive(context, it)
                        dev.wristkit.keepalive.HostKeepAlive.schedule(context)
                    }
                )
                SuperSwitch(
                    title = "释放闲置主进程",
                    summary = "后台空闲时自动释放主进程，保留进行中的运动与活跃服务",
                    checked = releaseMain,
                    onCheckedChange = {
                        releaseMain = it
                        SourceSettings.setPurgeSwitch(context, "purge.release_main", it)
                    }
                )
                SuperSwitch(
                    title = "退后台彻底净化",
                    summary = "切后台、锁屏或划卡后释放辅助进程；运动记录、固件升级或传输时请保持前台",
                    checked = releaseOnTaskRemoved,
                    onCheckedChange = {
                        releaseOnTaskRemoved = it
                        SourceSettings.setPurgeSwitch(context, "purge.release_on_task_removed", it)
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
            SmallTitle(text = "说明")
            SectionCard {
                Text(
                    text = "后台仅保留 :PhoneService 与 :DaemonService（手表同步与通知监听）。" +
                        "修改开关后需停止运动健康生效（建议重启手机）。" +
                        "宿主基线 17.0.10.330，其他版本按接口逐项检查兼容。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

@Composable
private fun PurgeTaskTab(scrollModifier: Modifier, bottomPadding: Dp) {
    val context = LocalContext.current
    var disableMonitors by remember {
        mutableStateOf(SourceSettings.getPurgeSwitch(context, "purge.disable_monitors"))
    }
    var disableTelemetry by remember {
        mutableStateOf(SourceSettings.getPurgeSwitch(context, "purge.disable_telemetry"))
    }
    var trimSdks by remember {
        mutableStateOf(SourceSettings.getPurgeSwitch(context, "purge.trim_startup_sdks"))
    }
    var throttlePeriodic by remember {
        mutableStateOf(SourceSettings.getPurgeSwitch(context, "purge.throttle_periodic"))
    }
    var cloudHours by remember {
        mutableIntStateOf(SourceSettings.getPurgeHours(context, "purge.cloud_hours", 6))
    }
    var tokenHours by remember {
        mutableIntStateOf(SourceSettings.getPurgeHours(context, "purge.token_hours", 1))
    }
    LazyColumn(
        modifier = scrollModifier.fillMaxSize().overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        item {
            SmallTitle(text = "任务精简")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                SuperSwitch(
                    title = "关闭监控与启动冗余",
                    summary = "停用性能/ANR 监控、日志上传、广告预加载及自动更新检查",
                    checked = disableMonitors && disableTelemetry && trimSdks,
                    onCheckedChange = {
                        disableMonitors = it
                        disableTelemetry = it
                        trimSdks = it
                        SourceSettings.setPurgeSwitch(context, "purge.disable_monitors", it)
                        SourceSettings.setPurgeSwitch(context, "purge.disable_telemetry", it)
                        SourceSettings.setPurgeSwitch(context, "purge.trim_startup_sdks", it)
                    }
                )
                SuperSwitch(
                    title = "精简后台周期任务",
                    summary = "暂停手机计步与闲置小组件任务，保留手表同步",
                    checked = throttlePeriodic,
                    onCheckedChange = {
                        throttlePeriodic = it
                        SourceSettings.setPurgeSwitch(context, "purge.throttle_periodic", it)
                    }
                )
                if (throttlePeriodic) {
                    BasicComponent(
                        title = "后台云同步间隔",
                        enabled = true,
                        onClick = {
                            cloudHours = if (cloudHours >= 12) 1 else cloudHours + 1
                            SourceSettings.setPurgeHours(context, "purge.cloud_hours", cloudHours)
                        },
                        endActions = {
                            Text(
                                text = "${cloudHours} 小时",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.body2
                            )
                        }
                    )
                    BasicComponent(
                        title = "账号刷新间隔",
                        enabled = true,
                        onClick = {
                            tokenHours = if (tokenHours >= 12) 1 else tokenHours + 1
                            SourceSettings.setPurgeHours(context, "purge.token_hours", tokenHours)
                        },
                        endActions = {
                            Text(
                                text = "${tokenHours} 小时",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.body2
                            )
                        }
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SmallTitle(text = "说明")
            SectionCard {
                Text(
                    text = "「关闭监控与启动冗余」聚合三项：性能/ANR 监控、遥测上报、" +
                        "推送与广告 SDK 预热。周期任务的云同步/账号刷新间隔点按循环调整（1–12 小时）。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

@Composable
private fun InlineSportList(
    scrollModifier: Modifier,
    bottomPadding: Dp,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    val commonCats = remember { ConfigStore.sportCategories.filter { it.isCommon } }
    val otherCats = remember { ConfigStore.sportCategories.filter { !it.isCommon } }

    LazyColumn(
        modifier = scrollModifier
            .fillMaxSize()
            .overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        item { SmallTitle(text = ConfigStore.sportTopSection.title) }
        item {
            SectionBlocksCard(
                section = ConfigStore.sportTopSection,
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = pageEnabled,
                onSetTargets = onSetTargets
            )
            Spacer(Modifier.height(12.dp))
        }

        item { SmallTitle(text = "常用运动") }
        commonCats.forEach { cat ->
            item(key = "sport_${cat.pageId}") {
                ExpandableSportCategoryCard(
                    cat = cat,
                    expandedGroups = expandedGroups,
                    state = state,
                    pageEnabled = pageEnabled,
                    onSetTargets = onSetTargets
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        item { Spacer(Modifier.height(4.dp)); SmallTitle(text = "其他分类") }
        otherCats.forEach { cat ->
            item(key = "sport_${cat.pageId}") {
                ExpandableSportCategoryCard(
                    cat = cat,
                    expandedGroups = expandedGroups,
                    state = state,
                    pageEnabled = pageEnabled,
                    onSetTargets = onSetTargets
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun ExpandableSportCategoryCard(
    cat: SportCategorySpec,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    val expandKey = "cat_${cat.pageId}"
    val expanded = expandedGroups[expandKey] ?: false
    val tabTarget = remember(cat.tabKey) { SwitchTarget.SportItem(cat.tabKey, defaultEnabled = false) }
    val tabHidden = ConfigStore.isTargetChecked(state, tabTarget)
    val (active, total) = ConfigStore.countSectionActive(cat.sections, state)
    val subtitle = if (tabHidden) "已隐藏分类" else "已隐藏 $active / $total"

    Card(modifier = mCardModifier()) {
        MiuixExpandableGroup(
            title = cat.title,
            summary = subtitle,
            expanded = expanded,
            checked = tabHidden,
            enabled = pageEnabled,
            onToggleExpand = { expandedGroups[expandKey] = !expanded },
            onCheckedChange = { onSetTargets(listOf(tabTarget), it) }
        ) {
            val subEnabled = pageEnabled && !tabHidden
            cat.sections.flatMap { it.blocks }.forEach { block ->
                RenderSettingBlock(
                    block = block,
                    expandedGroups = expandedGroups,
                    state = state,
                    pageEnabled = subEnabled,
                    onSetTargets = onSetTargets,
                    indentLevel = 1
                )
            }
        }
    }
}

@Composable
private fun InlineSectionList(
    sections: List<SectionSpec>,
    scrollModifier: Modifier,
    bottomPadding: Dp,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    LazyColumn(
        modifier = scrollModifier
            .fillMaxSize()
            .overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        sections.forEach { sec ->
            item { SmallTitle(text = sec.title) }
            item {
                SectionBlocksCard(
                    section = sec,
                    expandedGroups = expandedGroups,
                    state = state,
                    pageEnabled = pageEnabled,
                    onSetTargets = onSetTargets
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SectionBlocksCard(
    section: SectionSpec,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    Card(modifier = mCardModifier()) {
        section.blocks.forEach { block ->
            RenderSettingBlock(
                block = block,
                expandedGroups = expandedGroups,
                state = state,
                pageEnabled = pageEnabled,
                onSetTargets = onSetTargets,
                indentLevel = 0
            )
        }
    }
}

@Composable
private fun RenderSettingBlock(
    block: SettingBlock,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit,
    indentLevel: Int
) {
    val rowPadding = remember(indentLevel) {
        PaddingValues(
            start = (16 + indentLevel * 16).dp,
            end = 16.dp,
            top = 13.dp,
            bottom = 13.dp
        )
    }
    val childPadding = remember(indentLevel) {
        PaddingValues(
            start = (32 + indentLevel * 16).dp,
            end = 16.dp,
            top = 12.dp,
            bottom = 12.dp
        )
    }

    when (block) {
        is SettingBlock.Single -> {
            SuperSwitch(
                title = block.label,
                summary = block.summary,
                checked = ConfigStore.isTargetChecked(state, block.target),
                enabled = pageEnabled,
                insideMargin = rowPadding,
                onCheckedChange = { onSetTargets(listOf(block.target), it) }
            )
        }

        is SettingBlock.ContainerGroup -> {
            val parentChecked = ConfigStore.isTargetChecked(state, block.parentTarget)
            val expanded = expandedGroups[block.id] ?: block.defaultExpanded
            val childActive = block.children.count { ConfigStore.isTargetChecked(state, it.target) }
            val summaryText = block.parentSummary ?: if (parentChecked) {
                "已隐藏整组"
            } else {
                "已隐藏 $childActive / ${block.children.size}"
            }

            MiuixExpandableGroup(
                title = block.parentLabel,
                summary = summaryText,
                expanded = expanded,
                checked = parentChecked,
                enabled = pageEnabled,
                insideMargin = rowPadding,
                onToggleExpand = { expandedGroups[block.id] = !expanded },
                onCheckedChange = { onSetTargets(listOf(block.parentTarget), it) }
            ) {
                block.children.forEach { child ->
                    SuperSwitch(
                        title = child.label,
                        summary = child.summary,
                        checked = if (parentChecked) true else ConfigStore.isTargetChecked(state, child.target),
                        enabled = pageEnabled && !parentChecked,
                        insideMargin = childPadding,
                        onCheckedChange = { onSetTargets(listOf(child.target), it) }
                    )
                }
            }
        }

        is SettingBlock.AggregateGroup -> {
            val childTargets = block.children.map { it.target }
            val checkedCount = block.children.count { ConfigStore.isTargetChecked(state, it.target) }
            val allChecked = block.children.isNotEmpty() && checkedCount == block.children.size
            val expanded = expandedGroups[block.id] ?: block.defaultExpanded

            MiuixExpandableGroup(
                title = block.masterLabel,
                summary = block.masterSummary ?: "已隐藏 $checkedCount / ${block.children.size}",
                expanded = expanded,
                checked = allChecked,
                enabled = pageEnabled,
                insideMargin = rowPadding,
                onToggleExpand = { expandedGroups[block.id] = !expanded },
                onCheckedChange = { onSetTargets(childTargets, it) }
            ) {
                block.children.forEach { child ->
                    SuperSwitch(
                        title = child.label,
                        summary = child.summary,
                        checked = ConfigStore.isTargetChecked(state, child.target),
                        enabled = pageEnabled,
                        insideMargin = childPadding,
                        onCheckedChange = { onSetTargets(listOf(child.target), it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixExpandableGroup(
    title: String,
    summary: String?,
    expanded: Boolean,
    checked: Boolean,
    enabled: Boolean,
    insideMargin: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
    onToggleExpand: () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    BasicComponent(
        title = title,
        summary = summary,
        insideMargin = insideMargin,
        enabled = enabled,
        onClick = onToggleExpand,
        endActions = {
            Icon(
                imageVector = if (expanded) iconChevronUp() else iconChevronDown(),
                contentDescription = if (expanded) "收起" else "展开",
                modifier = Modifier.size(18.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange
            )
        }
    )

    AnimatedVisibility(
        visible = expanded,
        enter = fadeIn(animationSpec = tween(durationMillis = 160)),
        exit = fadeOut(animationSpec = tween(durationMillis = 120))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

// =========================================================================
// Tab 3: 设置（严格还原 腕镜 SettingsScreen + LogsScreen + AboutScreen）
// =========================================================================

@Composable
private fun SettingsTabScreen(
    insets: PaddingValues,
    scrollModifier: Modifier,
    themeMode: AppThemeMode,
    onChangeTheme: (AppThemeMode) -> Unit,
    uiStyle: AssistantUiStyle,
    onChangeStyle: (AssistantUiStyle) -> Unit,
    launcherHidden: Boolean?,
    onChangeLauncherHidden: (Boolean) -> Unit,
    onOpenStandalone: (() -> Unit)?,
    state: UnifiedConfigState,
    onSaveConfig: () -> Unit,
    onResetDefaults: () -> Unit,
    onBackupConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onOpenGuide: () -> Unit,
    checkingHealth: Boolean,
    onRunHealthCheck: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val themeOptions = remember { AppThemeMode.entries.map { it.label } }
    val showResetConfirm = remember { mutableStateOf(false) }

    LazyColumn(
        modifier = scrollModifier
            .fillMaxSize()
            .consumeWindowInsets(insets)
            .overScrollVertical(),
        contentPadding = pageContentPadding(insets),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "app_settings") {
            SettingsGroup("软件设置") {
                if (launcherHidden != null) {
                    SuperSwitch(
                        title = "隐藏桌面图标",
                        summary = "通过 LSPosed 或长按运动健康「我的 → 关于」打开腕刻",
                        checked = launcherHidden,
                        onCheckedChange = onChangeLauncherHidden
                    )
                }
                if (onOpenStandalone != null) {
                    SuperArrow(
                        title = "打开独立腕刻",
                        summary = "恢复桌面图标或管理联动",
                        onClick = onOpenStandalone
                    )
                }
                SuperArrow(
                    title = "环境与权限",
                    summary = if (state.inProcessMode) "查看宿主运行状态" else "检测 Root、作用域与系统权限",
                    startAction = { PreferenceIcon(iconShieldOutline()) },
                    onClick = onOpenGuide
                )
            }
        }

        item(key = "appearance") {
            SettingsGroup("外观") {
                SuperDropdown(
                    title = "界面样式",
                    items = AssistantUiStyle.entries.map { it.label },
                    selectedIndex = uiStyle.ordinal,
                    startAction = { PreferenceIcon(iconPalette()) },
                    onSelectedIndexChange = { onChangeStyle(AssistantUiStyle.entries[it]) }
                )
                SuperDropdown(
                    title = "浅色与深色",
                    items = themeOptions,
                    selectedIndex = themeMode.ordinal,
                    onSelectedIndexChange = { AppThemeMode.entries.getOrNull(it)?.let(onChangeTheme) }
                )
            }
        }

        item(key = "configuration") {
            SettingsGroup("规则与备份") {
                SuperArrow(title = "保存设置", startAction = { PreferenceIcon(iconSave()) },
                    enabled = state.canWrite, onClick = onSaveConfig)
                SuperArrow(title = "备份设置", startAction = { PreferenceIcon(iconFileUpload()) },
                    onClick = onBackupConfig)
                SuperArrow(title = "导入设置", startAction = { PreferenceIcon(iconFileDownload()) },
                    enabled = state.canWrite, onClick = onImportConfig)
                SuperArrow(title = "恢复默认规则", startAction = { PreferenceIcon(iconAutorenew()) },
                    enabled = state.canWrite, onClick = { showResetConfirm.value = true })
            }
        }

        item(key = "support") {
            SettingsGroup("诊断与支持") {
                SuperArrow(
                    title = if (checkingHealth) "正在体检…" else "一键体检并导出",
                    summary = "检查界面精简和手表联动，自动保存报告",
                    enabled = !checkingHealth,
                    startAction = { PreferenceIcon(iconShieldOutline()) },
                    onClick = onRunHealthCheck
                )
                SuperArrow(title = "运行日志", summary = "查看诊断结果",
                    startAction = { PreferenceIcon(iconLogs()) }, onClick = onOpenLogs)
                SuperArrow(title = "关于", startAction = { PreferenceIcon(iconRoundInfo()) },
                    onClick = onOpenAbout)
            }
        }
    }

    CenteredMiuixDialogHost(
        show = showResetConfirm.value,
        onDismissRequest = { showResetConfirm.value = false }
    ) {
        Text(
            text = "恢复默认规则",
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "将界面精简页中的所有开关恢复为初始推荐值，超级岛与勿扰设置保持不变。",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ActionButton(
                text = "取消",
                onClick = { showResetConfirm.value = false },
                modifier = Modifier.weight(1f)
            )
            ActionButton(
                text = "确认恢复",
                destructive = true,
                onClick = {
                    showResetConfirm.value = false
                    onResetDefaults()
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    SmallTitle(text = title, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 5.dp))
    Card(
        modifier = Modifier.fillMaxWidth(),
        content = content
    )
}

/**
 * Exact reconstruction of WristMirror's `LogsScreen.kt`.
 */
@Composable
private fun LogsSubPage(
    onExportFile: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logText by remember { mutableStateOf("正在读取运行日志…") }
    var loading by remember { mutableStateOf(true) }

    val reloadLogs: () -> Unit = {
        scope.launch {
            loading = true
            logText = ConfigStore.collectDiagnosticReport(context)
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        reloadLogs()
    }

    CollapsingPage(
        title = "运行日志",
        onBack = onBack
    ) { insets, scrollModifier ->
        LazyColumn(
            modifier = scrollModifier
                .fillMaxSize()
                .consumeWindowInsets(insets)
                .overScrollVertical(),
            contentPadding = pageContentPadding(insets),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "log_actions") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperArrow(
                        title = "导出日志",
                        summary = "保存故障结论和结构化事件",
                        startAction = { PreferenceIcon(iconFileUpload()) },
                        enabled = !loading,
                        onClick = onExportFile
                    )
                    SuperArrow(
                        title = "复制日志",
                        summary = "复制诊断记录到系统剪贴板",
                        startAction = { PreferenceIcon(iconContentCopy()) },
                        enabled = !loading,
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("diagnostic_log", logText))
                            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                        }
                    )
                    SuperArrow(
                        title = "刷新日志",
                        summary = if (loading) "正在读取…" else "重新拉取最新运行状态与日志",
                        startAction = { PreferenceIcon(iconAutorenew()) },
                        enabled = !loading,
                        onClick = reloadLogs
                    )
                    SuperArrow(
                        title = "清理日志",
                        summary = "删除各进程的 trace 与诊断日志，腾出空间",
                        startAction = { PreferenceIcon(iconDelete()) },
                        enabled = !loading,
                        onClick = {
                            scope.launch {
                                loading = true
                                val summary = ConfigStore.clearLogs(context)
                                Toast.makeText(context, summary ?: "清理失败，请确认已授予 Root", Toast.LENGTH_SHORT).show()
                                logText = ConfigStore.collectDiagnosticReport(context)
                                loading = false
                            }
                        }
                    )
                }
            }

            item(key = "log_heading") {
                SmallTitle(
                    text = "日志记录",
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 2.dp)
                )
            }

            item(key = "log_box") {
                SectionCard {
                    SelectionContainer {
                        Text(
                            text = logText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutSubPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var selectedPolicy by rememberSaveable { mutableStateOf<String?>(null) }
    val document = selectedPolicy
    val mode = when {
        context.packageName == ASSISTANT_PACKAGE -> "LSPosed 模块版"
        InAppMiuixHost.isLsposedHost() -> "LSPosed 模块版 · 宿主内设置"
        else -> "LSPatch 内置版"
    }

    if (document != null) {
        CollapsingPage(title = document, onBack = { selectedPolicy = null }) { padding, scrollModifier ->
            Column(
                modifier = scrollModifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(padding).consumeWindowInsets(padding).padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                SelectionContainer {
                    Text(LegalStatements.sections.getValue(document), fontSize = 15.sp, lineHeight = 24.sp)
                }
            }
        }
        return
    }

    CollapsingPage(title = "关于", onBack = onBack) { padding, scrollModifier ->
        LazyColumn(
            modifier = scrollModifier.fillMaxSize().consumeWindowInsets(padding),
            contentPadding = pageContentPadding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SectionCard {
                    val logo = remember(context) {
                        runCatching { InAppMiuixHost.loadAppLogo() }.getOrNull()
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (logo != null) {
                            Box(Modifier.size(60.dp).clip(RoundedCornerShape(16.dp))) {
                                Image(
                                    logo.asImageBitmap(), contentDescription = null,
                                    modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = 1.16f, scaleY = 1.16f)
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text("腕刻 · WristTrim", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "v${ConfigStore.APP_VERSION_NAME} · $mode",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("华为运动健康适配基准 ${ConfigStore.TARGET_HOST_VERSION}", fontSize = 14.sp)
                }
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperArrow(title = "项目仓库", startAction = { PreferenceIcon(iconGithubMono()) },
                        onClick = { openProjectLink(context, "") })
                    SuperArrow(title = "版本与更新", onClick = { openProjectLink(context, "/releases") })
                    SuperArrow(title = "问题反馈与权利联系", onClick = { openProjectLink(context, "/issues/new") })
                }
            }
            item {
                SmallTitle(text = "使用条款", insideMargin = PaddingValues(horizontal = 12.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    LegalStatements.sections.keys.forEach { title ->
                        SuperArrow(title = title, onClick = { selectedPolicy = title })
                    }
                }
            }
            item {
                Text("独立第三方项目 · 仅供个人学习与技术交流",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
    }
}

private fun openProjectLink(context: Context, path: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(ConfigStore.GITHUB_URL + path))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        Toast.makeText(context, "打开链接失败", Toast.LENGTH_SHORT).show()
    }
}

private fun mCardModifier() = Modifier
    .fillMaxWidth()
    .padding(horizontal = 12.dp)

private fun iconHome(): ImageVector = ImageVector.Builder(
    name = "Home", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(12f, 3f); lineTo(3f, 10f); verticalLineTo(20f); horizontalLineTo(9f)
        verticalLineTo(14f); horizontalLineTo(15f); verticalLineTo(20f); horizontalLineTo(21f)
        verticalLineTo(10f); close()
    }
}.build()

private fun iconTrim(): ImageVector = ImageVector.Builder(
    name = "Trim", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(3f, 17f); verticalLineTo(19f); horizontalLineTo(9f); verticalLineTo(17f); close()
        moveTo(3f, 5f); verticalLineTo(7f); horizontalLineTo(13f); verticalLineTo(5f); close()
        moveTo(13f, 21f); verticalLineTo(19f); horizontalLineTo(21f); verticalLineTo(17f)
        horizontalLineTo(13f); verticalLineTo(15f); horizontalLineTo(11f); verticalLineTo(21f); close()
        moveTo(7f, 9f); verticalLineTo(11f); horizontalLineTo(3f); verticalLineTo(13f)
        horizontalLineTo(7f); verticalLineTo(15f); horizontalLineTo(9f); verticalLineTo(9f); close()
        moveTo(21f, 13f); verticalLineTo(11f); horizontalLineTo(11f); verticalLineTo(13f); close()
        moveTo(15f, 9f); horizontalLineTo(17f); verticalLineTo(7f); horizontalLineTo(21f)
        verticalLineTo(5f); horizontalLineTo(17f); verticalLineTo(3f); horizontalLineTo(15f); close()
    }
}.build()

private fun iconSettings(): ImageVector = ImageVector.Builder(
    name = "Settings", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(19.14f, 12.94f); curveTo(19.18f, 12.64f, 19.2f, 12.33f, 19.2f, 12f)
        curveTo(19.2f, 11.68f, 19.18f, 11.36f, 19.13f, 11.06f); lineTo(21.16f, 9.48f)
        curveTo(21.34f, 9.34f, 21.39f, 9.07f, 21.28f, 8.87f); lineTo(19.36f, 5.55f)
        curveTo(19.24f, 5.33f, 18.99f, 5.26f, 18.77f, 5.33f); lineTo(16.38f, 6.29f)
        curveTo(15.88f, 5.91f, 15.35f, 5.59f, 14.76f, 5.35f); lineTo(14.4f, 2.81f)
        curveTo(14.36f, 2.57f, 14.16f, 2.4f, 13.92f, 2.4f); horizontalLineTo(10.08f)
        curveTo(9.84f, 2.4f, 9.65f, 2.57f, 9.61f, 2.81f); lineTo(9.25f, 5.35f)
        curveTo(8.66f, 5.59f, 8.12f, 5.92f, 7.63f, 6.29f); lineTo(5.24f, 5.33f)
        curveTo(5.02f, 5.25f, 4.77f, 5.33f, 4.65f, 5.55f); lineTo(2.74f, 8.87f)
        curveTo(2.62f, 9.08f, 2.66f, 9.34f, 2.86f, 9.48f); lineTo(4.89f, 11.06f)
        curveTo(4.84f, 11.36f, 4.8f, 11.69f, 4.8f, 12f); curveTo(4.8f, 12.31f, 4.82f, 12.64f, 4.87f, 12.94f)
        lineTo(2.84f, 14.52f); curveTo(2.66f, 14.66f, 2.61f, 14.93f, 2.72f, 15.13f)
        lineTo(4.64f, 18.45f); curveTo(4.76f, 18.67f, 5.01f, 18.74f, 5.23f, 18.67f)
        lineTo(7.62f, 17.71f); curveTo(8.12f, 18.09f, 8.65f, 18.41f, 9.24f, 18.65f)
        lineTo(9.6f, 21.19f); curveTo(9.65f, 21.43f, 9.84f, 21.6f, 10.08f, 21.6f)
        horizontalLineTo(13.92f); curveTo(14.16f, 21.6f, 14.36f, 21.43f, 14.39f, 21.19f)
        lineTo(14.75f, 18.65f); curveTo(15.34f, 18.41f, 15.88f, 18.09f, 16.37f, 17.71f)
        lineTo(18.76f, 18.67f); curveTo(18.98f, 18.75f, 19.23f, 18.67f, 19.35f, 18.45f)
        lineTo(21.27f, 15.13f); curveTo(21.39f, 14.91f, 21.34f, 14.66f, 21.15f, 14.52f); close()
        moveTo(12f, 15.6f); curveTo(10.02f, 15.6f, 8.4f, 13.98f, 8.4f, 12f)
        curveTo(8.4f, 10.02f, 10.02f, 8.4f, 12f, 8.4f); curveTo(13.98f, 8.4f, 15.6f, 10.02f, 15.6f, 12f)
        curveTo(15.6f, 13.98f, 13.98f, 15.6f, 12f, 15.6f); close()
    }
}.build()

private fun iconChevronDown(): ImageVector = ImageVector.Builder(
    name = "ChevronDown", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(7.41f, 8.59f); lineTo(12f, 13.17f); lineTo(16.59f, 8.59f)
        lineTo(18f, 10f); lineTo(12f, 16f); lineTo(6f, 10f); close()
    }
}.build()

private fun iconChevronUp(): ImageVector = ImageVector.Builder(
    name = "ChevronUp", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(7.41f, 15.41f); lineTo(12f, 10.83f); lineTo(16.59f, 15.41f)
        lineTo(18f, 14f); lineTo(12f, 8f); lineTo(6f, 14f); close()
    }
}.build()
