package com.firefly.opendtbo

import com.firefly.opendtbo.ui.theme.pageScrollModifier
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
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.device.BatteryCollector
import com.firefly.opendtbo.device.BatteryNode
import com.firefly.opendtbo.device.ChargeThermalInfo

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
 * 电池和充电页（精简主入口）。
 *
 * 只保留核心实时状态与二级页入口，避免一屏堆满上百行属性：
 * - 当前协议 / 实时状态 / 关机电压；
 * - 「温控墙」「温控曲线」「满速范围」三个二级页（只读展示 + 可改项入口）；
 * - 「充电参数（未验证）」二级页，收纳未验证的充电配置项。
 *
 * 有意义的配置走 DTBO 设备树，打包刷入才生效；sysfs 节点仅作实时状态展示。
 */
@Composable
fun BatteryPage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
    onOpenThermalWall: () -> Unit = {},
    onOpenThermalCurve: () -> Unit = {},
    onOpenFullSpeed: () -> Unit = {},
    onOpenChargeParams: () -> Unit = {},
) {
    val listModifier = pageScrollModifier(scrollBehavior)
    var protocol by remember { mutableStateOf(AppState.chargeProtocol) }
    var message by remember { mutableStateOf<String?>(null) }
    var editingShutdown by remember { mutableStateOf(false) }
    val shutdown = AppState.shutdownVoltage
    val shutdownPatch = AppState.panelPatch.shutdownVoltage
    val chargeThermal = AppState.chargeThermal
    val chargeInfo = AppState.chargeInfo
    var runtimeThermal by remember { mutableStateOf(AppState.runtimeThermal) }

    // 协议是慢变量，且采集含 find 遍历：延迟到切页动画结束后再采集，避免叠加掉帧。
    LaunchedEffect(Unit) {
        delay(400)
        if (protocol == null || protocol?.found != true) protocol = AppState.ensureChargeProtocol()
        runtimeThermal = AppState.ensureRuntimeThermal()
    }
    // 温控档位/温度是实时量，驻留本页时定期刷新。
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            runtimeThermal = AppState.ensureRuntimeThermal(force = true)
        }
    }

    LazyColumn(
        modifier = listModifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (message != null) {
            item(key = "battery_message") {
                // 说明文字收进卡片，避免裸露在页面底色上被顶栏/底栏玻璃采样带糊化。
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        text = message!!,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }

        // ---- 活跃充电协议（实时状态） ----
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
        item(key = "realtime_card") { RealtimeStatusCard() }

        // ---- 温控与快充（二级页入口，摘要式展示） ----
        if (chargeThermal != null && chargeThermal.found) {
            item(key = "thermal_entries") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ArrowPreference(
                        title = "温控墙",
                        summary = thermalWallSummary(chargeThermal, runtimeThermal),
                        onClick = onOpenThermalWall,
                    )
                    if (chargeThermal.wiredThermal.isNotEmpty()) {
                        ArrowPreference(
                            title = "温控电流曲线",
                            summary = thermalCurveSummary(chargeThermal, runtimeThermal),
                            onClick = onOpenThermalCurve,
                        )
                    }
                    if (chargeThermal.primary != null) {
                        ArrowPreference(
                            title = "满速范围",
                            summary = fullSpeedSummary(chargeThermal),
                            onClick = onOpenFullSpeed,
                        )
                    }
                }
            }
        }

        // ---- 关机电压（dtbo） ----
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

        // ---- 充电参数（未验证，二级页） ----
        if (chargeInfo != null) {
            item(key = "charge_params_entry") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ArrowPreference(
                        title = "充电参数（未验证）",
                        summary = "温度保护 / 功率声明值 / 电流限制",
                        onClick = onOpenChargeParams,
                    )
                }
            }
        }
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

/** 温控墙摘要：充电 IC / 适配器温度上限 + OVP + 连接器防烧触发温度。 */
private fun thermalWallSummary(
    thermal: ChargeThermalInfo,
    runtime: BatteryCollector.RuntimeThermal?,
): String {
    val parts = mutableListOf<String>()
    thermal.dieTempMaxC?.let { parts += "IC ${it}°C" }
    thermal.adpTempMaxC?.let { parts += "适配器 ${it}°C" }
    thermal.ovpFfcMv?.let { parts += "OVP ${it}/${thermal.ovpNormalMv ?: "?"}mV" }
    thermal.antiburnTriggerC?.let { parts += "连接器 ${it}°C" }
    runtime?.batteryTempC?.let { parts += "当前电池 %.1f°C".format(it) }
    return parts.joinToString(" · ").ifEmpty { "查看阈值" }
}

/** 温控曲线摘要：档位数 + 当前档位（含该档 CP 电流）。 */
private fun thermalCurveSummary(
    thermal: ChargeThermalInfo,
    runtime: BatteryCollector.RuntimeThermal?,
): String {
    val level = runtime?.wiredCtrlLimit
    val current = level?.let { lv ->
        if (lv == 0) "当前不限档"
        else {
            val cur = thermal.wiredThermal.getOrNull(lv - 1)?.maxDivCurrent ?: 0
            "当前 ${lv} 档（CP ${cur} mA · ${com.firefly.opendtbo.device.ChargePowerTiers.label(cur)}）"
        }
    }
    val top = thermal.wiredThermal.firstOrNull()?.maxDivCurrent ?: 0
    return "${thermal.wiredThermal.size} 档 × 10 列（满档 ${com.firefly.opendtbo.device.ChargePowerTiers.label(top)}）" + (current?.let { " · $it" } ?: "")
}

/** 满速范围摘要：峰值电流 + 满速温区。 */
private fun fullSpeedSummary(thermal: ChargeThermalInfo): String {
    val peak = thermal.primary?.peakCurrentMa ?: 0
    val ranges = thermal.fullSpeedRanges.joinToString(" / ") { "${it.lowC}~${it.highC}°C" }
    return "峰值 $peak mA（${com.firefly.opendtbo.device.ChargePowerTiers.label(peak)}）· $ranges"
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
