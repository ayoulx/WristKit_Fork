package dev.wristkit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.wristkit.wristlive.SourceSettings
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * 净化页（整页重写版）：八个子页的容器。
 *
 * 结构：选中滚动胶囊行 → 规则列表（今日/运动/设备/我的/底栏）/ 进程 / 任务。
 * 行原语全部按「卡片 + 细分割行」重新实现，不再逐层嵌套旧渲染器。
 */
@Composable
internal fun TrimPageScreen(
    selectedPage: Int,
    onSelectPage: (Int) -> Unit,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit,
    scrollModifier: Modifier,
    bottomPadding: Dp
) {
    val pages = remember { listOf("今日", "运动", "设备", "我的", "底栏", "进程", "任务") }
    val globalEnabled = state.canWrite && (state.layoutSwitches["enabled"] ?: true)

    Column(modifier = Modifier.fillMaxSize()) {
        MiuixBlueTabRow(
            tabs = pages,
            selectedIndex = selectedPage,
            onSelected = onSelectPage,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
        when (selectedPage) {
            0 -> RuleSectionList(ConfigStore.todaySections, scrollModifier, bottomPadding,
                expandedGroups, state, globalEnabled, onSetTargets)
            1 -> SportSectionList(scrollModifier, bottomPadding,
                expandedGroups, state, globalEnabled, onSetTargets)
            2 -> RuleSectionList(ConfigStore.deviceSections, scrollModifier, bottomPadding,
                expandedGroups, state, globalEnabled, onSetTargets)
            3 -> RuleSectionList(ConfigStore.mineSections, scrollModifier, bottomPadding,
                expandedGroups, state, globalEnabled, onSetTargets)
            4 -> RuleSectionList(ConfigStore.bottomNavSections, scrollModifier, bottomPadding,
                expandedGroups, state, globalEnabled, onSetTargets)
            5 -> PurgeProcessPage(scrollModifier, bottomPadding)
            6 -> PurgeTaskPage(scrollModifier, bottomPadding)
        }
    }
}

// —— 规则列表（今日/运动/设备/我的/底栏）——

@Composable
private fun RuleSectionList(
    sections: List<SectionSpec>,
    scrollModifier: Modifier,
    bottomPadding: Dp,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    LazyColumn(
        modifier = scrollModifier.fillMaxSize().overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        sections.forEach { section ->
            item(key = "sec_${section.title}") {
                SmallTitle(
                    text = section.title,
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp)
                )
            }
            item(key = "card_${section.title}") {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column {
                        section.blocks.forEachIndexed { index, block ->
                            if (index > 0) ThinDivider()
                            RuleBlock(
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
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SportSectionList(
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
        modifier = scrollModifier.fillMaxSize().overScrollVertical(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + bottomPadding)
    ) {
        item(key = "sport_top_title") {
            SmallTitle(
                text = ConfigStore.sportTopSection.title,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp)
            )
        }
        item(key = "sport_top") {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column {
                    ConfigStore.sportTopSection.blocks.forEachIndexed { index, block ->
                        if (index > 0) ThinDivider()
                        RuleBlock(block, expandedGroups, state, pageEnabled, onSetTargets, 0)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        item(key = "sport_common_title") {
            SmallTitle(text = "常用运动", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }
        commonCats.forEach { cat ->
            item(key = "sport_${cat.pageId}") {
                SportCategoryCard(cat, expandedGroups, state, pageEnabled, onSetTargets)
                Spacer(Modifier.height(10.dp))
            }
        }
        if (otherCats.isNotEmpty()) {
            item(key = "sport_other_title") {
                SmallTitle(text = "其他分类", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
            }
            otherCats.forEach { cat ->
                item(key = "sport_o_${cat.pageId}") {
                    SportCategoryCard(cat, expandedGroups, state, pageEnabled, onSetTargets)
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
}

@Composable
private fun SportCategoryCard(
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

    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column {
            ExpandGroupHeader(
                title = cat.title,
                summary = if (tabHidden) "已隐藏分类" else "已隐藏 $active / $total",
                expanded = expanded,
                checked = tabHidden,
                enabled = pageEnabled,
                onToggleExpand = { expandedGroups[expandKey] = !expanded },
                onCheckedChange = { onSetTargets(listOf(tabTarget), it) }
            )
            if (expanded) {
                val subEnabled = pageEnabled && !tabHidden
                cat.sections.flatMap { it.blocks }.forEach { block ->
                    ThinDivider()
                    RuleBlock(block, expandedGroups, state, subEnabled, onSetTargets, 1)
                }
            }
        }
    }
}

// —— 规则行原语 ——

@Composable
private fun RuleBlock(
    block: SettingBlock,
    expandedGroups: MutableMap<String, Boolean>,
    state: UnifiedConfigState,
    pageEnabled: Boolean,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit,
    indentLevel: Int
) {
    val rowPadding = remember(indentLevel) {
        PaddingValues(start = 16.dp + (indentLevel * 16).dp, end = 16.dp, top = 13.dp, bottom = 13.dp)
    }
    val childPadding = remember(indentLevel) {
        PaddingValues(start = 32.dp + (indentLevel * 16).dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
    }
    when (block) {
        is SettingBlock.Single -> SuperSwitch(
            title = block.label,
            summary = block.summary,
            checked = ConfigStore.isTargetChecked(state, block.target),
            enabled = pageEnabled,
            insideMargin = rowPadding,
            onCheckedChange = { onSetTargets(listOf(block.target), it) }
        )

        is SettingBlock.ContainerGroup -> {
            val parentChecked = ConfigStore.isTargetChecked(state, block.parentTarget)
            val expanded = expandedGroups[block.id] ?: block.defaultExpanded
            val childActive = block.children.count { ConfigStore.isTargetChecked(state, it.target) }
            ExpandGroupSemantics(
                title = block.parentLabel,
                summary = block.parentSummary ?: if (parentChecked) "已隐藏整组"
                else "已隐藏 $childActive / ${block.children.size}",
                expanded = expanded,
                checked = parentChecked,
                enabled = pageEnabled,
                insideMargin = rowPadding,
                onToggleExpand = { expandedGroups[block.id] = !expanded },
                onCheckedChange = { onSetTargets(listOf(block.parentTarget), it) },
                children = block.children,
                childChecked = { child ->
                    if (parentChecked) true else ConfigStore.isTargetChecked(state, child.target)
                },
                childEnabled = pageEnabled && !parentChecked,
                childPadding = childPadding,
                onSetTargets = onSetTargets
            )
        }

        is SettingBlock.AggregateGroup -> {
            val childTargets = block.children.map { it.target }
            val checkedCount = block.children.count { ConfigStore.isTargetChecked(state, it.target) }
            val allChecked = block.children.isNotEmpty() && checkedCount == block.children.size
            val expanded = expandedGroups[block.id] ?: block.defaultExpanded
            ExpandGroupSemantics(
                title = block.masterLabel,
                summary = block.masterSummary ?: "已隐藏 $checkedCount / ${block.children.size}",
                expanded = expanded,
                checked = allChecked,
                enabled = pageEnabled,
                insideMargin = rowPadding,
                onToggleExpand = { expandedGroups[block.id] = !expanded },
                onCheckedChange = { onSetTargets(childTargets, it) },
                children = block.children,
                childChecked = { child -> ConfigStore.isTargetChecked(state, child.target) },
                childEnabled = pageEnabled,
                childPadding = childPadding,
                onSetTargets = onSetTargets
            )
        }
    }
}

/** 展开组：标题行（开关 + 展开箭头）+ 子行。展开行容器自带细分割。 */
@Composable
private fun ExpandGroupSemantics(
    title: String,
    summary: String,
    expanded: Boolean,
    checked: Boolean,
    enabled: Boolean,
    insideMargin: PaddingValues,
    onToggleExpand: () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    children: List<ChildSwitchSpec>,
    childChecked: (ChildSwitchSpec) -> Boolean,
    childEnabled: Boolean,
    childPadding: PaddingValues,
    onSetTargets: (List<SwitchTarget>, Boolean) -> Unit
) {
    Column {
        ExpandGroupHeader(
            title = title,
            summary = summary,
            expanded = expanded,
            checked = checked,
            enabled = enabled,
            insideMargin = insideMargin,
            onToggleExpand = onToggleExpand,
            onCheckedChange = onCheckedChange
        )
        if (expanded) {
            children.forEach { child ->
                ThinDivider()
                SuperSwitch(
                    title = child.label,
                    summary = child.summary,
                    checked = childChecked(child),
                    enabled = childEnabled,
                    insideMargin = childPadding,
                    onCheckedChange = { onSetTargets(listOf(child.target), it) }
                )
            }
        }
    }
}

/** 组标题行：整行可点展开；右侧开关独立可点。 */
@Composable
private fun ExpandGroupHeader(
    title: String,
    summary: String,
    expanded: Boolean,
    checked: Boolean,
    enabled: Boolean,
    insideMargin: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
    onToggleExpand: () -> Unit,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onToggleExpand)
            .padding(insideMargin),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                color = if (enabled) MiuixTheme.colorScheme.onSurface
                else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (summary.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SuperSwitch(
            title = "",
            summary = "",
            checked = checked,
            enabled = enabled,
            insideMargin = PaddingValues(0.dp),
            onCheckedChange = onCheckedChange
        )
        Text(
            text = if (expanded) "▴" else "▾",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

// —— 进程页：保活 / 进程释放 / 通知管理与时钟 ——

@Composable
private fun PurgeProcessPage(scrollModifier: Modifier, bottomPadding: Dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var keepalive by remember { mutableStateOf(SourceSettings.isKeepalive(context)) }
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
        item(key = "purge_proc_title") {
            SmallTitle(text = "进程净化", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }
        item(key = "purge_proc_card") {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column {
                    SuperSwitch(
                        title = "保活华为运动健康",
                        summary = "守护 :PhoneService，被杀后自动拉起；与进程净化不冲突",
                        checked = keepalive,
                        onCheckedChange = {
                            keepalive = it
                            SourceSettings.setKeepalive(context, it)
                            dev.wristkit.keepalive.HostKeepAlive.schedule(context)
                        }
                    )
                    ThinDivider()
                    SuperSwitch(
                        title = "释放闲置主进程",
                        summary = "后台空闲 5 分钟后释放主界面进程，保留联动服务",
                        checked = releaseMain,
                        onCheckedChange = {
                            releaseMain = it
                            SourceSettings.setPurgeSwitch(context, "purge.release_main", it)
                        }
                    )
                    ThinDivider()
                    SuperSwitch(
                        title = "退后台彻底净化",
                        summary = "切后台、锁屏或划卡后释放主界面与辅助进程",
                        checked = releaseOnTaskRemoved,
                        onCheckedChange = {
                            releaseOnTaskRemoved = it
                            SourceSettings.setPurgeSwitch(context, "purge.release_on_task_removed", it)
                        }
                    )
                }
            }
        }
        item(key = "purge_restart_title") {
            Spacer(Modifier.height(6.dp))
            SmallTitle(text = "重启组件", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }
        item(key = "purge_restart_card") {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column {
                    NavRow(
                        title = "重启通知管理",
                        detail = "让后台图标与通知拦截钩子加载最新版本",
                        onClick = { scope.launch { ConfigStore.restartNotificationManagerWithDetail() } }
                    )
                    ThinDivider()
                    NavRow(
                        title = "重启系统时钟",
                        detail = "让闹钟同步钩子加载最新版本",
                        onClick = { scope.launch { ConfigStore.restartDeskClockWithDetail() } }
                    )
                }
            }
        }
        item(key = "purge_proc_note") {
            Spacer(Modifier.height(12.dp))
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(
                    text = "说明：净化只动主界面与辅助进程，:PhoneService / :DaemonService 始终保留（手表联动与通知监听）。修改开关后需重启运动健康生效。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

// —— 任务页：监控/遥测/启动冗余 + 周期任务 ——

@Composable
private fun PurgeTaskPage(scrollModifier: Modifier, bottomPadding: Dp) {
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
        item(key = "purge_task_title") {
            SmallTitle(text = "任务精简", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }
        item(key = "purge_task_card") {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column {
                    SuperSwitch(
                        title = "关闭监控与 ANR 收集",
                        summary = "停用性能监控与 APMS 采集，不影响前台使用",
                        checked = disableMonitors,
                        onCheckedChange = {
                            disableMonitors = it
                            SourceSettings.setPurgeSwitch(context, "purge.disable_monitors", it)
                        }
                    )
                    ThinDivider()
                    SuperSwitch(
                        title = "关闭日志上传与遥测",
                        summary = "拦截 DFX 日志上报与设备诊断接收器",
                        checked = disableTelemetry,
                        onCheckedChange = {
                            disableTelemetry = it
                            SourceSettings.setPurgeSwitch(context, "purge.disable_telemetry", it)
                        }
                    )
                    ThinDivider()
                    SuperSwitch(
                        title = "精简启动冗余 SDK",
                        summary = "跳过海外推送、广告预加载与自动更新检查",
                        checked = trimSdks,
                        onCheckedChange = {
                            trimSdks = it
                            SourceSettings.setPurgeSwitch(context, "purge.trim_startup_sdks", it)
                        }
                    )
                }
            }
        }
        item(key = "purge_period_title") {
            Spacer(Modifier.height(6.dp))
            SmallTitle(text = "周期任务", insideMargin = PaddingValues(horizontal = 16.dp, vertical = 2.dp))
        }
        item(key = "purge_period_card") {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column {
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
                        ThinDivider()
                        NavRow(
                            title = "后台云同步间隔",
                            detail = "当前 ${cloudHours} 小时（点按循环 1–12）",
                            onClick = {
                                cloudHours = if (cloudHours >= 12) 1 else cloudHours + 1
                                SourceSettings.setPurgeHours(context, "purge.cloud_hours", cloudHours)
                            }
                        )
                        ThinDivider()
                        NavRow(
                            title = "账号刷新间隔",
                            detail = "当前 ${tokenHours} 小时（点按循环 1–12）",
                            onClick = {
                                tokenHours = if (tokenHours >= 12) 1 else tokenHours + 1
                                SourceSettings.setPurgeHours(context, "purge.token_hours", tokenHours)
                            }
                        )
                    }
                }
            }
        }
    }
}
