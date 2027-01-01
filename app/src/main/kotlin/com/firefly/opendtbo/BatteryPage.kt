package com.firefly.opendtbo

import com.firefly.opendtbo.ui.theme.pageScrollModifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import top.yukonga.miuix.kmp.basic.ScrollBehavior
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.device.BatteryNode
import com.firefly.opendtbo.device.ChargeGroup
import com.firefly.opendtbo.device.ChargeProp
import com.firefly.opendtbo.device.ChargeUnit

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
 * 电池和充电页。
 *
 * 有意义的配置走 DTBO 设备树（功率上限 / 协议电流 / 温度保护 / 关机电压），
 * 打包刷入才生效；sysfs 节点仅作实时状态展示（电压 / 电流 / 功率 / 温度），
 * 不再让用户修改那些会被系统覆写或语义不明的底层节点。
 */
@Composable
fun BatteryPage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
) {
    val listModifier = pageScrollModifier(scrollBehavior)
    var protocol by remember { mutableStateOf(AppState.chargeProtocol) }
    var message by remember { mutableStateOf<String?>(null) }
    var editingShutdown by remember { mutableStateOf(false) }
    var editingCharge by remember { mutableStateOf<ChargeProp?>(null) }
    var editingTable by remember { mutableStateOf<ChargeProp?>(null) }
    val shutdown = AppState.shutdownVoltage
    val shutdownPatch = AppState.panelPatch.shutdownVoltage
    val chargeInfo = AppState.chargeInfo
    val chargePatch = AppState.panelPatch.chargeValues

    // 协议是慢变量，且采集含 find 遍历：延迟到切页动画结束后再采集，避免叠加掉帧。
    LaunchedEffect(Unit) {
        delay(400)
        if (protocol == null || protocol?.found != true) protocol = AppState.ensureChargeProtocol()
    }

    LazyColumn(
        modifier = listModifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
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

        // ---- 活跃充电协议（实时状态） ----
        item(key = "protocol_title") { SmallTitle(text = "活跃充电协议") }
        item(key = "protocol_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                val p = protocol
                if (p != null && p.found) {
                    BasicComponent(
                        title = "当前协议",
                        summary = p.summary,
                    )
                    listOfNotNull(
                        p.usbType?.let { "端口类型" to it },
                        p.realType?.let { "协商类型" to it },
                        p.chargeType?.let { "充电档位" to it },
                        p.adapterId?.let { "适配器 ID" to it },
                        p.adapterSvid?.let { "适配器 SVID" to it },
                    ).forEach { (label, value) ->
                        BasicComponent(title = label, summary = value)
                    }
                } else {
                    BasicComponent(
                        title = "当前协议",
                        summary = "未读取到协议节点（部分机型不暴露，或当前未插电）",
                    )
                }
                Text(
                    text = "读自 sysfs 实时状态；「端口类型」显示 SDP/CDP/DCP/PD/HVDCP 等，协商类型显示 PD / PD_PPS。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // ---- 实时状态（只读，展示用） ----
        item(key = "realtime_title") { SmallTitle(text = "实时状态（只读）") }
        item(key = "realtime_card") { RealtimeStatusCard() }

        // ---- 关机电压（dtbo） ----
        item(key = "shutdown_voltage_title") { SmallTitle(text = "关机电压（dtbo）") }
        item(key = "shutdown_voltage_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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
                            summary = "${formatVoltage(prop.value)} · ${prop.node.substringAfterLast('/')}",
                        )
                    }
                    Text(
                        text = "修改后请返回首页点击绿色状态卡（「点击管理 DTBO 分区」），在分区管理里打包并刷入才生效。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                } else {
                    BasicComponent(
                        title = "关机电压",
                        summary = AppState.dtboLoadState
                            ?: "未在当前 DTBO 镜像中识别到相关属性",
                    )
                }
            }
        }

        // ---- 温度保护（dtbo） ----
        val tempProps = chargeInfo?.byGroup(ChargeGroup.TEMPERATURE).orEmpty()
        if (tempProps.isNotEmpty()) {
            item(key = "temp_title") { SmallTitle(text = "温度保护（dtbo）") }
            item(key = "temp_card") {
                ChargePropCard(
                    props = tempProps,
                    patch = chargePatch,
                    tablePatch = AppState.panelPatch.chargeTables,
                    dtboMissing = chargeInfo == null,
                    onEdit = { editingCharge = it },
                    onEditTable = { editingTable = it },
                )
            }
        }

        // ---- 尚未验证的功率/电流配置 ----
        item(key = "unverified_warning") {
            Card(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    text = "⚠ 以下功能尚未经过验证，已暂时停用。修改充电功率与电流属于系统级写操作，错误数值可能导致充电异常、过热或无法开机；相关选项已置灰不可用。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        // ---- 协商功率声明值（dtbo，未验证，只读置灰） ----
        val powerProps = chargeInfo?.byGroup(ChargeGroup.POWER).orEmpty()
        if (powerProps.isNotEmpty()) {
            item(key = "power_title") { SmallTitle(text = "协商功率声明值（dtbo）") }
            item(key = "power_card") {
                ChargePropCard(
                    props = powerProps,
                    patch = chargePatch,
                    tablePatch = AppState.panelPatch.chargeTables,
                    dtboMissing = true,
                    onEdit = { editingCharge = it },
                    onEditTable = { editingTable = it },
                )
                Text(
                    text = "这是与充电头协商的功率声明值（如 90W），用于系统显示档位。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // ---- 充电电流限制（dtbo，未验证，只读置灰） ----
        val currentProps = chargeInfo?.byGroup(ChargeGroup.CURRENT).orEmpty()
        if (currentProps.isNotEmpty()) {
            item(key = "current_title") { SmallTitle(text = "充电电流限制（dtbo）") }
            item(key = "current_card") {
                ChargePropCard(
                    props = currentProps,
                    patch = chargePatch,
                    tablePatch = AppState.panelPatch.chargeTables,
                    dtboMissing = true,
                    onEdit = { editingCharge = it },
                    onEditTable = { editingTable = it },
                )
                Text(
                    text = "分流电流数组（div_max_curr / div_single_curr）决定双电芯实际充电功率。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }

    editingCharge?.let { prop ->
        ChargeValueDialog(
            prop = prop,
            onDismiss = { editingCharge = null },
            onConfirm = { value ->
                AppState.panelPatch = AppState.panelPatch.copy(
                    chargeValues = AppState.panelPatch.chargeValues + (prop.key to value),
                )
                message = "${prop.label} 已设为 ${formatChargeValue(prop, value)}，请返回首页点击绿色状态卡进入分区管理后打包刷入"
                editingCharge = null
            },
        )
    }

    editingTable?.let { prop ->
        ChargeTableDialog(
            prop = prop,
            onDismiss = { editingTable = null },
            onConfirm = { values ->
                AppState.panelPatch = AppState.panelPatch.copy(
                    chargeTables = AppState.panelPatch.chargeTables + (prop.key to values),
                )
                message = "${prop.label} 已修改，请返回首页点击绿色状态卡进入分区管理后打包刷入"
                editingTable = null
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
                message = "关机电压已设为 ${formatVoltage(value)}，请返回首页点击绿色状态卡进入分区管理后打包刷入"
                editingShutdown = false
            },
        )
    }
}

/**
 * 实时状态卡片：把 2 秒轮询与重组范围限制在这一个 composable 内，
 * 避免电压/电流刷新时把整个电池页（含大量 DTBO 属性行）一起重组。
 * 首次采集延迟到切页动画结束后，减少切页瞬间的 su 进程开销。
 */
@Composable
private fun RealtimeStatusCard() {
    var groups by remember { mutableStateOf(AppState.batteryGroups) }
    LaunchedEffect(Unit) {
        delay(400)
        if (groups == null) groups = AppState.ensureBatteryGroups()
        // 电压/电流/温度是实时量，驻留本页时每 2 秒刷新一次。
        while (true) {
            delay(2000)
            groups = AppState.ensureBatteryGroups(force = true)
        }
    }
    // 只显示真正探测到的节点，"未找到"的占位行不展示（无意义信息）。
    val realtimeNodes = groups?.flatMap { it.nodes }
        ?.filter { it.readOnlyValue() && it.path != null && it.value != "未找到" }
        .orEmpty()
    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        if (realtimeNodes.isEmpty()) {
            Text(
                text = "正在读取实时状态…",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        } else {
            realtimeNodes.forEach { node ->
                BasicComponent(title = node.label, summary = node.displayValue())
            }
        }
    }
}

/** 只展示实时状态类节点（电压/电流/功率/温度/电量/健康），不展示可写配置项。 */
private fun BatteryNode.readOnlyValue(): Boolean = key in setOf(
    "voltage_now", "capacity", "temp", "health", "current_now", "charge_power",
)

/** 实时值的友好显示：温度给摄氏度换算，电流取大小并换算成 mA/A。 */
private fun BatteryNode.displayValue(): String {
    if (key == "temp") {
        val raw = value.toLongOrNull() ?: return value + unit
        return "$raw（%.1f °C）".format(raw / 10.0)
    }
    if (key == "current_now" && unit == "µA") {
        val raw = value.toLongOrNull() ?: return value + unit
        // 电量计符号在不同充电态不自洽（SDP 正、PD 快充负），充电电流取大小即可。
        val micro = kotlin.math.abs(raw)
        val amp = micro / 1_000_000.0
        // 直观的 A/mA 放前面，µA 原始值放括号，避免一眼看到 9966000 这种大数字。
        return if (amp >= 1.0) {
            "%.2f A（%d µA）".format(amp, micro)
        } else {
            "%.0f mA（%d µA）".format(micro / 1000.0, micro)
        }
    }
    return value + unit
}

private fun formatChargeValue(prop: ChargeProp, raw: Long): String = when (prop.unit) {
    ChargeUnit.MILLIWATT -> "$raw mW (%.1f W)".format(raw / 1000.0)
    ChargeUnit.WATT -> "$raw W（协商声明值）"
    ChargeUnit.MILLIAMP -> "$raw mA"
    ChargeUnit.CELSIUS -> "$raw °C"
    ChargeUnit.TABLE, ChargeUnit.CURRENT_ARRAY -> "$raw mA"
}

/** 充电属性卡片：点击可编辑项弹窗，显示已待打包的改动。 */
@Composable
private fun ChargePropCard(
    props: List<ChargeProp>,
    patch: Map<String, Long>,
    tablePatch: Map<String, List<Long>>,
    dtboMissing: Boolean,
    onEdit: (ChargeProp) -> Unit,
    onEditTable: (ChargeProp) -> Unit,
) {
    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        props.forEach { prop ->
            val pending = tablePatch[prop.key]?.let { "已改动 ${it.size} 项 → 待打包刷入" }
                ?: patch[prop.key]?.let { "${formatChargeValue(prop, it)} → 待打包刷入" }
            val summary = pending ?: "${prop.display()} · ${prop.node.substringAfterLast('/')}"
            if (dtboMissing) {
                BasicComponent(title = prop.label, summary = summary)
            } else {
                ArrowPreference(
                    title = prop.label,
                    summary = summary,
                    onClick = { if (prop.isTable) onEditTable(prop) else onEdit(prop) },
                )
            }
        }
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

    AdaptiveDialog(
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

/** 充电属性输入弹窗：支持人类可读单位（W / mA / °C）与原始 u32。 */
@Composable
private fun ChargeValueDialog(
    prop: ChargeProp,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    var text by remember { mutableStateOf(prop.value.toString()) }
    val raw = text.trim()
    val parsed: Long? = when (prop.unit) {
        ChargeUnit.MILLIWATT -> {
            // 带小数点按 W 处理（×1000），整数按原始 mW。
            if (raw.contains('.')) raw.toDoubleOrNull()?.let { (it * 1000).toLong() }
            else raw.toLongOrNull()
        }
        else -> raw.toLongOrNull()
    }
    val valid = parsed != null && parsed in 0..0xFFFFFFFFL
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }

    AdaptiveDialog(
        show = true,
        title = prop.label,
        summary = prop.hint,
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = text,
            onValueChange = { text = it },
            label = when (prop.unit) {
                ChargeUnit.MILLIWATT -> "${prop.label}（mW 或 W）"
                ChargeUnit.WATT -> "${prop.label}（W）"
                ChargeUnit.MILLIAMP -> "${prop.label}（mA）"
                ChargeUnit.CELSIUS -> "${prop.label}（°C）"
                ChargeUnit.TABLE -> "${prop.label}（mA 表）"
                ChargeUnit.CURRENT_ARRAY -> "${prop.label}（mA 数组）"
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (valid && parsed != null) onConfirm(parsed) }),
            singleLine = true,
        )
        Text(
            text = if (valid) {
                "原值 ${prop.display()} → 新值 ${formatChargeValue(prop, parsed!!)}"
            } else {
                "请输入有效的数值（0 - 4294967295）"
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
                onClick = { if (valid && parsed != null) onConfirm(parsed) },
                modifier = Modifier.weight(1f),
                enabled = valid,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

/** 数组类充电属性（温控表 / 电流数组）输入弹窗：空格分隔十进制 mA，长度须与原值一致。 */
@Composable
private fun ChargeTableDialog(
    prop: ChargeProp,
    onDismiss: () -> Unit,
    onConfirm: (List<Long>) -> Unit,
) {
    val expected = prop.values.size
    val inputLabel = if (prop.unit == ChargeUnit.CURRENT_ARRAY) {
        "电流数组（${expected} 个 mA 值）"
    } else {
        "温控电流表（${expected} 个 mA 值）"
    }
    var text by remember { mutableStateOf(prop.values.joinToString(" ")) }
    val parsed = text.trim().split(Regex("\\s+")).map { it.toLongOrNull() }
    val valid = parsed.size == expected && parsed.all { it != null && it in 0..0xFFFFFFFFL }
    val values = if (valid) parsed.map { it!! } else emptyList()
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }

    AdaptiveDialog(
        show = true,
        title = prop.label,
        summary = prop.hint,
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = text,
            onValueChange = { text = it },
            label = inputLabel,
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(values) }),
            singleLine = false,
            maxLines = 6,
        )
        Text(
            text = if (valid) {
                "已输入 ${values.size} 个值，长度正确"
            } else {
                "需要恰好 $expected 个数值（当前 ${parsed.size} 个），范围 0 - 4294967295"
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
                onClick = { if (valid) onConfirm(values) },
                modifier = Modifier.weight(1f),
                enabled = valid,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}
