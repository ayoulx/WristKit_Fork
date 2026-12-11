package dev.wristkit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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

/** 日志页：搜索 + 模块日志/详细日志 + 错误红叉事件卡；key 用下标，避免重复 key 闪退。 */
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

    val loadLogs: () -> Unit = {
        scope.launch {
            report = runCatching { ConfigStore.collectDiagnosticReport(context) }
                .getOrDefault("读取日志失败。")
        }
    }
    LaunchedEffect(Unit) { loadLogs() }

    val processNames = remember(report) {
        Regex("""运行进程 · (.*)""").find(report)?.groupValues?.getOrNull(1)
            ?.split(", ")?.mapNotNull { part ->
                part.substringAfter("=").trim() to part.substringBefore("=")
            }?.toMap().orEmpty()
    }

    val events = remember(report) {
        report.lineSequence().mapNotNull { line ->
            val match = eventLine.matchEntire(line) ?: return@mapNotNull null
            val (time, pid, code, detail) = match.destructured
            // 只有真异常（error= / *_FAILED）标红；*_UNAVAILABLE 是可选路径不可用。
            val error = detail.contains("error=") || code.contains("FAILED")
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
            item(key = "toolbar") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = iconSearch(),
                            contentDescription = "搜索",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) { inner ->
                        if (query.text.isEmpty()) {
                            Text(
                                "搜索",
                                fontSize = 14.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        inner()
                    }
                    Box(
                        Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                            .clickable {
                                scope.launch {
                                    val summary = ConfigStore.clearLogs(context)
                                    android.widget.Toast.makeText(
                                        context,
                                        summary ?: "清理完成",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                    loadLogs()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = iconDelete(),
                            contentDescription = "清理日志",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Box(
                        Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).clickable { onExportFile() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = iconFileDownload(),
                            contentDescription = "导出日志",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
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
                // 用下标作 key：同一时刻不同进程的相同事件不会触发重复 key 崩溃。
                items(filtered.size) { index -> LogEventCard(filtered[index]) {
                    val event = filtered[index]
                    clipboard.setText(AnnotatedString("${event.fullTime} ${event.code}${event.detail}"))
                    android.widget.Toast.makeText(context, "已复制该条日志", android.widget.Toast.LENGTH_SHORT).show()
                } }
            } else {
                item(key = "detail") {
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Text(
                            text = remember(report, query) {
                                val q = query.text.trim()
                                if (q.isEmpty()) report
                                else report.lineSequence()
                                    .filter { it.contains(q, ignoreCase = true) }
                                    .joinToString("\n")
                                    .ifBlank { "没有匹配的日志行。" }
                            },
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
            .clickable { onCopy() }
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (event.error) Color(0xFFE5484D) else Color(0xFF3B82F6)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (event.error) "E" else "I",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = event.code.replace("_", "_\u200B"),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = event.fullTime.substring(5),
                        fontSize = 10.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "dev.wristkit → ${event.process}",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = event.detail.ifBlank { event.code }.replace("_", "_\u200B"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface
                )
            }
        }
    }
}
