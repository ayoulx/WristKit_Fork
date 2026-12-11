package dev.wristkit.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.wristkit.PlatformProfile
import dev.wristkit.wristlive.SourceSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun LinkageTabScreen(
    insets: PaddingValues,
    scrollModifier: Modifier,
    state: UnifiedConfigState,
    onOpenIslandSources: () -> Unit,
    onRefreshState: () -> Unit,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    val context = LocalContext.current
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf(SourceSettings.isLinkageEnabled(context)) }
    val canEnable = !state.inProcessMode && !state.loading && state.rootAvailable
        && state.hostInstalled && state.lsposed.isCoreReady && SourceSettings.isSupportedPhone()
    // 勿扰联动与闹钟联动仅小米系提供：OPPO 系实测无法可靠实现，入口直接隐藏。
    val showDnd = remember { PlatformProfile.supportsDndLinkage() }
    val showAlarm = remember { PlatformProfile.supportsAlarmLinkage() }
    val tabs = remember {
        buildList {
            add("实况窗")
            if (showDnd) add("勿扰联动")
            if (showAlarm) add("闹钟联动")
            if (SourceSettings.isSupportedPhone()) add("电量睡眠")
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(
                top = insets.calculateTopPadding() + 6.dp
            )
        ) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                SuperSwitch(
                    title = "手表联动总开关",
                    summary = when {
                        state.inProcessMode -> "内置版仅提供界面精简"
                        !SourceSettings.isSupportedPhone() -> "仅支持小米系手机"
                        state.loading -> "正在检查 Root 权限"
                        !state.rootAvailable -> "请授予 Root 权限"
                        !state.hostInstalled || !state.lsposed.isCoreReady -> "请安装华为运动健康并配置 LSPosed 作用域"
                        !enabled -> "默认关闭，开启前请阅读 Beta 使用说明"
                        else -> "已开启 Beta，可分别设置下方功能"
                    },
                    checked = enabled && canEnable,
                    enabled = canEnable,
                    onCheckedChange = { turnOn ->
                        if (turnOn) {
                            LinkageBetaGate.onConfirm = {
                                if (canEnable) {
                                    SourceSettings.setLinkageEnabled(context, true)
                                    enabled = true
                                }
                            }
                            LinkageBetaGate.show.value = true
                        } else {
                            SourceSettings.setLinkageEnabled(context, false)
                            enabled = false
                        }
                    }
                )
            }

            if (enabled && canEnable) {
                MiuixBlueTabRow(
                    tabs = tabs,
                    selectedIndex = selectedSubTab,
                    onSelected = { selectedSubTab = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                )
                val bottomPadding = insets.calculateBottomPadding()
                when (tabs[selectedSubTab]) {
                    "实况窗" -> SuperIslandLiveSubTab(scrollModifier, bottomPadding, state, onOpenIslandSources, onRefreshState)
                    "勿扰联动" -> DndSyncSubTab(scrollModifier, bottomPadding, state, onRefreshState)
                    "电量睡眠" -> BatterySleepSubTab(scrollModifier, bottomPadding, onRefreshState)
                    else -> AlarmLinkageSubTab(scrollModifier, bottomPadding, state, onSetTargets)
                }
            }
        }
    }
}

/**
 * 联动 Beta 确认弹窗的全局挂载点。
 *
 * 弹窗的遮罩要盖住标题栏与底栏，只能画在根布局层（{@code MainActivity} 的根 Box），
 * 这里用一个极小的状态对象把触发（本页开关）与挂载（根布局）接起来。
 */
internal object LinkageBetaGate {
    val show = mutableStateOf(false)
    var onConfirm: () -> Unit = {}
}

@Composable
internal fun LinkageBetaDialog(show: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    var remaining by remember(show) { mutableIntStateOf(10) }
    LaunchedEffect(show) {
        if (!show) return@LaunchedEffect
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (remaining > 0) {
            delay(100L)
            remaining = ((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 999L)
                .div(1000L).toInt()
        }
    }
    CenteredMiuixDialogHost(show = show, onDismissRequest = onCancel) {
        Text("手表联动 Beta", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text(
            text = "仅供尝鲜。需要已 Root 且框架可用的小米系（HyperOS）手机，" +
                "并通过 LSPosed 启用模块。当前在 FIT 5 Pro 上验证。\n\n" +
                "• 需要开启华为运动健康的通知使用权。",
            style = MiuixTheme.textStyles.body2,
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionButton(text = "取消", onClick = onCancel, modifier = Modifier.weight(1f))
            ActionButton(
                text = if (remaining == 0) "确认开启" else "确认（${remaining}s）",
                onClick = { if (remaining == 0) onConfirm() },
                enabled = remaining == 0,
                primary = true,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun AlarmLinkageSubTab(
    scrollModifier: Modifier,
    bottomPadding: Dp,
    state: UnifiedConfigState,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    val context = LocalContext.current
    val clockTarget = remember { SwitchTarget.Layout("watchlink.enabled", defaultEnabled = true) }
    var calendarAlarm by remember { mutableStateOf(SourceSettings.isCalendarAlarmEnabled(context)) }
    LazyColumn(
        modifier = scrollModifier.fillMaxSize().overScrollVertical(),
        contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 12.dp + bottomPadding)
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                SuperSwitch(
                    title = "系统闹钟同步至手表",
                    summary = "需要在 LSPosed 中勾选${PlatformProfile.clockDisplayName()}。修改后重启华为运动健康生效",
                    checked = ConfigStore.isTargetChecked(state, clockTarget),
                    enabled = state.canWrite && state.deskClockInstalled,
                    onCheckedChange = { onSetTargets(listOf(clockTarget), it) }
                )
                // 该 Tab 仅小米系可见（supportsAlarmLinkage），日历闹钟恒可用。
                if (PlatformProfile.supportsAlarmLinkage()) {
                    SuperSwitch(
                        title = "日历闹钟同步至手表",
                        summary = "需要 Android 14+，在 LSPosed 中勾选日历，并在日程开启闹钟提醒",
                        enabled = android.os.Build.VERSION.SDK_INT >= 34 && ConfigStore.isTargetChecked(state, clockTarget),
                        checked = calendarAlarm,
                        onCheckedChange = {
                            calendarAlarm = it
                            SourceSettings.setCalendarAlarmEnabled(context, it)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SuperIslandLiveSubTab(
    scrollModifier: Modifier,
    bottomPadding: Dp,
    state: UnifiedConfigState,
    onOpenIslandSources: () -> Unit,
    onRefreshState: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var liveEnabled by remember { mutableStateOf(SourceSettings.isLiveEnabled(context)) }
    var syncAllFocus by remember { mutableStateOf(SourceSettings.isSyncAllFocus(context)) }
    var syncMedia by remember { mutableStateOf(SourceSettings.isSyncMedia(context)) }
    var syncCall by remember { mutableStateOf(SourceSettings.isSyncCall(context)) }

    val allSources = remember(state.loading, state.statusMessage) {
        SourceSettings.list(context).values.toList()
    }
    val checkedCount = remember(allSources, liveEnabled, syncAllFocus) {
        allSources.count { SourceSettings.enabled(context, it.pkg) }
    }
    val hasSystemCatalog = remember(allSources) { SourceSettings.hasXiaomiCatalog(context) }
    // 选项按机型能力显隐，而不是摆一个永远拿不到数据的开关。
    val supportsMediaLive = remember { PlatformProfile.supportsMediaLive() }
    val supportsCallLive = remember { PlatformProfile.supportsCallLive() }
    val supportsCatalog = remember { PlatformProfile.hasSourceCatalog() }
    val livePlatformName = "超级岛"

    LazyColumn(
        modifier = scrollModifier
            .fillMaxSize()
            .overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        if (!state.healthNotificationListenerEnabled) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    insideMargin = PaddingValues(14.dp)
                ) {
                    HomeDocksBanner(
                        title = "未开启运动健康通知使用权",
                        detail = "开启后才能拦截${livePlatformName}通知并转发至手表实况窗",
                        ok = false,
                        actionLabel = if (state.rootAvailable) "一键开启" else "去设置",
                        onAction = {
                            if (state.rootAvailable) {
                                scope.launch {
                                    val ok = ConfigStore.enableHealthNotificationListenerViaRoot(context)
                                    onRefreshState()
                                    if (!ok) openNotificationListenerSettings(context)
                                }
                            } else {
                                openNotificationListenerSettings(context)
                            }
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        item { SmallTitle(text = "同步设置") }
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                SuperSwitch(
                    title = "启用实况窗",
                    summary = "把${livePlatformName}卡片转译成手表实况窗",
                    checked = liveEnabled,
                    onCheckedChange = {
                        liveEnabled = it
                        SourceSettings.setLiveEnabled(context, it)
                    }
                )
                // 同步范围：二选一，比开关更直观——用户一眼知道当前生效模式。
                Text(
                    text = "同步范围",
                    style = MiuixTheme.textStyles.subtitle,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
                )
                Spacer(Modifier.height(8.dp))
                MiuixBlueTabRow(
                    tabs = listOf("全部应用", "仅选中应用"),
                    selectedIndex = if (syncAllFocus) 0 else 1,
                    onSelected = { idx ->
                        syncAllFocus = idx == 0
                        SourceSettings.setSyncAllFocus(context, syncAllFocus)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                )
                Text(
                    text = if (syncAllFocus) {
                        "名单内的应用产生卡片即同步，无需逐个勾选；关掉某个开关 = 屏蔽该应用"
                    } else {
                        "只同步「选择应用」里勾选的应用，其余忽略"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)
                )
                Spacer(Modifier.height(4.dp))
                if (supportsMediaLive) {
                    SuperSwitch(
                        title = "媒体播放实况",
                        summary = "转发媒体播放超级岛到手表",
                        checked = syncMedia,
                        enabled = liveEnabled,
                        onCheckedChange = {
                            syncMedia = it
                            SourceSettings.setSyncMedia(context, it)
                        }
                    )
                }
                if (supportsCallLive) {
                    SuperSwitch(
                        title = "通话状态实况",
                        checked = syncCall,
                        enabled = liveEnabled,
                        onCheckedChange = {
                            syncCall = it
                            SourceSettings.setSyncCall(context, it)
                        }
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        item { SmallTitle(text = "来源应用") }
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                SuperArrow(
                    title = "选择应用",
                    summary = if (syncAllFocus) {
                        "默认同步全部，关掉某个开关 = 屏蔽该应用"
                    } else {
                        "已选 $checkedCount / ${allSources.size} 个 · 打开开关 = 转发"
                    },
                    onClick = onOpenIslandSources
                )
                if (supportsCatalog) {
                    // 超级岛来源名单是小米专属能力，ColorOS 没有对等目录可刷新。
                    SuperArrow(
                        title = "刷新系统超级岛名单",
                        summary = if (hasSystemCatalog) "已同步系统名单" else "打开小米焦点通知页自动获取",
                        onClick = { openXiaomiFocusSettings(context) }
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

    }
}

@Composable
internal fun SuperIslandSourcesSubPage(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableIntStateOf(0) }
    val enabledMap = remember { mutableStateMapOf<String, Boolean>() }

    val allSources = remember {
        val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
        val list = SourceSettings.list(context).values.sortedWith { a, b ->
            collator.compare(a.title, b.title)
        }
        list.forEach { src ->
            // 显示生效态：全部应用模式下「从未设置」按开启显示（默认转发），
            // 用户关掉后才显示关闭——开关状态和实际转发行为保持一致。
            enabledMap[src.pkg] = SourceSettings.effectiveEnabled(context, src.pkg)
        }
        list
    }

    // 分类标签：小米超级岛；媒体分类单独可选。
    // 官方模板适配全自动（后台建档+配对），不是用户可操作的选项——徽标与
    // 「官方模板」筛选都不展示；用户可感知的只有内容类型（媒体/通话）。
    val filterTabs = remember {
        listOf("全部", "已启用", "媒体")
    }
    val filteredSources = remember(allSources, searchQuery, selectedFilter, enabledMap.toMap()) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        allSources.filter { src ->
            val matchQuery = q.isEmpty()
                || src.title.lowercase(Locale.ROOT).contains(q)
                || src.pkg.lowercase(Locale.ROOT).contains(q)
            val matchFilter = when (selectedFilter) {
                1 -> enabledMap[src.pkg] == true
                2 -> (src.categories and (SourceSettings.MEDIA or SourceSettings.CALL)) != 0
                else -> true
            }
            matchQuery && matchFilter
        }
    }

    val totalChecked = enabledMap.values.count { it }

    CollapsingPage(
        title = "选择应用",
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
            item(key = "filter_card") {
                SectionCard {
                    TextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = "搜索应用名称或包名",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    MiuixBlueTabRow(
                        tabs = filterTabs,
                        selectedIndex = selectedFilter,
                        onSelected = { selectedFilter = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ActionButton(
                            text = "全选（${filteredSources.size}）",
                            enabled = filteredSources.isNotEmpty(),
                            onClick = {
                                filteredSources.forEach { s ->
                                    enabledMap[s.pkg] = true
                                    SourceSettings.setEnabled(context, s.pkg, true)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        ActionButton(
                            text = "清空",
                            enabled = filteredSources.isNotEmpty(),
                            onClick = {
                                filteredSources.forEach { s ->
                                    enabledMap[s.pkg] = false
                                    SourceSettings.setEnabled(context, s.pkg, false)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (filteredSources.size < allSources.size) {
                        Text(
                            text = "按钮作用于当前筛选出的 ${filteredSources.size} 个应用",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }

            item(key = "count_title") {
                SmallTitle(
                    text = "应用列表（显示 ${filteredSources.size} · 已选 $totalChecked）",
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 2.dp)
                )
            }

            item(key = "app_list") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    if (filteredSources.isEmpty()) {
                        BasicComponent(
                            title = "暂无匹配应用",
                            summary = "请更换搜索关键词或在上一页刷新系统超级岛名单"
                        )
                    } else {
                        filteredSources.forEach { src ->
                            // 行摘要：内容类型（媒体/通话）+ 包名。官方模板适配
                            // 全自动，不是用户可感知的信息，不展示徽标。
                            val summary = buildString {
                                val category = categoryBadge(src.categories)
                                if (category.isNotEmpty()) append(category).append(" · ")
                                append(src.pkg)
                            }
                            SuperSwitch(
                                title = src.title,
                                summary = summary,
                                checked = enabledMap[src.pkg] == true,
                                onCheckedChange = { next ->
                                    enabledMap[src.pkg] = next
                                    SourceSettings.setEnabled(context, src.pkg, next)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DndSyncSubTab(
    scrollModifier: Modifier,
    bottomPadding: Dp,
    state: UnifiedConfigState,
    onRefreshState: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dndMode by remember { mutableIntStateOf(SourceSettings.getDndMode(context)) }
    var silentPush by remember { mutableStateOf(SourceSettings.isDndSilentPush(context)) }
    var phoneDndOn by remember { mutableStateOf(SourceSettings.isPhoneDndActive(context)) }
    var policyGranted by remember { mutableStateOf(SourceSettings.hasDndPolicyAccess(context)) }
    var lastDir by remember { mutableStateOf(SourceSettings.getLastDndSyncDir(context)) }
    var lastTime by remember { mutableStateOf(SourceSettings.getLastDndSyncTime(context)) }
    var lastState by remember { mutableIntStateOf(SourceSettings.getLastDndSyncState(context)) }
    var status by remember { mutableStateOf(SourceSettings.getDndStatus(context)) }
    var passApps by remember { mutableStateOf(SourceSettings.getDndPassApps(context)) }
    var showPassPicker by remember { mutableStateOf(false) }
    var showRecords by remember { mutableStateOf(false) }
    var recordHistory by remember { mutableStateOf(listOf<Triple<String, Long, Int>>()) }

    val refreshLocal: () -> Unit = {
        dndMode = SourceSettings.getDndMode(context)
        // 手机→手表方向不再支持：历史配置里带该位的自动纠偏到手表→手机。
        if (dndMode == SourceSettings.DND_PHONE_TO_WATCH
            || dndMode == SourceSettings.DND_BIDIRECTIONAL
        ) {
            SourceSettings.setDndMode(context, SourceSettings.DND_WATCH_TO_PHONE)
            dndMode = SourceSettings.DND_WATCH_TO_PHONE
        }
        silentPush = SourceSettings.isDndSilentPush(context)
        phoneDndOn = SourceSettings.isPhoneDndActive(context)
        policyGranted = SourceSettings.hasDndPolicyAccess(context)
        lastDir = SourceSettings.getLastDndSyncDir(context)
        lastTime = SourceSettings.getLastDndSyncTime(context)
        lastState = SourceSettings.getLastDndSyncState(context)
        status = SourceSettings.getDndStatus(context)
        // Provider 不可达时记录落在宿主侧文件里，Root 读回来展示。
        if (lastTime <= 0L) {
            scope.launch {
                val record = ConfigStore.readDndRecord(context)
                if (record != null && lastTime <= 0L) {
                    lastDir = record.first
                    lastTime = record.second
                    lastState = record.third
                }
            }
        }
    }

    val prefs = remember(context) { context.getSharedPreferences("sources", Context.MODE_PRIVATE) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("dnd.") == true) refreshLocal()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val statusText = when (status) {
        "phone_permission" -> "请授予勿扰控制权限"
        "phone_failed" -> "手机系统未应用手表的勿扰状态"
        else -> ""
    }
    val lastSyncText = remember(lastDir, lastTime, lastState) {
        if (lastTime <= 0L || lastDir.isEmpty()) "暂无记录"
        else {
            val stateText = if (lastState == 1) "开启" else "关闭"
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(lastTime))
            when (lastDir) {
                "watch_to_phone" -> "手机已$stateText · $ts"
                "phone_to_watch" -> "手表已$stateText · $ts"
                "phone_guard" -> "手表勿扰守护 $stateText · $ts"
                else -> "暂无记录"
            }
        }
    }
    val needsPolicyAccess = dndMode == SourceSettings.DND_WATCH_TO_PHONE
            || dndMode == SourceSettings.DND_BIDIRECTIONAL

    LazyColumn(
        modifier = scrollModifier
            .fillMaxSize()
            .overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        if (needsPolicyAccess && !policyGranted) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    insideMargin = PaddingValues(14.dp)
                ) {
                    HomeDocksBanner(
                        title = "未授予勿扰控制权限",
                        detail = "手表同步勿扰至手机需要勿扰控制权限",
                        ok = false,
                        actionLabel = if (state.rootAvailable) "一键开启" else "去设置",
                        onAction = {
                            if (state.rootAvailable) {
                                scope.launch {
                                    val ok = ConfigStore.grantDndPolicyViaRoot(context)
                                    refreshLocal()
                                    onRefreshState()
                                    if (!ok) openDndPolicySettings(context)
                                }
                            } else {
                                openDndPolicySettings(context)
                            }
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        item { SmallTitle(text = "勿扰联动") }
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                SuperSwitch(
                    title = "手表同步勿扰至手机",
                    summary = "在手表切换免打扰，手机跟随",
                    checked = dndMode == SourceSettings.DND_WATCH_TO_PHONE
                            || dndMode == SourceSettings.DND_BIDIRECTIONAL,
                    onCheckedChange = { checked ->
                        SourceSettings.setDndMode(
                            context,
                            when {
                                checked && dndMode == SourceSettings.DND_PHONE_TO_WATCH ->
                                    SourceSettings.DND_BIDIRECTIONAL
                                checked -> SourceSettings.DND_WATCH_TO_PHONE
                                dndMode == SourceSettings.DND_BIDIRECTIONAL ->
                                    SourceSettings.DND_PHONE_TO_WATCH
                                else -> SourceSettings.DND_OFF
                            }
                        )
                        refreshLocal()
                    }
                )
                SuperSwitch(
                    title = "手机同步勿扰至手表",
                    summary = "华为未预留手表勿扰写入接口，已由下方『勿扰时手表静默收通知』替代",
                    enabled = false,
                    checked = false,
                    onCheckedChange = {}
                )
                SuperSwitch(
                    title = "勿扰时手表静默收通知",
                    summary = "手机勿扰期间通知照常推到手表，但不响铃不振动（WatchLink 作者的替代方案）",
                    checked = silentPush,
                    onCheckedChange = {
                        silentPush = it
                        SourceSettings.setDndSilentPush(context, it)
                    }
                )
                SuperArrow(
                    title = "勿扰时仍推送到手表",
                    summary = if (passApps.isEmpty()) {
                        "未选择：勿扰期间全部拦截"
                    } else {
                        "已选 ${passApps.size} 个应用，勿扰期间照常推送"
                    },
                    onClick = { showPassPicker = true }
                )
                BasicComponent(
                    title = "手机勿扰状态",
                    endActions = {
                        Text(
                            text = if (phoneDndOn) "已开启" else "未开启",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2
                        )
                    }
                )
                if (statusText.isNotEmpty()) {
                    BasicComponent(title = "联动状态", summary = statusText)
                }
                BasicComponent(
                    title = "最近联动记录",
                    summary = "点击展开/收起历史",
                    onClick = {
                        showRecords = !showRecords
                        if (showRecords) {
                            scope.launch {
                                recordHistory = ConfigStore.readDndRecordHistory(context)
                            }
                        }
                    },
                    endActions = {
                        Text(
                            text = lastSyncText,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2
                        )
                    }
                )
                if (showRecords) {
                    if (recordHistory.isEmpty()) {
                        Text(
                            text = "暂无历史记录",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    } else {
                        recordHistory.forEach { (direction, time, state) ->
                            val dirText = if (direction == "watch_to_phone") "手表 → 手机" else "手机 → 手表"
                            val stateText = if (state == 1) "开启" else "关闭"
                            val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(time))
                            Text(
                                text = "$ts　$dirText　$stateText",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (showPassPicker) {
                DndPassPickerDialog(
                    selected = passApps,
                    onToggle = { pkg ->
                        val next = passApps.toMutableSet()
                        if (!next.add(pkg)) next.remove(pkg)
                        passApps = next
                        SourceSettings.setDndPassApps(context, next)
                    },
                    onDismiss = { showPassPicker = false }
                )
            }
        }

        item { SmallTitle(text = "快捷操作") }
        item {
            SectionCard(
                modifier = Modifier.padding(horizontal = 12.dp)
            ) {
                ActionButton(
                    text = "刷新当前状态",
                    onClick = {
                        refreshLocal()
                        onRefreshState()
                        Toast.makeText(context, "已刷新", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}

/**
 * 勿扰穿透应用选择器。
 *
 * 用 Dialog 承载而不是内嵌展开，因为宿主页面本身是 LazyColumn，
 * 嵌套一个可滚动的 LazyColumn 会触发无限高度约束。
 */
@Composable
private fun DndPassPickerDialog(
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val apps = remember {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        runCatching {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { it.activityInfo?.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != context.packageName }
                .map { it.packageName to pm.getApplicationLabel(it).toString() }
                .sortedWith(compareBy(Collator.getInstance(Locale.SIMPLIFIED_CHINESE)) { it.second })
        }.getOrDefault(emptyList())
    }
    val filtered = remember(apps, query) {
        if (query.isBlank()) apps
        else apps.filter { it.second.contains(query, true) || it.first.contains(query, true) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(Modifier.padding(20.dp).fillMaxWidth().height(520.dp)) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Text(text = "勿扰时仍推送到手表", style = MiuixTheme.textStyles.title3)
                Text(
                    text = "手机进入勿扰后，所选应用的通知仍会推送到手表。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索应用名称或包名",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(filtered.size) { index ->
                        val (pkg, label) = filtered[index]
                        SuperSwitch(
                            title = label,
                            summary = pkg,
                            checked = selected.contains(pkg),
                            onCheckedChange = { onToggle(pkg) }
                        )
                    }
                }
                ActionButton(text = "完成", onClick = onDismiss)
            }
        }
    }
}

/**
 * 内容类型徽标：媒体/通话。发现渠道（自动发现/系统登记）不再展示——
 * 名单准入本身已保证列表里都是有官方模板的应用，渠道信息没有用户价值。
 */
private fun categoryBadge(categories: Int): String {
    val parts = mutableListOf<String>()
    if ((categories and SourceSettings.MEDIA) != 0) parts.add("媒体")
    if ((categories and SourceSettings.CALL) != 0) parts.add("通话")
    return parts.joinToString(" · ")
}

internal fun openXiaomiFocusSettings(context: Context) {
    val ok = runCatching {
        context.startActivity(
            Intent("miui.settings.FOCUS_NOTIFICATION_SETTINGS")
                .putExtra("display_type", 5)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
    if (!ok) {
        Toast.makeText(context, "未找到小米超级岛焦点通知设置页", Toast.LENGTH_SHORT).show()
    }
}

internal fun openDndPolicySettings(context: Context) {
    val ok = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
    if (!ok) {
        Toast.makeText(context, "无法打开系统勿扰权限设置", Toast.LENGTH_SHORT).show()
    }
}

internal fun openNotificationListenerSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        Toast.makeText(context, "无法打开通知使用权设置", Toast.LENGTH_SHORT).show()
    }
}

/**
 * 电量双向提醒 + 入睡联动设置。
 *
 * 提醒与入睡联动都在华为健康 :PhoneService 内生效，这里只写配置，
 * 由 SourceSettings Provider 下发给宿主进程。
 */
@Composable
private fun BatterySleepSubTab(
    scrollModifier: Modifier,
    bottomPadding: Dp,
    onRefreshState: () -> Unit
) {
    val context = LocalContext.current
    var batteryEnabled by remember { mutableStateOf(SourceSettings.isBatteryEnabled(context)) }
    var watchLow by remember { mutableStateOf(SourceSettings.isBatteryWatchLowEnabled(context)) }
    var watchLowThreshold by remember { mutableIntStateOf(SourceSettings.getBatteryWatchLowThreshold(context)) }
    var watchCharged by remember { mutableStateOf(SourceSettings.isBatteryWatchChargedEnabled(context)) }
    var watchChargedThreshold by remember { mutableIntStateOf(SourceSettings.getBatteryWatchChargedThreshold(context)) }
    var phoneLow by remember { mutableStateOf(SourceSettings.isBatteryPhoneLowEnabled(context)) }
    var phoneLowThreshold by remember { mutableIntStateOf(SourceSettings.getBatteryPhoneLowThreshold(context)) }
    var phoneFull by remember { mutableStateOf(SourceSettings.isBatteryPhoneFullEnabled(context)) }
    var sleepOn by remember { mutableStateOf(SourceSettings.isSleepDndOnSleep(context)) }
    var wakeOff by remember { mutableStateOf(SourceSettings.isSleepDndOffOnWake(context)) }
    var pauseMedia by remember { mutableStateOf(SourceSettings.isSleepPauseMedia(context)) }

    // 选阈值弹窗：一次只调一项，预设值一点即定。
    var picker by remember { mutableStateOf<ThresholdPicker?>(null) }

    LazyColumn(
        modifier = scrollModifier
            .fillMaxSize()
            .overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        item { SmallTitle(text = "电量提醒") }
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                SuperSwitch(
                    title = "电量提醒总开关",
                    summary = "关闭后手表与手机两侧提醒全部停用",
                    checked = batteryEnabled,
                    onCheckedChange = {
                        batteryEnabled = it
                        SourceSettings.setBatteryEnabled(context, it)
                        onRefreshState()
                    }
                )
                SuperSwitch(
                    title = "手表电量低时提醒手机",
                    summary = "已连接且未充电时按阈值提醒一次",
                    checked = watchLow && batteryEnabled,
                    enabled = batteryEnabled,
                    onCheckedChange = {
                        watchLow = it
                        SourceSettings.setBatteryWatchLowEnabled(context, it)
                    }
                )
                BasicComponent(
                    title = "手表低电阈值",
                    enabled = batteryEnabled && watchLow,
                    onClick = { picker = ThresholdPicker.WATCH_LOW },
                    endActions = {
                        Text(
                            text = "$watchLowThreshold%",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2
                        )
                    }
                )
                SuperSwitch(
                    title = "手表充到阈值时提醒手机",
                    summary = "华为健康自带满电提醒，开启可自定义提醒点",
                    checked = watchCharged && batteryEnabled,
                    enabled = batteryEnabled,
                    onCheckedChange = {
                        watchCharged = it
                        SourceSettings.setBatteryWatchChargedEnabled(context, it)
                    }
                )
                BasicComponent(
                    title = "手表充电阈值",
                    enabled = batteryEnabled && watchCharged,
                    onClick = { picker = ThresholdPicker.WATCH_CHARGE },
                    endActions = {
                        Text(
                            text = "$watchChargedThreshold%",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2
                        )
                    }
                )
                SuperSwitch(
                    title = "手机电量低时提醒手表",
                    summary = "未插电时按阈值推送到手表",
                    checked = phoneLow && batteryEnabled,
                    enabled = batteryEnabled,
                    onCheckedChange = {
                        phoneLow = it
                        SourceSettings.setBatteryPhoneLowEnabled(context, it)
                    }
                )
                BasicComponent(
                    title = "手机低电阈值",
                    enabled = batteryEnabled && phoneLow,
                    onClick = { picker = ThresholdPicker.PHONE_LOW },
                    endActions = {
                        Text(
                            text = "$phoneLowThreshold%",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2
                        )
                    }
                )
                SuperSwitch(
                    title = "手机充满时提醒手表",
                    summary = "真正满电才提醒，涓流 100% 不算",
                    checked = phoneFull && batteryEnabled,
                    enabled = batteryEnabled,
                    onCheckedChange = {
                        phoneFull = it
                        SourceSettings.setBatteryPhoneFullEnabled(context, it)
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        item { SmallTitle(text = "入睡联动") }
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                SuperSwitch(
                    title = "入睡自动开勿扰",
                    summary = "手表判定入睡后，手机进入勿扰",
                    checked = sleepOn,
                    onCheckedChange = {
                        sleepOn = it
                        SourceSettings.setSleepDndOnSleep(context, it)
                        onRefreshState()
                    }
                )
                SuperSwitch(
                    title = "醒来自动关勿扰",
                    summary = "仅关闭入睡联动打开的勿扰，不动你手动开的",
                    checked = wakeOff,
                    onCheckedChange = {
                        wakeOff = it
                        SourceSettings.setSleepDndOffOnWake(context, it)
                        onRefreshState()
                    }
                )
                SuperSwitch(
                    title = "入睡时暂停媒体播放",
                    summary = "发一次暂停键，30 秒冷却，通话中不打断",
                    checked = pauseMedia,
                    onCheckedChange = {
                        pauseMedia = it
                        SourceSettings.setSleepPauseMedia(context, it)
                    }
                )
                SuperArrow(
                    title = "读取手表状态",
                    summary = "立即查询一次电量并刷新小组件与磁贴",
                    onClick = {
                        dev.wristkit.wristlink.WatchStatusQuery.query(context) { result ->
                            if (result != null && result.battery() >= 0) {
                                dev.wristkit.wristlink.WatchStatusQuery.store(context, result)
                                dev.wristkit.wristlink.WatchBatteryWidget.requestUpdate(context)
                                dev.wristkit.wristlink.WatchBatteryTileService.requestUpdate(context)
                                Toast.makeText(
                                    context,
                                    "手表电量 ${result.battery()}%" +
                                        (if (result.charging()) "（充电中）" else "") +
                                        (result.at().let { at ->
                                            val t = dev.wristkit.wristlink.WatchStatusCache.timeLabel(at)
                                            if (t.isEmpty()) "" else " · 更新于 $t"
                                        }),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    "读取失败：华为运动健康 :PhoneService 未应答",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    val active = picker
    if (active != null) {
        val presets = when (active) {
            ThresholdPicker.WATCH_LOW, ThresholdPicker.PHONE_LOW -> listOf(10, 15, 20, 25, 30)
            ThresholdPicker.WATCH_CHARGE -> listOf(80, 85, 90, 95, 100)
        }
        val current = when (active) {
            ThresholdPicker.WATCH_LOW -> watchLowThreshold
            ThresholdPicker.PHONE_LOW -> phoneLowThreshold
            ThresholdPicker.WATCH_CHARGE -> watchChargedThreshold
        }
        ThresholdPickerDialog(
            title = when (active) {
                ThresholdPicker.WATCH_LOW -> "手表低电阈值"
                ThresholdPicker.PHONE_LOW -> "手机低电阈值"
                ThresholdPicker.WATCH_CHARGE -> "手表充电阈值"
            },
            presets = presets,
            current = current,
            onPick = { value ->
                when (active) {
                    ThresholdPicker.WATCH_LOW -> {
                        watchLowThreshold = value
                        SourceSettings.setBatteryWatchLowThreshold(context, value)
                    }
                    ThresholdPicker.PHONE_LOW -> {
                        phoneLowThreshold = value
                        SourceSettings.setBatteryPhoneLowThreshold(context, value)
                    }
                    ThresholdPicker.WATCH_CHARGE -> {
                        watchChargedThreshold = value
                        SourceSettings.setBatteryWatchChargedThreshold(context, value)
                    }
                }
                picker = null
            },
            onDismiss = { picker = null }
        )
    }
}

private enum class ThresholdPicker { WATCH_LOW, PHONE_LOW, WATCH_CHARGE }

@Composable
private fun ThresholdPickerDialog(
    title: String,
    presets: List<Int>,
    current: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    // 独立 Dialog 窗口：布局内浮层会被排到 LazyColumn 下方，滚出屏幕外。
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(Modifier.padding(24.dp).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                presets.forEach { value ->
                    BasicComponent(
                        title = "$value%",
                        summary = if (value == current) "当前" else null,
                        onClick = { onPick(value) }
                    )
                }
                Spacer(Modifier.height(8.dp))
                ActionButton(text = "取消", onClick = onDismiss)
            }
        }
    }
}
