package dev.wristkit.ui

import android.widget.Toast
import dev.wristkit.PlatformProfile
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Centered Miuix onboarding & self-check dialog modeled on WristMirror's
 * `IntroductionDialog` + `CenteredIntroductionHost` and HomeDocks' status banners.
 */
@Composable
internal fun OnboardingCheckDialog(
    showState: MutableState<Boolean>,
    state: UnifiedConfigState,
    onRefresh: () -> Unit,
    onAcknowledge: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var repairing by remember { mutableStateOf(false) }

    val lsp = state.lsposed
    val needsPermRepair = !state.healthNotificationListenerEnabled
        || (PlatformProfile.supportsDndLinkage() && !state.dndPolicyGranted)
    val coreReady = state.canWrite && state.hostInstalled && (state.inProcessMode || lsp.isCoreReady)

    CenteredMiuixDialogHost(
        show = showState.value,
        onDismissRequest = {
            if (coreReady) onAcknowledge() else showState.value = false
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "环境与权限自检",
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface
            )

            HomeDocksBanner(
                title = when {
                    state.inProcessMode -> "宿主内置直连模式"
                    state.rootAvailable -> "已获得 Root 权限"
                    else -> "未获得 Root 权限"
                },
                detail = when {
                    state.inProcessMode -> "当前在运动健康进程内运行，可直接写入配置"
                    state.rootAvailable -> "支持跨进程写入配置、核对作用域与一键重启运动健康"
                    else -> "请授予 Root 权限后再点击重新检测"
                },
                ok = state.canWrite,
                actionLabel = if (state.canWrite) null else "重新检测",
                onAction = if (state.canWrite) null else onRefresh
            )

            if (!state.inProcessMode) {
                // 来源采集作用域随平台改名：小米=通知管理，ColorOS=系统界面。
                val sourceScopeName = if (PlatformProfile.hasSourceCatalog()) "通知管理" else "系统界面"
                val scopeDetail = if (lsp.isCoreReady) {
                    buildString {
                        append("运动健康✓")
                        append(if (lsp.scopedNotification) "  ${sourceScopeName}✓" else "  ${sourceScopeName}未勾")
                        if (PlatformProfile.supportsAlarmLinkage()) {
                            append(if (lsp.scopedClock) "  时钟✓" else "  时钟未勾")
                        }
                    }
                } else {
                    lsp.detail
                }
                HomeDocksBanner(
                    title = if (lsp.isCoreReady) "已勾选 LSPosed 作用域" else lsp.headline,
                    detail = scopeDetail,
                    ok = lsp.isCoreReady,
                    actionLabel = if (lsp.isCoreReady) null else "去设置",
                    onAction = if (lsp.isCoreReady) null else ({ LsposedProbe.openLsposedManager(context) })
                )
            }

            if (!state.inProcessMode) {
                HomeDocksBanner(
                    title = when (state.hookStatus) {
                        "ready", "paused" -> "已确认挂载"
                        "partial" -> "部分精简功能初始化失败"
                        "failed" -> "模块初始化失败"
                        else -> "未确认挂载"
                    },
                    detail = when (state.hookStatus) {
                        "ready" -> "华为运动健康已加载精简规则"
                        "paused" -> "模块已挂载，精简总开关处于关闭状态"
                        "partial", "failed" -> "可导出诊断日志检查失败项"
                        else -> "请启用模块、勾选华为运动健康并重启，再重新检测"
                    },
                    ok = state.hookStatus == "ready" || state.hookStatus == "paused",
                    actionLabel = "重新检测",
                    onAction = onRefresh
                )
            }

            if (!state.inProcessMode) {
                val liveSourceName = "超级岛焦点通知"
                val liveShortName = "超级岛"
                HomeDocksBanner(
                    title = if (state.healthNotificationListenerEnabled) {
                        "运动健康通知使用权已开启"
                    } else {
                        "未开启运动健康通知使用权"
                    },
                    detail = if (state.healthNotificationListenerEnabled) {
                        "${liveSourceName}可实时转换为手表实况窗"
                    } else {
                        "${liveShortName}实况窗必需权限，请开启华为运动健康的通知使用权"
                    },
                    ok = state.healthNotificationListenerEnabled,
                    actionLabel = if (state.healthNotificationListenerEnabled) {
                        null
                    } else if (state.rootAvailable) {
                        "一键开启"
                    } else {
                        "去开启"
                    },
                    onAction = if (state.healthNotificationListenerEnabled) {
                        null
                    } else {
                        {
                            if (state.rootAvailable) {
                                scope.launch {
                                    val ok = ConfigStore.enableHealthNotificationListenerViaRoot(context)
                                    onRefresh()
                                    if (!ok) openNotificationListenerSettings(context)
                                }
                            } else {
                                openNotificationListenerSettings(context)
                            }
                        }
                    }
                )

                // 勿扰联动仅小米系提供。
                if (PlatformProfile.supportsDndLinkage()) {
                    val dndAndNotifOk = state.dndPolicyGranted
                    HomeDocksBanner(
                        title = if (dndAndNotifOk) "勿扰控制权限已开启" else "缺少勿扰控制权限",
                        detail = if (dndAndNotifOk) {
                            "允许手表免打扰状态同步到小米手机"
                        } else {
                            "手表同步手机勿扰需要该权限"
                        },
                        ok = dndAndNotifOk,
                        actionLabel = if (dndAndNotifOk) {
                            null
                        } else if (state.rootAvailable) {
                            "一键修复"
                        } else {
                            "去授权"
                        },
                        onAction = if (dndAndNotifOk) {
                            null
                        } else {
                            {
                                if (state.rootAvailable) {
                                    scope.launch {
                                        repairing = true
                                        ConfigStore.repairAllPermissionsViaRoot(context)
                                        repairing = false
                                        onRefresh()
                                        Toast.makeText(context, "已自动补齐权限", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    openDndPolicySettings(context)
                                }
                            }
                        }
                    )
                }
            }

            Text(
                text = "配置完成后点击首页「重启运动健康」，首次打开运动健康会显示优化生效提示。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )

            Spacer(Modifier.height(2.dp))

            if (state.rootAvailable && needsPermRepair) {
                ActionButton(
                    text = if (repairing) "正在修复权限…" else "一键自动修复缺失权限",
                    primary = true,
                    enabled = !repairing,
                    onClick = {
                        scope.launch {
                            repairing = true
                            ConfigStore.repairAllPermissionsViaRoot(context)
                            repairing = false
                            onRefresh()
                            Toast.makeText(context, "已通过 Root 自动授予权限", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ActionButton(
                    text = "重新检测",
                    onClick = onRefresh,
                    modifier = Modifier.weight(1f)
                )
                ActionButton(
                    text = if (coreReady) "我已了解" else "稍后处理",
                    primary = !(state.rootAvailable && needsPermRepair),
                    onClick = {
                        if (coreReady) onAcknowledge() else showState.value = false
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
