package dev.wristkit.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.wristkit.R
import dev.wristkit.ui.glass.LiquidGlassBarView
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val glassBarHeight = 96.dp
private const val ITEM_PADDING_DP = 20
private val glassLabels = listOf("首页", "净化", "联动", "设置")
private val glassIcons = intArrayOf(
    R.drawable.wristtrim_nav_home, R.drawable.wristtrim_nav_trim,
    R.drawable.wristtrim_nav_watch, R.drawable.wristtrim_nav_settings
)

/** 宿主内直连时 context 属于宿主，R.drawable 会解析到宿主资源表而落空——用模块包上下文取。 */
private fun moduleDrawable(context: Context, resId: Int): android.graphics.drawable.Drawable? {
    if (context.packageName == "dev.wristkit") {
        return runCatching { context.getDrawable(resId) }.getOrNull()
    }
    return runCatching {
        InAppMiuixHost.moduleResources(context)?.getDrawable(resId)
    }.getOrNull() ?: runCatching {
        context.createPackageContext(
            "dev.wristkit",
            Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
        ).resources.getDrawable(resId)
    }.getOrNull()
}

private class GlassTabs(context: Context, val pages: List<Int>) : FrameLayout(context) {
    val bar = LiquidGlassBarView(context)
    private val entries: List<LinearLayout>
    var selected = -1
        private set

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        bar.layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val inset = dp(ITEM_PADDING_DP)
        bar.setPadding(inset, inset, inset, inset)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        bar.addView(row, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        entries = pages.map { page ->
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val label = glassLabels[page]
                contentDescription = label
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                addView(ImageView(context).apply {
                    moduleDrawable(context, glassIcons[page])?.let { setImageDrawable(it) }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(TextView(context).apply {
                    text = label
                    textSize = 11f
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    maxLines = 1
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                row.addView(this, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            }
        }
        bar.setItems(*entries.toTypedArray())
    }

    fun updateSelection(index: Int, foreground: Int, accent: Int) {
        if (selected != index) {
            bar.setSelectedIndex(index, animate = selected >= 0)
            selected = index
        }
        entries.forEachIndexed { itemIndex, item ->
            val active = itemIndex == index
            val tint = if (active) accent else foreground
            item.isSelected = active
            (item.getChildAt(0) as ImageView).setColorFilter(tint)
            (item.getChildAt(1) as TextView).setTextColor(tint)
        }
    }

    fun setSelectionListener(select: (Int) -> Unit) {
        bar.setOnItemSelectedListener { select(it) }
        entries.forEachIndexed { index, item ->
            item.accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    info.isClickable = true
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                }

                override fun performAccessibilityAction(
                    host: View, action: Int, args: android.os.Bundle?
                ): Boolean {
                    if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                        select(index)
                        return true
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
}

@Composable
internal fun GlassNavigation(
    pages: List<Int>,
    selected: Int,
    backdropRoot: View,
    renderer: (android.graphics.Canvas) -> Unit,
    onBarChanged: (LiquidGlassBarView?) -> Unit,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MiuixTheme.colorScheme
    val listener = rememberUpdatedState(onSelect)
    Box(modifier.fillMaxWidth().navigationBarsPadding().height(glassBarHeight)) {
        AndroidView(
            factory = { context ->
                GlassTabs(context, pages).apply {
                    setSelectionListener { listener.value(it) }
                    onBarChanged(bar)
                }
            },
            modifier = Modifier.matchParentSize(),
            update = { view ->
                view.bar.setBackdrop(backdropRoot)
                view.bar.setBackdropRenderer(renderer)
                view.bar.setNightMode(colors.background.luminance() < 0.35f)
                view.bar.setAccentColor(colors.primary.toArgb())
                view.updateSelection(selected, colors.onSurface.toArgb(), colors.primary.toArgb())
            },
            onRelease = { view ->
                view.bar.setBackdropRenderer(null)
                view.bar.setBackdrop(null)
                onBarChanged(null)
            }
        )
        Row(
            Modifier.fillMaxWidth().align(Alignment.Center).padding(horizontal = ITEM_PADDING_DP.dp)
                .height(56.dp)
        ) {
            pages.forEachIndexed { index, page ->
                Box(
                    Modifier.weight(1f).height(56.dp).semantics {
                        contentDescription = glassLabels[page]
                        role = Role.Tab
                        this.selected = index == selected
                        onClick { onSelect(index); true }
                    }
                )
            }
        }
    }
}
