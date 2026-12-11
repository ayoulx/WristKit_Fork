package dev.wristkit.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * Secondary segmented TabRow with HyperOS Miuix Blue selected capsule background.
 * Dynamically computes per-tab minWidth so 4-tab and 5-tab bars ("今日/运动/设备/我的/底栏")
 * always fit evenly across the screen without clipping the last tab.
 */
@Composable
internal fun MiuixBlueTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    // 自绘滚动胶囊行：miuix TabRow 的固定 minWidth+内边距在 7 个子页时把
    // 标签挤成「…」。LazyRow + 选中自动滚动，保证当前页永远可见。
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        listState.animateScrollToItem(selectedIndex)
    }
    LazyRow(
        modifier = modifier,
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        itemsIndexed(tabs) { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) MiuixTheme.colorScheme.primary
                        else Color.Transparent
                    )
                    .clickable { onSelected(index) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.body2,
                    color = if (selected) MiuixTheme.colorScheme.onPrimary
                    else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1
                )
            }
        }
    }
}

/** 紧凑状态卡：状态点 + 标题/说明，一张小卡，无大图标。 */
@Composable
internal fun CompactStatusCard(
    ok: Boolean,
    title: String,
    meta: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        showIndication = true,
        pressFeedbackType = PressFeedbackType.Tilt
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (ok) Color(0xFF4ADE80) else Color(0xFFEF4444))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = meta,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** 原生清单风格的分组细分割线。 */
@Composable
internal fun ThinDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .height(0.6.dp)
            .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f))
    )
}

/**
 * 原生清单风格的状态行：小状态点 + 标题/说明 + 可选右侧动作。
 * 无卡片、无底色；由父级 Column 用细分割线分组。
 */
@Composable
internal fun StatusDotRow(
    title: String,
    detail: String,
    ok: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(50))
                .background(if (ok) Color(0xFF4ADE80) else Color(0xFFEF4444))
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MiuixTheme.textStyles.body1, maxLines = 1)
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (actionLabel != null && onAction != null) {
            Text(
                text = actionLabel,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onAction() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

/** 原生清单风格的操作行：标题/说明 + 右箭头。 */
@Composable
internal fun NavRow(
    title: String,
    detail: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                color = if (enabled) MiuixTheme.colorScheme.onSurface
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            text = "›",
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

/**
 * WristMirror `SectionCard`: Card with 16.dp insideMargin and zero internal dividers.
 */
@Composable
internal fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(16.dp),
        content = content
    )
}

/**
 * WristMirror `ActionButton`: authentic Miuix `Button` with 16.dp squircle cornerRadius
 * and `PaddingValues(horizontal = 16.dp, vertical = 13.dp)`.
 */
@Composable
internal fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    destructive: Boolean = false,
    disabledHint: String? = null
) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    val colors = when {
        destructive -> ButtonDefaults.buttonColorsPrimary().copy(
            color = scheme.error,
            disabledColor = scheme.error,
            contentColor = Color.White,
            disabledContentColor = Color.White
        )
        primary -> ButtonDefaults.buttonColorsPrimary()
        else -> ButtonDefaults.buttonColors()
    }
    val opacity = if (destructive && !enabled) 0.38f else 1f

    Box(modifier = modifier) {
        Button(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .alpha(opacity),
            enabled = enabled,
            colors = colors,
            cornerRadius = 16.dp,
            minHeight = ButtonDefaults.MinHeight,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 13.dp)
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.button,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!enabled && !disabledHint.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        Toast.makeText(context, disabledHint, Toast.LENGTH_SHORT).show()
                    }
            )
        }
    }
}

/**
 * Exact reconstruction of WristMirror's `HomeConnectionStatusCard`:
 * 120.dp height, pastel green/coral background, cropped 110.dp bottom-end watermark icon.
 */
@Composable
internal fun WristStatusHeroCard(
    ready: Boolean,
    title: String,
    subtitle: String,
    bottomCaption: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // 跟随 App 主题而非系统主题：App 深色 + 系统浅色（或反之）时，
    // isSystemInDarkTheme() 与 onSurface（白字）会打架，卡片底色配白字看不见。
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val cardColor = when {
        ready && isDark -> Color(0xFF1A3825)
        ready -> Color(0xFFDFFAE4)
        isDark -> Color(0xFF3D1F1F)
        else -> Color(0xFFFFE8E0)
    }
    val iconTint = if (ready) Color(0xFF4ADE80) else Color(0xFFEF4444)

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = cardColor),
        onClick = onClick,
        showIndication = true,
        pressFeedbackType = PressFeedbackType.Tilt
    ) {
        Box(
            modifier = Modifier
                .height(120.dp)
                .fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .offset(27.dp, 31.dp),
                contentAlignment = Alignment.BottomEnd
            ) {
                Icon(
                    imageVector = if (ready) iconRoundCheckCircleOutline() else iconRoundErrorOutline(),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(110.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp, 10.dp),
                contentAlignment = Alignment.BottomStart
            ) {
                Text(
                    text = bottomCaption,
                    fontSize = 14.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp, 14.dp),
                contentAlignment = Alignment.TopStart
            ) {
                Column {
                    Text(
                        text = title,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            fontSize = 15.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Exact reconstruction of HomeDocks' `PermissionBanner` / `LsposedBanner`:
 * Pastel rounded inner banner inside a white Card, bare check/close icon, colored title & summary,
 * and plain colored action label on the right (no circles, no pill badges, no gray dividers).
 */
@Composable
internal fun HomeDocksBanner(
    title: String,
    detail: String,
    ok: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    // 跟随 App 主题（同英雄卡：系统/应用主题不一致时浅底配白字看不见）。
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val bgColor = when {
        ok && isDark -> Color(0xFF1B3323)
        ok -> Color(0xFFE7F4EA)
        isDark -> Color(0xFF3A1F20)
        else -> Color(0xFFF9ECEA)
    }
    val titleColor = when {
        ok && isDark -> Color(0xFF7EE29A)
        ok -> Color(0xFF2E7D32)
        isDark -> Color(0xFFFF8A80)
        else -> Color(0xFFB3261E)
    }
    val summaryColor = titleColor.copy(alpha = 0.85f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bgColor)
            .let { mod -> if (onAction != null) mod.clickable(onClick = onAction) else mod }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (ok) miuixIconCheck() else miuixIconClose(),
            contentDescription = null,
            tint = titleColor,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = titleColor
            )
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = detail,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = summaryColor
                )
            }
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = actionLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = titleColor,
                modifier = Modifier
                    .clickable(onClick = onAction)
                    .padding(vertical = 4.dp)
            )
        }
    }
}

/**
 * WristMirror `PreferenceIcon` for Settings & About rows.
 */
@Composable
internal fun PreferenceIcon(icon: ImageVector, contentDescription: String? = null) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        modifier = Modifier
            .padding(end = 6.dp)
            .size(24.dp),
        tint = MiuixTheme.colorScheme.onSurface
    )
}

/**
 * WristMirror `CollapsingPage` for main tabs and fullscreen slide-in subpages.
 */
@Composable
internal fun CollapsingPage(
    title: String,
    onBack: (() -> Unit)? = null,
    extraBottomPadding: Dp = 0.dp,
    content: @Composable (PaddingValues, Modifier) -> Unit
) {
    if (onBack != null) {
        BackHandler(onBack = onBack)
    }
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = title,
                largeTitle = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.padding(start = 12.dp)
                        ) {
                            Icon(
                                imageVector = miuixIconBack(),
                                contentDescription = "返回",
                                modifier = Modifier.size(24.dp),
                                tint = MiuixTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            )
        },
        popupHost = {}
    ) { insets ->
        val direction = LocalLayoutDirection.current
        val scrollInsets = PaddingValues(
            start = insets.calculateStartPadding(direction),
            top = insets.calculateTopPadding(),
            end = insets.calculateEndPadding(direction),
            bottom = insets.calculateBottomPadding() + extraBottomPadding
        )
        content(scrollInsets, Modifier.nestedScroll(scrollBehavior.nestedScrollConnection))
    }
}

@Composable
internal fun pageContentPadding(insets: PaddingValues): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = insets.calculateStartPadding(direction) + 12.dp,
        top = insets.calculateTopPadding() + 12.dp,
        end = insets.calculateEndPadding(direction) + 12.dp,
        bottom = insets.calculateBottomPadding() + 20.dp
    )
}

/**
 * Centered Miuix modal dialog host modeled on WristMirror's `CenteredIntroductionHost`.
 * Rendered as an in-tree full-bleed modal layer so it works identically on Android 17+
 * and inside Xposed `InAppMiuixHost` without nested WindowManager sizing issues.
 */
@Composable
internal fun CenteredMiuixDialogHost(
    show: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val latestDismiss by rememberUpdatedState(onDismissRequest)

    LaunchedEffect(show) {
        if (show) {
            visible = true
            progress.animateTo(1f, tween(220))
        } else if (visible) {
            progress.animateTo(0f, tween(180))
            visible = false
        }
    }
    if (!visible) return

    BackHandler(enabled = show) {
        latestDismiss()
    }

    val fraction = progress.value.coerceIn(0f, 1f)
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val dialogSurface = if (isDark) Color(0xFF242426) else Color.White

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.38f * fraction))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { latestDismiss() }
            )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .graphicsLayer {
                        alpha = fraction
                        scaleX = 0.92f + 0.08f * fraction
                        scaleY = 0.92f + 0.08f * fraction
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                cornerRadius = 28.dp,
                insideMargin = PaddingValues(22.dp),
                colors = CardDefaults.defaultColors(
                    color = dialogSurface,
                    contentColor = MiuixTheme.colorScheme.onSurface
                ),
                content = content
            )
        }
    }
}

// =========================================================================
// Pure-Kotlin Vector Icons (100% Xposed / InAppMiuixHost safe)
// =========================================================================

private fun svgFillIcon(name: String, pathData: String): ImageVector {
    val nodes = PathParser().parsePathString(pathData).toNodes()
    return ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(pathData = nodes, fill = SolidColor(Color.Black))
    }.build()
}

private fun svgStrokeIcon(name: String, pathData: String, strokeWidth: Float = 1.75f): ImageVector {
    val nodes = PathParser().parsePathString(pathData).toNodes()
    return ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = nodes,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        )
    }.build()
}

internal fun iconRoundCheckCircleOutline(): ImageVector = svgFillIcon(
    "RoundCheckCircleOutline",
    "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 -3.59,8 -8,8zM15.88,8.29L10,14.17l-1.88,-1.88c-0.39,-0.39 -1.02,-0.39 -1.41,0 -0.39,0.39 -0.39,1.02 0,1.41l2.59,2.59c0.39,0.39 1.02,0.39 1.41,0L17.3,9.7c0.39,-0.39 0.39,-1.02 0,-1.41 -0.39,-0.39 -1.03,-0.39 -1.42,0z"
)

internal fun iconRoundErrorOutline(): ImageVector = svgFillIcon(
    "RoundErrorOutline",
    "M12,7c0.55,0 1,0.45 1,1v4c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1L11,8c0,-0.55 0.45,-1 1,-1zM11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM12,20c-4.42,0 -8,-3.58 -8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8zM13,17h-2v-2h2v2z"
)

internal fun iconWatchOutline(): ImageVector = ImageVector.Builder(
    name = "WatchOutline", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.75f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ) {
        moveTo(8f, 5f); lineTo(8.8f, 1.5f); lineTo(15.2f, 1.5f); lineTo(16f, 5f)
        moveTo(8f, 19f); lineTo(8.8f, 22.5f); lineTo(15.2f, 22.5f); lineTo(16f, 19f)
        moveTo(7f, 5f); lineTo(17f, 5f); curveTo(18.65f, 5f, 20f, 6.35f, 20f, 8f)
        lineTo(20f, 16f); curveTo(20f, 17.65f, 18.65f, 19f, 17f, 19f)
        lineTo(7f, 19f); curveTo(5.35f, 19f, 4f, 17.65f, 4f, 16f)
        lineTo(4f, 8f); curveTo(4f, 6.35f, 5.35f, 5f, 7f, 5f); close()
        moveTo(12f, 8f); lineTo(12f, 12f); lineTo(15f, 14f)
        moveTo(22f, 9f); lineTo(22f, 12f)
    }
}.build()

internal fun iconShieldOutline(): ImageVector = ImageVector.Builder(
    name = "ShieldOutline", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.75f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ) {
        moveTo(12f, 2f); lineTo(20f, 5f); lineTo(20f, 11f)
        curveTo(20f, 16f, 16.8f, 19.9f, 12f, 22f)
        curveTo(7.2f, 19.9f, 4f, 16f, 4f, 11f); lineTo(4f, 5f); close()
        moveTo(8f, 11.5f); lineTo(11f, 14.5f); lineTo(16f, 9.5f)
    }
}.build()

internal fun iconPalette(): ImageVector = svgFillIcon(
    "Palette",
    "M12,2C6.49,2 2,6.49 2,12s4.49,10 10,10c1.38,0 2.5,-1.12 2.5,-2.5c0,-0.61 -0.23,-1.2 -0.64,-1.67c-0.08,-0.1 -0.13,-0.21 -0.13,-0.33c0,-0.28 0.22,-0.5 0.5,-0.5H16c3.31,0 6,-2.69 6,-6C22,6.04 17.51,2 12,2zM17.5,13c-0.83,0 -1.5,-0.67 -1.5,-1.5c0,-0.83 0.67,-1.5 1.5,-1.5s1.5,0.67 1.5,1.5C19,12.33 18.33,13 17.5,13zM14.5,9C13.67,9 13,8.33 13,7.5C13,6.67 13.67,6 14.5,6S16,6.67 16,7.5C16,8.33 15.33,9 14.5,9zM5,11.5C5,10.67 5.67,10 6.5,10S8,10.67 8,11.5C8,12.33 7.33,13 6.5,13S5,12.33 5,11.5zM11,7.5C11,8.33 10.33,9 9.5,9S8,8.33 8,7.5C8,6.67 8.67,6 9.5,6S11,6.67 11,7.5z"
)

internal fun iconLogs(): ImageVector = svgStrokeIcon(
    "Logs",
    "M6,3H18Q20,3 20,5V19Q20,21 18,21H6Q4,21 4,19V5Q4,3 6,3ZM8,8H16M8,12H16M8,16H13"
)

internal fun iconRoundInfo(): ImageVector = svgFillIcon(
    "RoundInfo",
    "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,17c-0.55,0 -1,-0.45 -1,-1v-4c0,-0.55 0.45,-1 1,-1s1,0.45 1,1v4c0,0.55 -0.45,1 -1,1zM13,9h-2L11,7h2v2z"
)

internal fun iconGithubMono(): ImageVector = svgFillIcon(
    "GithubMono",
    "M12,0.297c-6.63,0 -12,5.373 -12,12 0,5.303 3.438,9.8 8.205,11.385 0.6,0.113 0.82,-0.258 0.82,-0.577 0,-0.285 -0.01,-1.04 -0.015,-2.04 -3.338,0.724 -4.042,-1.61 -4.042,-1.61C4.422,18.07 3.633,17.7 3.633,17.7c-1.087,-0.744 0.084,-0.729 0.084,-0.729 1.205,0.084 1.838,1.236 1.838,1.236 1.07,1.835 2.809,1.305 3.495,0.998 0.108,-0.776 0.417,-1.305 0.76,-1.605 -2.665,-0.3 -5.466,-1.332 -5.466,-5.93 0,-1.31 0.465,-2.38 1.235,-3.22 -0.135,-0.303 -0.54,-1.523 0.105,-3.176 0,0 1.005,-0.322 3.3,1.23 0.96,-0.267 1.98,-0.399 3,-0.405 1.02,0.006 2.04,0.138 3,0.405 2.28,-1.552 3.285,-1.23 3.285,-1.23 0.645,1.653 0.24,2.873 0.12,3.176 0.765,0.84 1.23,1.91 1.23,3.22 0,4.61 -2.805,5.625 -5.475,5.92 0.42,0.36 0.81,1.096 0.81,2.22 0,1.606 -0.015,2.896 -0.015,3.286 0,0.315 0.21,0.69 0.825,0.57C20.565,22.092 24,17.592 24,12.297c0,-6.627 -5.373,-12 -12,-12"
)

internal fun iconFileUpload(): ImageVector = svgFillIcon(
    "FileUpload",
    "M9,16h6v-6h4l-7,-7 -7,7h4zM5,18h14v2L5,20z"
)

internal fun iconFileDownload(): ImageVector = svgFillIcon(
    "FileDownload",
    "M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z"
)

internal fun iconSave(): ImageVector = svgFillIcon(
    "Save",
    "M17,3H5c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V7l-4,-4zM12,19c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3 3,1.34 3,3 -1.34,3 -3,3zM15,9H5V5h10v4z"
)

internal fun iconContentCopy(): ImageVector = svgStrokeIcon(
    "ContentCopy",
    "M8,7H19V21H8Z M15,3H4V17",
    strokeWidth = 1.8f
)

internal fun iconAutorenew(): ImageVector = svgFillIcon(
    "Autorenew",
    "M12,6v1.79c0,0.45 0.54,0.67 0.85,0.35l2.79,-2.79c0.2,-0.2 0.2,-0.51 0,-0.71l-2.79,-2.79c-0.31,-0.31 -0.85,-0.09 -0.85,0.36L12,4c-4.42,0 -8,3.58 -8,8 0,1.04 0.2,2.04 0.57,2.95 0.27,0.67 1.13,0.85 1.64,0.34 0.27,-0.27 0.38,-0.68 0.23,-1.04C6.15,13.56 6,12.79 6,12c0,-3.31 2.69,-6 6,-6zM17.79,8.71c-0.27,0.27 -0.38,0.69 -0.23,1.04 0.28,0.7 0.44,1.46 0.44,2.25 0,3.31 -2.69,6 -6,6v-1.79c0,-0.45 -0.54,-0.67 -0.85,-0.35l-2.79,2.79c-0.2,0.2 -0.2,0.51 0,0.71l2.79,2.79c0.31,0.31 0.85,0.09 0.85,-0.35L12,20c4.42,0 8,-3.58 8,-8 0,-1.04 -0.2,-2.04 -0.57,-2.95 -0.27,-0.67 -1.13,-0.85 -1.64,-0.34z"
)

internal fun iconDelete(): ImageVector = svgFillIcon(
    "Delete",
    "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v19zM19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z"
)

internal fun miuixIconCheck(): ImageVector = ImageVector.Builder(
    name = "MiuixCheck", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 2.4f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ) {
        moveTo(4.5f, 12.5f); lineTo(9.5f, 17.5f); lineTo(19.5f, 6.5f)
    }
}.build()

internal fun miuixIconClose(): ImageVector = ImageVector.Builder(
    name = "MiuixClose", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 2.2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ) {
        moveTo(6f, 6f); lineTo(18f, 18f)
        moveTo(18f, 6f); lineTo(6f, 18f)
    }
}.build()

internal fun miuixIconBack(): ImageVector = ImageVector.Builder(
    name = "MiuixBack", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(20f, 11f); horizontalLineTo(7.83f); lineTo(13.42f, 5.41f)
        lineTo(12f, 4f); lineTo(4f, 12f); lineTo(12f, 20f); lineTo(13.41f, 18.59f)
        lineTo(7.83f, 13f); horizontalLineTo(20f); close()
    }
}.build()
