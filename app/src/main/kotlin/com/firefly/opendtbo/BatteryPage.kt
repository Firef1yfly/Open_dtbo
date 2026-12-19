package com.firefly.opendtbo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import com.firefly.opendtbo.device.BatteryCollector
import com.firefly.opendtbo.device.BatteryNode

/**
 * 关机电压原始值（单位 mV）显示为十六进制 + 十进制毫伏 + 伏特。
 * 设备树里 shutdown-voltage / vcutoff_* 的单位是 mV（0x9c4 = 2500mV = 2.5V）。
 */
private fun formatVoltage(valueMv: Long): String {
    val hex = "0x${valueMv.toInt().toString(16).uppercase()}"
    val volts = String.format(java.util.Locale.US, "%.2f", valueMv / 1000.0)
    return "$hex / ${valueMv}mV ($volts V)"
}

/**
 * 电池和充电页：读取电池/充电关键 sysfs 节点，点击可写节点弹窗修改。
 *
 * 节点由 [BatteryCollector] 多候选路径探测；探测不到的项显示"未找到"且不可点击。
 * 每次进入页面从 AppState 缓存读取，点"刷新"重新探测。
 */
@Composable
fun BatteryPage(innerPadding: PaddingValues) {
    var groups by remember { mutableStateOf(AppState.batteryGroups) }
    var editing by remember { mutableStateOf<BatteryNode?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var editingShutdown by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shutdown = AppState.shutdownVoltage
    val shutdownPatch = AppState.panelPatch.shutdownVoltage

    LaunchedEffect(Unit) {
        if (groups == null) {
            groups = AppState.ensureBatteryGroups()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item(key = "battery_intro") {
            Text(
                text = "实验性功能 · 读取电池与充电的关键节点。点击可写项弹窗修改；数值单位为节点原始值（µV / µA / °C×10 等）。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
            )
        }
        // 常驻警告条：实验性功能，直接改底层节点有风险。
        item(key = "battery_warning") {
            Card(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    text = "⚠ 实验性功能风险提示：修改底层电池/充电节点或 dtbo 设备树属于系统级写操作，错误数值可能导致无法开机。请备份原厂镜像并备好救砖手段后再操作。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        // 关机电压走 dtbo 设备树修改，与 sysfs 节点分开。
        item(key = "shutdown_voltage_title") {
            SmallTitle(text = "关机电压（dtbo）")
        }
        item(key = "shutdown_voltage_card") {
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (shutdown != null && shutdown.found) {
                    val primary = shutdown.primary
                    ArrowPreference(
                        title = "关机电压",
                        summary = if (shutdownPatch != null) {
                            "${formatVoltage(shutdownPatch)} → 待打包刷入"
                        } else {
                            formatVoltage(primary!!.value)
                        },
                        onClick = { editingShutdown = true },
                    )
                    shutdown.props.forEach { prop ->
                        BasicComponent(
                            title = prop.name,
                            summary = "${formatVoltage(prop.value)} · ${prop.node}",
                        )
                    }
                    Text(
                        text = "关机电压在 dtbo 设备树里（qcom,shutdown-voltage / vcutoff_sw / vcutoff_fw）。" +
                            "修改后请到「DTBO 分区」页打包并刷入才生效。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                } else {
                    BasicComponent(
                        title = "关机电压",
                        summary = "未读取到：请先在「DTBO 分区」页读取分区镜像",
                    )
                }
            }
        }
        // 关机电压卡片下方的开发警告：提示后续编辑功能尚在开发、极不建议使用。
        item(key = "shutdown_dev_warning") {
            Card(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    text = "⚠ 下方功能尚在开发，极不建议使用。相关节点修改未经充分验证，可能导致续航异常、充电故障或无法开机，请谨慎操作。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        if (message != null) {
            item(key = "battery_message") {
                Text(
                    text = message!!,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                )
            }
        }
        groups?.forEach { group ->
            item(key = "title_${group.title}") {
                SmallTitle(text = group.title)
            }
            item(key = "card_${group.title}") {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    group.nodes.forEach { node ->
                        if (node.writable && node.path != null) {
                            ArrowPreference(
                                title = node.label,
                                summary = node.value + node.unit,
                                onClick = { editing = node },
                            )
                        } else {
                            BasicComponent(
                                title = node.label,
                                summary = node.value + node.unit,
                            )
                        }
                    }
                }
            }
        }
    }

    editing?.let { node ->
        val spec = BatteryCollector.specFor(node.key)
        BatteryValueDialog(
            node = node,
            hint = spec?.hint.orEmpty(),
            range = spec?.range ?: (Long.MIN_VALUE..Long.MAX_VALUE),
            onDismiss = { editing = null },
            onConfirm = { value ->
                scope.launch {
                    val ok = AppState.writeBatteryNode(node, value)
                    message = if (ok) "已写入 ${node.label} = $value" else "写入失败：需要 Root 且节点可写"
                    groups = AppState.ensureBatteryGroups(force = true)
                    editing = null
                }
            },
        )
    }

    if (editingShutdown && shutdown != null && shutdown.found) {
        val primary = shutdown.primary!!
        ShutdownVoltageDialog(
            current = shutdownPatch ?: primary.value,
            onDismiss = { editingShutdown = false },
            onConfirm = { value ->
                AppState.panelPatch = AppState.panelPatch.copy(shutdownVoltage = value)
                message = "关机电压已设为 ${formatVoltage(value)}，请到「DTBO 分区」页打包并刷入"
                editingShutdown = false
            },
        )
    }
}

/** 关机电压弹窗：十六进制/十进制输入，写入面板补丁等待打包。 */
@Composable
private fun ShutdownVoltageDialog(
    current: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    var text by remember { mutableStateOf("0x${current.toInt().toString(16).uppercase()}") }
    val raw = text.trim()
    // 解析优先级：0x 十六进制(mV) → 含小数点的伏特值(×1000) → 整数 mV。
    val value: Long? = when {
        raw.startsWith("0x", ignoreCase = true) ->
            raw.removePrefix("0x").removePrefix("0X").toLongOrNull(16)
        raw.contains('.') ->
            raw.toDoubleOrNull()?.let { if (it in 0.0..4.294967295) (it * 1000).toLong() else null }
        else -> raw.toLongOrNull()
    }
    val valid = value != null && value in 0..0xFFFFFFFFL
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }

    WindowDialog(
        show = true,
        title = "修改关机电压",
        summary = "支持十六进制 mV（0x9c4）、十进制 mV（2500），或带小数点的伏特（2.5）。三处节点（qcom,shutdown-voltage / vcutoff_sw / vcutoff_fw）会统一改写。",
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = text,
            onValueChange = { text = it },
            label = "关机电压（mV / V）",
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (valid && value != null) onConfirm(value) }),
            singleLine = true,
        )
        Text(
            text = if (valid) {
                "十六进制 0x${value!!.toInt().toString(16).uppercase()} · 十进制 $value · ${formatVoltage(value)}"
            } else {
                "支持 0x9c4（十六进制mV）/ 2500（mV）/ 2.5（伏特）"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = if (valid) {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            } else {
                MiuixTheme.colorScheme.error
            },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            TextButton(
                text = "确定",
                onClick = { if (valid && value != null) onConfirm(value) },
                modifier = Modifier.weight(1f),
                enabled = valid,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

/** 数值输入弹窗：点某项才出现，未确认不落库。 */
@Composable
private fun BatteryValueDialog(
    node: BatteryNode,
    hint: String,
    range: LongRange,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(node.value.trim()) }
    val parsed = text.trim().toLongOrNull()
    val valid = parsed != null && parsed in range
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }

    WindowDialog(
        show = true,
        title = node.label,
        summary = hint,
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = text,
            onValueChange = { text = it },
            label = "${node.label}${if (node.unit.isNotEmpty()) "（${node.unit}）" else ""}",
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(text.trim()) }),
            singleLine = true,
        )
        Text(
            text = if (valid) "节点：${node.path}" else "请输入 $range 范围内的整数",
            style = MiuixTheme.textStyles.footnote1,
            color = if (valid) {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            } else {
                MiuixTheme.colorScheme.error
            },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            TextButton(
                text = "确定",
                onClick = { if (valid) onConfirm(text.trim()) },
                modifier = Modifier.weight(1f),
                enabled = valid,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}
