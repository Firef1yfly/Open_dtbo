package com.firefly.opendtbo

import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import com.firefly.opendtbo.ui.theme.overScrollTopAppBar
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRestorer
import com.firefly.opendtbo.ui.theme.pageScrollModifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Subtract
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.device.DtboEditor
import com.firefly.opendtbo.device.PanelPatch
import com.firefly.opendtbo.device.PanelTiming
import com.firefly.opendtbo.device.PanelTuning

/**
 * 刷新率管理：改写当前活跃面板的 DFPS 档位、最高刷新率与面板频率。
 *
 * 页面只展示当前值，点某一项才弹窗修改；档位可以增删，数量变化会在打包时
 * 修改设备树结构。改动只落在内存里的 [AppState.panelPatch]，真正写进镜像要在
 * 返回首页点击绿色状态卡进入「DTBO 分区」后执行打包与刷入。
 */
@Composable
fun RefreshRatePage(
    innerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior? = null,
) {
    val listModifier = pageScrollModifier(scrollBehavior)
    val dtboContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (!AppState.dtboLoadDone) AppState.readDtbo(dtboContext)
    }
    val tuning = AppState.panelTuning
    if (tuning == null) {
        LazyColumn(
            modifier = listModifier.fillMaxWidth(),
            contentPadding = innerPadding,
        ) {
            item(key = "rr_empty") {
                SmallTitle(text = "刷新率")
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        text = AppState.dtboLoadState
                            ?: "未在当前 DTBO 镜像中识别到可调面板参数；该机型可能不使用高通 DSI 面板属性。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        return
    }
    RefreshRateEditor(innerPadding, tuning, scrollBehavior)
}

@Composable
private fun RefreshRateEditor(
    innerPadding: PaddingValues,
    tuning: PanelTuning,
    scrollBehavior: ScrollBehavior?,
) {
    val patch = AppState.panelPatch
    val hasDfps = tuning.hasDfpsProp || patch.dfps != null
    val dfps = patch.dfps ?: tuning.dfps
    // 多 timing 面板（不同帧率各有子节点）：选中目标 timing 后展示该 timing 的原始值。
    val timings = tuning.timingRates
    val selectedTiming: PanelTiming? = if (timings.size > 1) {
        timings.firstOrNull { it.node == patch.timingNode } ?: timings.firstOrNull()
    } else null
    val originalFramerate = selectedTiming?.framerate ?: tuning.framerate
    val originalClockrate = selectedTiming?.clockrate ?: tuning.clockrate
    val framerate = patch.framerate ?: originalFramerate
    val clockrate = patch.clockrate ?: originalClockrate

    var editingDfpsIndex by remember { mutableStateOf<Int?>(null) }
    var addingDfps by remember { mutableStateOf(false) }
    var editingFramerate by remember { mutableStateOf(false) }
    var editingClockrate by remember { mutableStateOf(false) }

    fun updatePatch(transform: (PanelPatch) -> PanelPatch) {
        val next = transform(AppState.panelPatch)
        AppState.panelPatch = if (
            next.framerate == originalFramerate && next.clockrate == originalClockrate &&
            next.dfps == tuning.dfps && next.timingNode == null
        ) {
            next.copy(framerate = null, clockrate = null, dfps = null, timingNode = null)
        } else next
    }

    fun setDfps(next: List<Int>) {
        updatePatch { it.copy(dfps = next.takeIf { it != tuning.dfps }) }
    }

    val rateRange = DtboEditor.RATE_MIN.toLong()..DtboEditor.RATE_MAX.toLong()

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        // 风险提示放在编辑区顶部：改动不会立即改变实时刷新率，
        // 需打包刷入并按设备流程重启后生效；参数不匹配可能黑屏。
        item(key = "rr_risk_notice") {
            Card(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    text = "以下改动仅暂存在内存中，不会立即改变当前刷新率。需到「DTBO 分区」打包刷入并重启后才生效；档位或时钟与原厂面板不匹配可能导致黑屏，操作前请确认已备份原厂镜像并备好恢复手段。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        item(key = "panel_title") {
            SmallTitle(text = "面板")
        }
        item(key = "panel_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(title = "面板名称", summary = tuning.panelName)
                if (tuning.width > 0 && tuning.height > 0) {
                    BasicComponent(title = "分辨率", summary = "${tuning.width} × ${tuning.height}")
                }
                BasicComponent(title = "节点", summary = tuning.panelNode)
            }
        }

        if (hasDfps) {
            item(key = "dfps_title") {
                SmallTitle(text = "DFPS 档位")
            }
            item(key = "dfps_card") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    dfps.forEachIndexed { index, value ->
                        ArrowPreference(
                            title = "档位 ${index + 1}",
                            summary = "${value}Hz",
                            onClick = { editingDfpsIndex = index },
                            endActions = {
                                RemoveSlotAction(
                                    enabled = dfps.size > 1,
                                    onClick = {
                                        setDfps(dfps.filterIndexed { i, _ -> i != index })
                                    },
                                )
                            },
                        )
                    }
                    ArrowPreference(
                        title = "添加档位",
                        summary = if (dfps.size >= DtboEditor.MAX_DFPS_SLOTS) {
                            "最多 ${DtboEditor.MAX_DFPS_SLOTS} 个档位"
                        } else {
                            "在末尾追加一个自定义刷新率档位"
                        },
                        enabled = dfps.size < DtboEditor.MAX_DFPS_SLOTS,
                        onClick = { addingDfps = true },
                    )
                    BasicComponent(
                        title = "档位数量",
                        summary = "${dfps.size} 个（原始 ${tuning.dfps.size} 个）",
                    )
                    BasicComponent(
                        title = "原始档位",
                        summary = tuning.dfps.joinToString(" / ") { "${it}Hz" },
                    )
                }
            }
        } else {
            item(key = "dfps_absent") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "DFPS 档位",
                        summary = "当前面板未声明 qcom,dsi-supported-dfps-list",
                    )
                }
            }
        }

        if (selectedTiming != null) {
            item(key = "timing_title") {
                SmallTitle(text = "时序子节点")
            }
            item(key = "timing_card") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    timings.forEach { t ->
                        ArrowPreference(
                            title = t.label,
                            summary = if (t.node == selectedTiming.node) "当前编辑项" else "点击切换编辑目标",
                            onClick = {
                        // 切换 timing 时清掉上一个 timing 的帧率/时钟改动，避免误写。
                        updatePatch {
                            it.copy(
                                timingNode = if (t.node != selectedTiming.node &&
                                    t.node != timings.firstOrNull()?.node
                                ) t.node else null,
                                framerate = null,
                                clockrate = null,
                            )
                        }
                    },
                        )
                    }
                }
            }
        }

        item(key = "rate_title") {
            SmallTitle(text = "最高刷新率")
        }
        item(key = "rate_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                ArrowPreference(
                    title = "面板帧率",
                    summary = "${framerate}Hz",
                    onClick = { editingFramerate = true },
                )
                BasicComponent(title = "原始帧率", summary = "${originalFramerate}Hz")
            }
        }

        item(key = "clock_title") {
            SmallTitle(text = "面板频率")
        }
        item(key = "clock_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (originalClockrate > 0 || clockrate > 0) {
                    ArrowPreference(
                        title = "时钟频率",
                        summary = DtboEditor.clockrateLabel(clockrate),
                        onClick = { editingClockrate = true },
                    )
                } else {
                    BasicComponent(title = "时钟频率", summary = "当前面板未声明该属性")
                }
                BasicComponent(
                    title = "原始时钟",
                    summary = DtboEditor.clockrateLabel(originalClockrate),
                )
                if (patch.framerate != null || patch.clockrate != null) {
                    BasicComponent(
                        title = "时钟与帧率",
                        summary = "改帧率通常要同步改时钟，否则可能黑屏",
                    )
                }
            }
        }

        item(key = "hint") {
            Text(
                text = "改动只保存在内存里。要刷写分区，请返回首页点击绿色状态卡（「点击管理 DTBO 分区」）进入分区管理，执行打包与刷入。" +
                    "增删档位会改变设备树结构，与原厂面板参数不一致时可能黑屏。" +
                    (if (!hasDfps) " 该面板不支持增删 DFPS 档位，只能改写帧率/时钟。" else ""),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
            )
        }
    }

    // 列表可能被删短，编辑中的下标按当前长度收敛，避免组合期写状态。
    val editingIndex = editingDfpsIndex?.takeIf { it in dfps.indices }
    if (editingIndex != null) {
        NumberInputDialog(
            title = "修改档位 ${editingIndex + 1}",
            summary = "DFPS 档位，单位 Hz",
            initial = dfps[editingIndex].toString(),
            label = "档位 ${editingIndex + 1}（Hz）",
            range = rateRange,
            hint = { value -> "$value Hz" },
            invalidHint = "请输入 ${DtboEditor.RATE_MIN}–${DtboEditor.RATE_MAX} 之间的整数",
            onDismiss = { editingDfpsIndex = null },
            onConfirm = { value ->
                setDfps(dfps.toMutableList().also { it[editingIndex] = value.toInt() })
                editingDfpsIndex = null
            },
        )
    }

    if (addingDfps) {
        NumberInputDialog(
            title = "添加档位",
            summary = "新档位会追加到列表末尾",
            initial = "",
            label = "新档位（Hz）",
            range = rateRange,
            hint = { value -> "$value Hz" },
            invalidHint = "请输入 ${DtboEditor.RATE_MIN}–${DtboEditor.RATE_MAX} 之间的整数",
            onDismiss = { addingDfps = false },
            onConfirm = { value ->
                setDfps(dfps + value.toInt())
                addingDfps = false
            },
        )
    }

    if (editingFramerate) {
        NumberInputDialog(
            title = "面板帧率",
            summary = "面板的最高刷新率",
            initial = framerate.toString(),
            label = "面板帧率（Hz）",
            range = rateRange,
            hint = { value -> "$value Hz" },
            invalidHint = "请输入 ${DtboEditor.RATE_MIN}–${DtboEditor.RATE_MAX} 之间的整数",
            onDismiss = { editingFramerate = false },
            onConfirm = { value ->
                val next = value.toInt()
                updatePatch { it.copy(framerate = next.takeIf { it != originalFramerate }) }
                editingFramerate = false
            },
        )
    }

    if (editingClockrate) {
        NumberInputDialog(
            title = "时钟频率",
            summary = "面板时钟，单位 Hz",
            initial = clockrate.takeIf { it > 0 }?.toString().orEmpty(),
            label = "时钟频率（Hz）",
            range = 1L..0xFFFFFFFFL,
            hint = { value -> "≈ ${DtboEditor.clockrateLabel(value)}" },
            invalidHint = "请输入正整数，单位 Hz",
            onDismiss = { editingClockrate = false },
            onConfirm = { value ->
                updatePatch { it.copy(clockrate = value.takeIf { it != originalClockrate }) }
                editingClockrate = false
            },
        )
    }
}

/** 行尾的「删除档位」动作，用 Miuix 原生图标按钮，不带底色。 */
@Composable
private fun RemoveSlotAction(enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        backgroundColor = Color.Transparent,
        minWidth = 32.dp,
        minHeight = 32.dp,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Subtract),
            contentDescription = "删除档位",
            tint = if (enabled) {
                MiuixTheme.colorScheme.onSurfaceVariantActions
            } else {
                MiuixTheme.colorScheme.disabledOnSurface
            },
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * 数值输入弹窗：点某项才出现，未确认不落库。
 *
 * 按钮沿用 Miuix 对话框的排布（左右等宽、主色在确认侧）。
 */
@Composable
private fun NumberInputDialog(
    title: String,
    summary: String,
    initial: String,
    label: String,
    range: LongRange,
    hint: (Long) -> String,
    invalidHint: String,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val parsed = text.trim().toLongOrNull()
    val valid = parsed != null && parsed in range
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        // 弹窗入场时输入框可能还没挂上，失败就交给用户手动点。
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    AdaptiveDialog(
        show = true,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = text,
            onValueChange = { text = it },
            label = label,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (valid) onConfirm(parsed) },
            ),
            singleLine = true,
        )
        Text(
            text = if (valid) hint(parsed) else invalidHint,
            style = MiuixTheme.textStyles.footnote1,
            color = if (valid) {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            } else {
                MiuixTheme.colorScheme.error
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(
                text = "取消",
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            TextButton(
                text = "确定",
                onClick = { if (valid) onConfirm(parsed) },
                modifier = Modifier.weight(1f),
                enabled = valid,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}
