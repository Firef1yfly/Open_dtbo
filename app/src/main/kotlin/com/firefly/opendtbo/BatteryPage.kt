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
    val scope = rememberCoroutineScope()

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
                text = "读取电池与充电的关键节点。点击可写项弹窗修改；数值单位为节点原始值（µV / µA / °C×10 等）。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
            )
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
