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
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.device.BatteryCollector
import com.firefly.opendtbo.device.ChargeGroup
import com.firefly.opendtbo.device.ChargeProp
import com.firefly.opendtbo.device.ChargeCurvePoint
import com.firefly.opendtbo.device.ChargePowerTiers
import com.firefly.opendtbo.device.WiredThermalRow
import com.firefly.opendtbo.device.ChargeThermalInfo
import com.firefly.opendtbo.device.ChargeUnit

/** 二级页公共：读一次 DTBO（若尚未读）并缓存运行时温控快照。 */
@Composable
private fun rememberChargeThermalState(): ChargeThermalInfo? {
    val dtboContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (!AppState.dtboLoadDone) AppState.readDtbo(dtboContext)
    }
    return AppState.chargeThermal
}

/** 运行时温控 2 秒轮询（档位/温度实时量）。 */
@Composable
private fun rememberRuntimeThermal(): BatteryCollector.RuntimeThermal? {
    var runtimeThermal by remember { mutableStateOf(AppState.runtimeThermal) }
    LaunchedEffect(Unit) {
        delay(400)
        runtimeThermal = AppState.ensureRuntimeThermal()
        while (true) {
            delay(2000)
            runtimeThermal = AppState.ensureRuntimeThermal(force = true)
        }
    }
    return runtimeThermal
}

/**
 * 温控墙二级页：列出从 DTBO 读到的硬性温度/电压阈值，并对照运行时温度是否逼近。
 * 带箭头的阈值可点击修改（写入待打包补丁，DTBO 打包刷入后生效）；其余为只读展示。
 */
@Composable
fun ChargeThermalWallPage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
) {
    val thermal = rememberChargeThermalState()
    val runtime = rememberRuntimeThermal()
    var editing by remember { mutableStateOf<WallField?>(null) }

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (thermal == null || !thermal.found) {
            item(key = "wall_empty") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "温控墙",
                        summary = AppState.dtboLoadState ?: "未在当前 DTBO 镜像中识别到温控墙阈值",
                    )
                }
            }
            return@LazyColumn
        }

        val patch = AppState.panelPatch.chargeValues

        item(key = "wall_thresholds") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(
                    title = "温控墙",
                    summary = "来自 DTBO 设备树的硬阈值",
                )
                val fields = wallFields(thermal)
                fields.forEach { f ->
                    val key = thermal.keyOf(f.id)
                    val pending = key?.let { patch[it] }
                    val summary = if (pending != null) {
                        "$pending ${f.unit} → 待打包刷入"
                    } else {
                        f.value(thermal)
                    }
                    if (key != null && !f.readOnly) {
                        ArrowPreference(
                            title = f.title,
                            summary = summary,
                            onClick = { editing = f },
                        )
                    } else {
                        BasicComponent(title = f.title, summary = summary)
                    }
                }
            }
        }

        item(key = "wall_runtime") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(title = "当前温度", summary = "对照上方阈值")
                runtime?.let { rt ->
                    rt.batteryTempC?.let { BasicComponent(title = "电池温度", summary = "%.1f °C".format(it)) }
                    rt.chargerTempC?.let { BasicComponent(title = "充电 IC 温度", summary = "%.1f °C".format(it)) }
                    rt.battNtcTempC?.let { BasicComponent(title = "电池 NTC 温度", summary = "%.1f °C".format(it)) }
                    rt.pmicTempC?.let { BasicComponent(title = "PMIC 结温", summary = "%.1f °C".format(it)) }
                } ?: BasicComponent(title = "温度", summary = "正在读取…")
                Text(
                    text = "以上阈值来自原版 DTBO 的 mca_strategy_quick_charge / mca_vbat_ovp_mon / connector_antiburn；实时温度为只读 sysfs 读数。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        item(key = "wall_hint") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(
                    text = "带箭头的阈值可点击修改，改动写入待打包补丁；需在 DTBO 打包页刷入并重启才生效。修改温控阈值属高风险操作，请自行确认数值安全。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }

    editing?.let { f ->
        if (thermal != null) {
            val key = thermal.keyOf(f.id)
            if (key != null) {
                ChargeValueDialog(
                    prop = ChargeProp(
                        node = key.substringBeforeLast('|'),
                        name = key.substringAfterLast('|'),
                        value = f.raw(thermal).toLong(),
                        unit = ChargeUnit.CELSIUS,
                        group = ChargeGroup.TEMPERATURE,
                    ),
                    range = f.range,
                    onDismiss = { editing = null },
                    onConfirm = { value ->
                        AppState.panelPatch = AppState.panelPatch.copy(
                            chargeValues = AppState.panelPatch.chargeValues + (key to value),
                        )
                        editing = null
                    },
                )
            }
        }
    }
}

/** 温控墙的一行字段：id 对应 ChargeThermalInfo.fieldKeys 的键。 */
private data class WallField(
    val id: String,
    val title: String,
    val unit: String,
    /** 是否只读（不能改）。 */
    val readOnly: Boolean = false,
    /** 该字段允许的物理范围（超出则不接受，避免写入荒谬数值）。 */
    val range: LongRange = 0L..0xFFFFFFFFL,
    val value: (ChargeThermalInfo) -> String,
    val raw: (ChargeThermalInfo) -> Int,
)

/** 温控墙字段的物理范围（按单位）：温度 0..150°C、电压 0..6000mV、迟滞 0..500、温升速率 0..50°C/s。 */
private val RANGE_TEMP = 0L..150L
private val RANGE_MV = 0L..6000L
private val RANGE_HYS_MV = 0L..500L
private val RANGE_RATE = 0L..50L

private fun wallFields(t: ChargeThermalInfo): List<WallField> = listOfNotNull(
    t.dieTempMaxC?.let { WallField("dieTempMaxC", "充电 IC 温度上限", "°C", range = RANGE_TEMP, value = { "${it.dieTempMaxC} °C" }, raw = { it.dieTempMaxC ?: 0 }) },
    t.adpTempMaxC?.let { WallField("adpTempMaxC", "适配器温度上限", "°C", range = RANGE_TEMP, value = { "${it.adpTempMaxC} °C" }, raw = { it.adpTempMaxC ?: 0 }) },
    t.ovpFfcMv?.let { WallField("ovpFfcMv", "过压保护 OVP（FFC）", "mV", range = RANGE_MV, value = { "${it.ovpFfcMv} mV" }, raw = { it.ovpFfcMv ?: 0 }) },
    t.ovpNormalMv?.let { WallField("ovpNormalMv", "过压保护 OVP（普通）", "mV", range = RANGE_MV, value = { "${it.ovpNormalMv} mV" }, raw = { it.ovpNormalMv ?: 0 }) },
    t.ovpHysMv?.let { WallField("ovpHysMv", "OVP 迟滞", "mV", range = RANGE_HYS_MV, value = { "${it.ovpHysMv} mV" }, raw = { it.ovpHysMv ?: 0 }) },
    t.antiburnTriggerC?.let { WallField("antiburnTriggerC", "连接器防烧触发温度", "°C", range = RANGE_TEMP, value = { "${it.antiburnTriggerC} °C" }, raw = { it.antiburnTriggerC ?: 0 }) },
    t.antiburnRechargeC?.let { WallField("antiburnRechargeC", "连接器防烧恢复温度", "°C", range = RANGE_TEMP, value = { "${it.antiburnRechargeC} °C" }, raw = { it.antiburnRechargeC ?: 0 }) },
    t.boardTempMaxC?.let { WallField("boardTempMaxC", "连接器防烧板温上限", "°C", range = RANGE_TEMP, value = { "${it.boardTempMaxC} °C" }, raw = { it.boardTempMaxC ?: 0 }) },
    t.combSensorboardTriggerC?.let { WallField("combSensorboardTriggerC", "组合传感器板触发温度", "°C", range = RANGE_TEMP, value = { "${it.combSensorboardTriggerC} °C" }, raw = { it.combSensorboardTriggerC ?: 0 }) },
    t.combRateTriggerC?.let { WallField("combRateTriggerC", "组合温升速率触发温度", "°C", range = RANGE_TEMP, value = { "${it.combRateTriggerC} °C" }, raw = { it.combRateTriggerC ?: 0 }) },
    t.maxTempRatePerSec?.let { WallField("maxTempRatePerSec", "最大温升速率", "°C/s", range = RANGE_RATE, value = { "${it.maxTempRatePerSec} °C/s" }, raw = { it.maxTempRatePerSec ?: 0 }) },
    t.minVbatMv?.let { WallField("minVbatMv", "快充最低电池电压", "mV", range = RANGE_MV, value = { "${it.minVbatMv} mV" }, raw = { it.minVbatMv ?: 0 }) },
    t.maxVbatMv?.let { WallField("maxVbatMv", "快充最高电池电压", "mV", range = RANGE_MV, value = { "${it.maxVbatMv} mV" }, raw = { it.maxVbatMv ?: 0 }) },
    t.rechargeVbatMv?.let { WallField("rechargeVbatMv", "再充电电压", "mV", range = RANGE_MV, value = { "${it.rechargeVbatMv} mV" }, raw = { it.rechargeVbatMv ?: 0 }) },
)

/** 温控电流曲线二级页：展示 wired_thermal（15 档 × 10 列电流表）+ 运行时当前档位。 */
@Composable
fun ChargeThermalCurvePage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
) {
    val thermal = rememberChargeThermalState()
    val runtime = rememberRuntimeThermal()
    val rows = thermal?.wiredThermal.orEmpty()
    val currentLevel = runtime?.wiredCtrlLimit
    var editingRow by remember { mutableStateOf<WiredThermalRow?>(null) }
    val tablePatch = AppState.panelPatch.chargeTables
    val wiredKey = thermal?.wiredKey ?: ""

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (rows.isEmpty()) {
            item(key = "curve_empty") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "温控电流曲线",
                        summary = AppState.dtboLoadState ?: "未在当前 DTBO 镜像中识别到 wired_thermal 表",
                    )
                }
            }
            return@LazyColumn
        }

        item(key = "curve_status") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(
                    title = "wired_thermal",
                    summary = "共 ${rows.size} 档 × 10 列，单位 mA · 点按档位可修改该行（每档 10 个 mA）",
                )
                runtime?.let { rt ->
                    val levelDesc = rt.wiredCtrlLimit?.let { lv ->
                        if (lv == 0) "0（未施加表限制）"
                        else "$lv 档（CP ${rows.getOrNull(lv - 1)?.maxDivCurrent ?: 0} mA）"
                    } ?: "未读取到"
                    BasicComponent(title = "当前温控档位", summary = levelDesc)
                    rt.wiredMaxLevel?.let { BasicComponent(title = "表最大档位", summary = "$it 档") }
                }
                Text(
                    text = "档位由运行时 thermal HAL 通过 wired_ctrl_limit 写入；0 表示不施加本表限制。DTS 不含「温度→档位」的直接映射。功率档按同平台驱动 sic_init_list 换算（33W→6600mA / 67W→12400mA / 90W→15600mA / 120W→22000mA）。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        item(key = "curve_rows") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                rows.forEach { row ->
                    val mark = if (currentLevel != null && currentLevel == row.level) " · 当前" else ""
                    ArrowPreference(
                        title = "档位 ${row.level}$mark · ${ChargePowerTiers.label(row.maxDivCurrent)}",
                        summary = "5V入${row.buck5vIn} / 9V入${row.buck9vIn} · " +
                            "5V充${row.buck5vIch} / 9V充${row.buck9vIch} · " +
                            "DIV1 ${row.div1Single} / 多${row.div1Multi} · " +
                            "DIV2 ${row.div2Single} / 多${row.div2Multi} · " +
                            "DIV4 ${row.div4Single} / 多${row.div4Multi}",
                        onClick = { editingRow = row },
                    )
                }
            }
        }
    }

    editingRow?.let { row ->
        if (wiredKey.isNotEmpty() && thermal != null) {
            val base = thermal.wiredThermal.toMutableList()
            val idx = base.indexOfFirst { it.level == row.level }
            if (idx >= 0) {
                ChargeTableDialog(
                    prop = com.firefly.opendtbo.device.ChargeProp(
                        node = wiredKey.substringBeforeLast('|'),
                        name = wiredKey.substringAfterLast('|'),
                        value = -1L,
                        unit = ChargeUnit.TABLE,
                        group = ChargeGroup.TEMPERATURE,
                        values = rowToValues(row),
                    ),
                    onDismiss = { editingRow = null },
                    onConfirm = { newValues ->
                        if (newValues.size == 10) {
                            val list = base.map { it }.toMutableList()
                            list[idx] = valuesToRow(row.level, newValues)
                            AppState.panelPatch = AppState.panelPatch.copy(
                                chargeTables = AppState.panelPatch.chargeTables +
                                    (wiredKey to list.flatMap { rowToValues(it) }),
                            )
                        }
                        editingRow = null
                    },
                )
            }
        }
    }
}

private fun rowToValues(r: WiredThermalRow): List<Long> = listOf(
    r.buck5vIn, r.buck9vIn, r.buck5vIch, r.buck9vIch,
    r.div1Single, r.div1Multi, r.div2Single, r.div2Multi, r.div4Single, r.div4Multi,
).map { it.toLong() }

private fun valuesToRow(level: Int, v: List<Long>): WiredThermalRow = WiredThermalRow(
    level = level,
    buck5vIn = v[0].toInt(), buck9vIn = v[1].toInt(), buck5vIch = v[2].toInt(), buck9vIch = v[3].toInt(),
    div1Single = v[4].toInt(), div1Multi = v[5].toInt(), div2Single = v[6].toInt(), div2Multi = v[7].toInt(),
    div4Single = v[8].toInt(), div4Multi = v[9].toInt(),
)

/** 满速范围二级页：列出快充温区表（每段电流上限 + normal/FFC 曲线），并标出满速温区。 */
@Composable
fun ChargeFullSpeedPage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
) {
    val thermal = rememberChargeThermalState()
    val runtime = rememberRuntimeThermal()
    val profile = thermal?.primary
    var editingCurve by remember { mutableStateOf<CurveEdit?>(null) }

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (thermal == null || profile == null) {
            item(key = "full_empty") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "满速范围",
                        summary = AppState.dtboLoadState ?: "未在当前 DTBO 镜像中识别到快充温区表",
                    )
                }
            }
            return@LazyColumn
        }

        val peak = profile.peakCurrentMa
        val fullRanges = thermal.fullSpeedRanges
        item(key = "full_summary") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(
                    title = "满速范围",
                    summary = "峰值 ${peak} mA · ${fullRanges.joinToString("、") { "${it.lowC}~${it.highC}°C" }.ifEmpty { "—" }}",
                )
                thermal.maxPowerMw?.let { mw ->
                    BasicComponent(title = "策略功率上限", summary = "${mw} mW（${"%.1f".format(mw / 1000.0)} W）")
                }
                runtime?.let { rt ->
                    val note = when {
                        !rt.charging -> "当前未充电（放电态），满速曲线仅在充电态生效"
                        rt.batteryTempC != null -> "当前电池温度 %.1f °C".format(rt.batteryTempC)
                        else -> "当前温度读数不可用"
                    }
                    Text(
                        text = note,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }

        profile.ranges.forEach { r ->
            item(key = "range_${r.lowC}_${r.highC}") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    val mark = if (r.maxCurrentMa == peak && r.maxCurrentMa > 0) "（满速）" else ""
                    BasicComponent(
                        title = "${r.lowC}~${r.highC} °C$mark · ${ChargePowerTiers.label(r.maxCurrentMa)}",
                        summary = "电流上限 ${r.maxCurrentMa} mA" +
                            (r.normalFvMv.takeIf { it > 0 }?.let { " · FV ${it} mV" } ?: "") +
                            (r.ffcFvMv.takeIf { it > 0 }?.let { " · FFC FV ${it} mV" } ?: ""),
                    )
                    if (r.normalCurve.isNotEmpty()) {
                        if (r.normalCurveKey.isNotEmpty()) {
                            ArrowPreference(
                                title = "普通曲线",
                                summary = curveSummary(r.normalCurve),
                                onClick = { editingCurve = CurveEdit(r.normalCurveKey, "普通曲线 ${r.lowC}~${r.highC}°C", r.normalCurve) },
                            )
                        } else {
                            BasicComponent(title = "普通曲线", summary = curveSummary(r.normalCurve))
                        }
                    }
                    if (r.ffcCurve.isNotEmpty()) {
                        if (r.ffcCurveKey.isNotEmpty()) {
                            ArrowPreference(
                                title = "FFC 曲线",
                                summary = curveSummary(r.ffcCurve),
                                onClick = { editingCurve = CurveEdit(r.ffcCurveKey, "FFC 曲线 ${r.lowC}~${r.highC}°C", r.ffcCurve) },
                            )
                        } else {
                            BasicComponent(title = "FFC 曲线", summary = curveSummary(r.ffcCurve))
                        }
                    }
                }
            }
        }

        item(key = "full_hint") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(
                    text = "温区与曲线来自 mca_strategy_quick_charge 的 temp_para（字段顺序与同平台驱动 mca_quick_charger.h 一致）；曲线可点开拖动节点调整，改动需打包刷入并重启生效。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }

    editingCurve?.let { c ->
        ChargeCurveDialog(
            title = c.title,
            points = c.points,
            onDismiss = { editingCurve = null },
            onConfirm = { newPoints ->
                AppState.panelPatch = AppState.panelPatch.copy(
                    chargeCurves = AppState.panelPatch.chargeCurves + (c.key to newPoints),
                )
                editingCurve = null
            },
        )
    }
}

private data class CurveEdit(val key: String, val title: String, val points: List<ChargeCurvePoint>)

/** 曲线摘要：每个点「电压mV 最大/最小mA」连成一行，过长时截断。 */
private fun curveSummary(points: List<ChargeCurvePoint>): String =
    points.joinToString(" · ") { "${it.voltageMv}mV ${it.currentMaxMa}/${it.currentMinMa}mA" }

@Composable
fun ChargeParamsPage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
) {
    val dtboContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (!AppState.dtboLoadDone) AppState.readDtbo(dtboContext)
    }
    val chargeInfo = AppState.chargeInfo
    val chargePatch = AppState.panelPatch.chargeValues
    var message by remember { mutableStateOf<String?>(null) }
    var editingCharge by remember { mutableStateOf<ChargeProp?>(null) }
    var editingTable by remember { mutableStateOf<ChargeProp?>(null) }

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (chargeInfo == null) {
            item(key = "params_empty") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "充电参数",
                        summary = AppState.dtboLoadState ?: "未在当前 DTBO 镜像中识别到充电相关属性",
                    )
                }
            }
            return@LazyColumn
        }

        if (message != null) {
            item(key = "params_message") {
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

        item(key = "unverified_warning") {
            Card(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    text = "⚠ 温度保护项可修改，协商功率声明值 / 电流限制仅展示。修改充电功率与电流属于系统级写操作，错误数值可能导致充电异常、过热或无法开机。改动写入待打包补丁，需在 DTBO 打包页刷入并重启才生效。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        val tempProps = chargeInfo.byGroup(ChargeGroup.TEMPERATURE)
        if (tempProps.isNotEmpty()) {
            item(key = "temp_card") {
                ChargePropCard(
                    props = tempProps,
                    patch = chargePatch,
                    tablePatch = AppState.panelPatch.chargeTables,
                    dtboMissing = false,
                    onEdit = { editingCharge = it },
                    onEditTable = { editingTable = it },
                )
            }
        }

        val powerProps = chargeInfo.byGroup(ChargeGroup.POWER)
        if (powerProps.isNotEmpty()) {
            item(key = "power_card") {
                ChargePropCard(
                    props = powerProps,
                    patch = chargePatch,
                    tablePatch = AppState.panelPatch.chargeTables,
                    dtboMissing = true,
                    footnote = "这是与充电头协商的功率声明值（如 90W），用于系统显示档位。",
                    onEdit = { editingCharge = it },
                    onEditTable = { editingTable = it },
                )
            }
        }

        val currentProps = chargeInfo.byGroup(ChargeGroup.CURRENT)
        if (currentProps.isNotEmpty()) {
            item(key = "current_card") {
                ChargePropCard(
                    props = currentProps,
                    patch = chargePatch,
                    tablePatch = AppState.panelPatch.chargeTables,
                    dtboMissing = true,
                    footnote = "分流电流数组（div_max_curr / div_single_curr）决定双电芯实际充电功率。",
                    onEdit = { editingCharge = it },
                    onEditTable = { editingTable = it },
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
    footnote: String? = null,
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
        if (footnote != null) {
            Text(
                text = footnote,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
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
    /** 允许输入的范围；默认 u32 全范围，调用方可按物理量收窄。 */
    range: LongRange = 0L..0xFFFFFFFFL,
) {
    var text by remember { mutableStateOf(prop.value.toString()) }
    val raw = text.trim()
    val parsed: Long? = when (prop.unit) {
        ChargeUnit.MILLIWATT -> {
            if (raw.contains('.')) raw.toDoubleOrNull()?.let { (it * 1000).toLong() }
            else raw.toLongOrNull()
        }
        else -> raw.toLongOrNull()
    }
    val valid = parsed != null && parsed in range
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
                "请输入 ${range.first} - ${range.last} 之间的数值"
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
