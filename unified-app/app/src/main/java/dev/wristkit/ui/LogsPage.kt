package dev.wristkit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class LogEvent(
    val fullTime: String,
    val process: String,
    val code: String,
    val detail: String,
    val error: Boolean
)

private val eventLine = Regex(
    """^[* ] (\d{4}-\d\d-\d\d \d\d:\d\d:\d\d) pid=(\d+) ([A-Z][A-Z0-9_]*)(.*)$"""
)

/** 按图四排版重写的日志页：搜索、模块日志/详细日志、错误红叉卡片。 */
@Composable
internal fun LogsPage(
    onExportFile: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var report by remember { mutableStateOf("正在读取运行日志…") }
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf(TextFieldValue("")) }

    LaunchedEffect(Unit) {
        report = ConfigStore.collectDiagnosticReport(context)
    }

    val processNames = remember(report) {
        Regex("""运行进程 · (.*)""").find(report)?.groupValues?.getOrNull(1)
            ?.split(", ")?.mapNotNull { part ->
                val name = part.substringBefore("=")
                val pid = part.substringAfter("=").trim()
                pid to name
            }?.toMap().orEmpty()
    }

    val events = remember(report) {
        report.lineSequence().mapNotNull { line ->
            val match = eventLine.matchEntire(line) ?: return@mapNotNull null
            val (time, pid, code, detail) = match.destructured
            val error = detail.contains("error=")
                || code.contains("FAILED")
                || code.contains("UNAVAILABLE")
                || code.contains("NO_SEND")
            LogEvent(
                fullTime = time,
                process = processNames[pid] ?: "pid=$pid",
                code = code,
                detail = detail.trim(),
                error = error
            )
        }.toList().reversed()
    }

    val filtered = remember(events, query) {
        val q = query.text.trim()
        if (q.isEmpty()) events
        else events.filter {
            it.code.contains(q, true) || it.detail.contains(q, true) || it.process.contains(q, true)
        }
    }

    CollapsingPage(title = "日志", onBack = onBack) { insets, scrollModifier ->
        LazyColumn(
            modifier = scrollModifier.fillMaxSize().consumeWindowInsets(insets),
            contentPadding = pageContentPadding(insets),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "⌕",
                        fontSize = 20.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(end = 2.dp)
                    )
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = MiuixTheme.colorScheme.onSurface,
                            fontSize = 14.sp
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) { inner ->
                        if (query.text.isEmpty()) {
                            Text(
                                text = "搜索",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                fontSize = 14.sp
                            )
                        }
                        inner()
                    }
                    Text(
                        text = "↧",
                        fontSize = 20.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .padding(horizontal = 6.dp)
                            .clickableSafe { onExportFile() }
                    )
                }
            }

            item(key = "tabs") {
                MiuixBlueTabRow(
                    tabs = listOf("模块日志", "详细日志"),
                    selectedIndex = tab,
                    onSelected = { tab = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            if (tab == 0) {
                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = "暂无结构化事件。打开功能后重启对应进程再试。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)
                        )
                    }
                }
                items(filtered, key = { it.fullTime + it.code + it.detail }) { event ->
                    LogEventCard(event) {
                        scope.launch {
                            clipboard.setText(
                                androidx.compose.ui.text.AnnotatedString(
                                    "${event.fullTime} ${event.code}${event.detail}"
                                )
                            )
                        }
                    }
                }
            } else {
                item(key = "detail") {
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Text(
                            text = report,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun LogEventCard(event: LogEvent, onCopy: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (event.error) Color(0xFFE5484D) else Color(0xFF3B82F6)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (event.error) "×" else "i",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = event.code,
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = event.fullTime.substring(5),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "dev.wristkit → ${event.process}",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = event.detail.ifBlank { event.code },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 4
                )
            }
        }
    }
}

private fun Modifier.clickableSafe(onClick: () -> Unit): Modifier =
    this.clickable { onClick() }
