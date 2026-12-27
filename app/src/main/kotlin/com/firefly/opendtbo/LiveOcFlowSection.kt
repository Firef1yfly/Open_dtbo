package com.firefly.opendtbo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.device.FlowProgress
import com.firefly.opendtbo.device.FlowTerminalStatus
import com.firefly.opendtbo.device.LiveOcFlowRunner

/**
 * 档位描述文件流程的进度卡：当前步骤 + 步骤序号 + 解锁提示 + 实时日志 + 验收结果。
 * 遵循项目 Miuix 规范：容器用 Card(insideMargin = CardDefaults.InsideMargin)，
 * 信息行用原生 BasicComponent（不嵌套卡片、不自绘），配色/字号全部走语义 token。
 */
@Composable
fun LiveOcFlowSection(
    flowState: LiveOcFlowRunner.State,
    progress: FlowProgress,
    log: String,
    running: Boolean,
    onRestore: (() -> Unit)? = null,
    onReboot: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (flowState.startedAt <= 0L) return
    val terminal = progress.terminal
    val runningNow = running || (flowState.active && terminal == null)
    val failureReason = progress.abortReason ?: progress.terminalReason
    val scrollState = rememberScrollState()

    LaunchedEffect(log) {
        if (log.isNotEmpty()) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(),
        insideMargin = CardDefaults.InsideMargin,
    ) {
        Column {
            Text(
                text = "档位描述文件流程",
                style = MiuixTheme.textStyles.title3,
            )
            Text(
                text = buildString {
                    append(flowState.title.ifBlank { flowState.profileId.ifBlank { flowState.entryId } })
                    if (flowState.profileId.isNotBlank()) append(" · ${flowState.profileId}")
                    if (flowState.totalSteps > 0) append(" · 共 ${flowState.totalSteps} 步")
                },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            // 步骤状态：当前/最后一步的名称与序号。
            val stepIndex = progress.displayStepIndex
            val stepLabel = progress.displayStepLabel
            val stepTitle = when {
                terminal == FlowTerminalStatus.SUCCESS -> "流程完成"
                terminal != null -> "流程未完成"
                else -> "流程进行中"
            }
            val stepSummary = when {
                terminal == FlowTerminalStatus.SUCCESS ->
                    "全部步骤已完成并通过验收"
                terminal != null && stepLabel != null ->
                    "步骤 $stepIndex/${progress.totalSteps} · $stepLabel"
                terminal != null -> "原因：${failureReason ?: "未知"}"
                stepLabel != null ->
                    "步骤 $stepIndex/${progress.totalSteps} · $stepLabel"
                runningNow -> "正在启动流程，等待脚本输出日志…"
                else -> "流程状态未知（脚本可能已退出且日志未写入终态）"
            }
            BasicComponent(
                title = stepTitle,
                summary = stepSummary,
            )

            if (progress.needsUnlock && runningNow) {
                BasicComponent(
                    title = "请解锁屏幕并保持亮屏",
                    summary = "解锁后流程将自动继续（App 不会读取或输入您的 PIN）",
                )
            }

            if (runningNow) {
                Text(
                    text = "流程在 root 侧独立运行，App 被系统重启流程仍会继续；重新打开 App 会自动读取日志恢复进度。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            if (progress.verifyResults.isNotEmpty()) {
                Text(
                    text = "验收结果",
                    style = MiuixTheme.textStyles.body2,
                )
                progress.verifyResults.forEach { item ->
                    BasicComponent(
                        title = item.type,
                        summary = buildString {
                            append(if (item.passed) "通过" else "失败")
                            append("（期望 ${item.expect}，实际 ${item.actual}）")
                        },
                    )
                }
            }

            if (terminal == FlowTerminalStatus.FAILED || terminal == FlowTerminalStatus.ABORTED) {
                BasicComponent(
                    title = "失败原因",
                    summary = failureReason ?: "未知",
                )
                Text(
                    text = "建议：先在系统设置中切回 120Hz；然后点击「恢复原厂」卸载模块并还原设置，" +
                        "并按提示重启设备（脚本不会自行重启设备）。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.error,
                )
            }

            if (log.isNotEmpty()) {
                Text(
                    text = "实时日志",
                    style = MiuixTheme.textStyles.body2,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(scrollState),
                ) {
                    Text(
                        text = log,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (!runningNow && (onRestore != null || onReboot != null)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (onRestore != null) {
                        TextButton(
                            text = "恢复原厂（rmmod + 还原设置）",
                            onClick = onRestore,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (onReboot != null) {
                        TextButton(
                            text = "重启设备",
                            onClick = onReboot,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
