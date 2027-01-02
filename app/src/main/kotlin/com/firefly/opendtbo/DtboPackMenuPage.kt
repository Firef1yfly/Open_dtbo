package com.firefly.opendtbo

import com.firefly.opendtbo.ui.theme.pageScrollModifier
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import com.firefly.opendtbo.ui.theme.overScrollTopAppBar
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.device.DtboEditor
import com.firefly.opendtbo.device.PanelPatch

private const val MENU_FLASH_COUNTDOWN_SECONDS = 3

/** 把待写入的改动渲染成一行摘要。 */
private fun PanelPatch.describe(): String {
    if (isEmpty) return "无（请在「刷新率管理」或「电池和充电」里调整）"
    val parts = mutableListOf<String>()
    dfps?.let { parts += "DFPS ${it.joinToString("/")}" }
    framerate?.let { parts += "最高 ${it}Hz" }
    clockrate?.let { parts += "面板频率 ${DtboEditor.clockrateLabel(it)}" }
    shutdownVoltage?.let { parts += "关机电压 0x${it.toInt().toString(16).uppercase()}" }
    if (chargeValues.isNotEmpty()) {
        val charge = AppState.chargeInfo
        val labels = chargeValues.keys.map { key ->
            charge?.byKey(key)?.label ?: key.substringAfterLast('|')
        }
        parts += "充电改动 ${labels.size} 项（${labels.take(2).joinToString("、")}${if (labels.size > 2) "…" else ""}）"
    }
    if (chargeTables.isNotEmpty()) {
        parts += "温控/电流表改动 ${chargeTables.size} 项"
    }
    if (chargeCurves.isNotEmpty()) {
        val labels = chargeCurves.keys.map { it.substringAfterLast('|') }
        parts += "充电曲线改动 ${labels.size} 项（${labels.take(2).joinToString("、")}${if (labels.size > 2) "…" else ""}）"
    }
    return parts.joinToString(" · ")
}

/**
 * 三级菜单页：「打包 dtbo 镜像」的三个操作。
 * 点击选项后在本页内展开对应操作区（卡片分区、间距宽松），不使用弹窗。
 */
@Composable
fun DtboPackMenuPage(
    innerPadding: PaddingValues,
    panelToken: String?,
    onBack: () -> Unit,
    scrollBehavior: ScrollBehavior? = null,
) {
    val dtboContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (!AppState.dtboLoadDone) AppState.readDtbo(dtboContext)
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val patch = AppState.panelPatch

    // 当前展开的操作：null=菜单，否则为 pack/flash/export。
    var mode by remember { mutableStateOf<String?>(null) }
    var packing by remember { mutableStateOf(false) }
    var resultText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    // 刷入流程状态。
    var selectedSlot by remember { mutableStateOf<String?>(null) }
    var showWarn by remember { mutableStateOf(false) }
    var showFlash by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(MENU_FLASH_COUNTDOWN_SECONDS) }
    var flashing by remember { mutableStateOf(false) }

    fun checkPatch(): Boolean {
        if (patch.isEmpty) {
            errorText = "还没有任何改动，请先在「屏幕 → 刷新率管理」或「电池和充电」里调整"
            return false
        }
        return true
    }

    fun doPack(action: String, slot: String? = null) {
        if (packing) return
        packing = true
        errorText = null
        resultText = null
        scope.launch {
            val result = AppState.packDtbo(context, panelToken)
            packing = false
            result.fold(
                onSuccess = { msg ->
                    resultText = msg
                    when (action) {
                        "export" -> AppState.exportPackedImage(context).fold(
                            onSuccess = { path -> resultText = "$msg\n已导出到 $path" },
                            onFailure = { errorText = "导出失败：${it.message ?: "未知错误"}" },
                        )
                        "flash" -> {
                            selectedSlot = slot
                            showFlash = true
                        }
                    }
                },
                onFailure = { errorText = "打包失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (mode) {
            null -> {
                item(key = "menu_info") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        BasicComponent(title = "待写入的改动", summary = patch.describe())
                        BasicComponent(
                            title = "目标面板",
                            summary = panelToken?.ifBlank { "未知" } ?: "未知",
                        )
                    }
                }
                item(key = "menu_options") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        ArrowPreference(
                            title = "仅打包 dtbo",
                            summary = "把当前镜像与改动合并，输出到应用缓存",
                            onClick = {
                                errorText = null
                                if (checkPatch()) { mode = "pack"; doPack("pack") }
                            },
                        )
                        ArrowPreference(
                            title = "打包 dtbo 并刷入",
                            summary = "打包后选择槽位，确认后写入分区",
                            onClick = {
                                errorText = null
                                if (checkPatch()) { mode = "flash" }
                            },
                        )
                        ArrowPreference(
                            title = "导出修改后的 dtbo 镜像",
                            summary = "打包并导出到 Downloads 目录",
                            onClick = {
                                errorText = null
                                if (checkPatch()) { mode = "export"; doPack("export") }
                            },
                        )
                    }
                }
                errorText?.let { err ->
                    item(key = "menu_error") {
                        Card(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            colors = CardDefaults.defaultColors(
                                color = MiuixTheme.colorScheme.errorContainer,
                                contentColor = MiuixTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Text(
                                text = err,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }

            "flash" -> {
                item(key = "flash_slots") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        ArrowPreference(
                            title = "槽位 _a",
                            summary = "写入 /dev/block/by-name/dtbo_a",
                            onClick = { selectedSlot = "a"; showWarn = true },
                        )
                        ArrowPreference(
                            title = "槽位 _b",
                            summary = "写入 /dev/block/by-name/dtbo_b",
                            onClick = { selectedSlot = "b"; showWarn = true },
                        )
                        ArrowPreference(
                            title = "当前槽（自动）",
                            summary = "由系统判断当前启动槽",
                            onClick = { selectedSlot = null; showWarn = true },
                        )
                    }
                }
            }

            else -> {
                // pack / export 结果页。
                item(key = "result_card") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        BasicComponent(
                            title = if (packing) "处理中…" else "状态",
                            summary = errorText ?: resultText ?: "—",
                        )
                    }
                }
                item(key = "result_back") {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp)) {
                        TextButton(text = "返回菜单", onClick = { mode = null }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }

    // 风险警告（保留弹窗：这是确认类警告，不是菜单）。
    if (showWarn) {
        AdaptiveDialog(
            show = true,
            title = "刷入风险警告",
            summary = "临时 Root / 一次性 Root 禁止用于刷入：进程退出后权限失效，dd 写到一半会导致分区损坏、设备无法开机。" +
                "请使用已持久化的 Root（KernelSU / Magisk 完整环境），并确认已备份原厂镜像、已备好救砖手段。",
            onDismissRequest = { showWarn = false },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(text = "取消", onClick = { showWarn = false }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = "我已了解，继续",
                    onClick = { showWarn = false; doPack("flash", selectedSlot) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }

    // 刷入确认：3 秒倒计时强确认。
    if (showFlash) {
        LaunchedEffect(Unit) {
            countdown = MENU_FLASH_COUNTDOWN_SECONDS
            while (countdown > 0) { delay(1000); countdown -= 1 }
        }
        AdaptiveDialog(
            show = showFlash,
            title = "刷入 dtbo 分区",
            summary = "目标节点：${selectedSlot?.let { "/dev/block/by-name/dtbo_$it" } ?: "当前槽（需交叉确认）"}；" +
                "刷入前会自动备份该节点，刷后回读校验 SHA-256。写错可能导致无法开机，请确认已备好恢复手段。",
            onDismissRequest = { if (!flashing) showFlash = false },
        ) {
            Text(
                text = "待写入改动：" + patch.describe(),
                style = MiuixTheme.textStyles.body2,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            errorText?.let {
                Text(text = it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(text = "取消", onClick = { if (!flashing) showFlash = false },
                    modifier = Modifier.weight(1f), enabled = !flashing)
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = when {
                        flashing -> "刷入中…"
                        countdown > 0 -> "请稍候 ${countdown}s"
                        else -> "确认刷入"
                    },
                    onClick = {
                        if (flashing || countdown > 0) return@TextButton
                        flashing = true
                        errorText = null
                        scope.launch {
                            val result = AppState.flashDtbo(context, selectedSlot)
                            flashing = false
                            result.fold(
                                onSuccess = {
                                    showFlash = false
                                    mode = "pack"
                                    resultText = "已刷入 ${it.node} 并备份到 ${it.backup ?: "（备份失败）"}"
                                },
                                onFailure = { errorText = "刷入失败：${it.message ?: "未知错误"}" },
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !flashing && countdown == 0,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
