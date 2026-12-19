package com.firefly.opendtbo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import com.firefly.opendtbo.device.DtboEditor
import com.firefly.opendtbo.device.DtboFlasher
import com.firefly.opendtbo.device.PanelPatch
import java.io.File

/** 刷入前的强确认：3 秒倒计时期间确认键不可点。 */
private const val FLASH_COUNTDOWN_SECONDS = 3

/** DTBO 分区页：分区信息、重新读取、打包与刷入。 */
@Composable
fun DtboPage(
    innerPadding: PaddingValues,
    onOpenUnpack: () -> Unit,
    panelToken: String?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dump = AppState.dtboDump
    val table = AppState.dtboTable

    var rereading by remember { mutableStateOf(false) }
    var rereadError by remember { mutableStateOf<String?>(null) }

    // 打包时用的面板改动（刷新率页写入 AppState.panelPatch）。
    val patch = AppState.panelPatch
    var packing by remember { mutableStateOf(false) }
    var packResult by remember { mutableStateOf<String?>(null) }
    var packError by remember { mutableStateOf<String?>(null) }

    var showFlashDialog by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(FLASH_COUNTDOWN_SECONDS) }
    var flashing by remember { mutableStateOf(false) }
    var flashError by remember { mutableStateOf<String?>(null) }
    var flashOk by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        ),
    ) {
        item(key = "dump_title") {
            SmallTitle(text = "分区")
        }
        item(key = "dump_card") {
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (dump != null) {
                    BasicComponent(title = "来源分区", summary = dump.node)
                    BasicComponent(title = "读取位置", summary = dump.file)
                    BasicComponent(title = "大小", summary = formatBytes(dump.sizeBytes))
                } else {
                    Text(
                        text = "本次启动尚未读取 dtbo 分区",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                ArrowPreference(
                    title = if (rereading) "正在重新读取…" else "重新读取 dtbo 分区",
                    summary = rereadError ?: "使用 Root 权限重新导出并解析当前分区",
                    onClick = {
                        if (rereading) return@ArrowPreference
                        rereading = true
                        rereadError = null
                        scope.launch {
                            AppState.readDtbo(context).fold(
                                onSuccess = { rereading = false },
                                onFailure = {
                                    rereading = false
                                    rereadError = "重新读取失败：${it.message ?: "未知错误"}"
                                },
                            )
                        }
                    },
                )
            }
        }

        if (table != null) {
            item(key = "unpack_title") {
                SmallTitle(text = "解包")
            }
            item(key = "unpack_card") {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(title = "表头 magic", summary = table.magicText)
                    BasicComponent(title = "版本", summary = "${table.version}")
                    BasicComponent(title = "条目数", summary = "${table.entryCount}")
                    BasicComponent(title = "解出节点", summary = "${table.nodeCount} 个")
                    ArrowPreference(
                        title = "查看解包结果",
                        summary = "AVB 校验与分区镜像概要",
                        onClick = onOpenUnpack,
                    )
                }
            }

            item(key = "pack_title") {
                SmallTitle(text = "打包")
            }
            item(key = "pack_card") {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "待写入的改动",
                        summary = patch.describe(),
                    )
                    BasicComponent(
                        title = "目标面板",
                        summary = panelToken?.ifBlank { "未知" } ?: "未知",
                    )
                    ArrowPreference(
                        title = if (packing) "正在打包…" else "打包 dtbo 镜像",
                        summary = packError
                            ?: packResult
                            ?: "把当前镜像与刷新率改动合并，输出到应用缓存",
                        onClick = {
                            if (packing) return@ArrowPreference
                            if (patch.isEmpty) {
                                packError = "还没有任何改动，请先在「屏幕 → 刷新率管理」里调整"
                                return@ArrowPreference
                            }
                            packing = true
                            packError = null
                            packResult = null
                            scope.launch {
                                val result = AppState.packDtbo(context, panelToken)
                                packing = false
                                result.fold(
                                    onSuccess = { packResult = it },
                                    onFailure = { packError = "打包失败：${it.message ?: "未知错误"}" },
                                )
                            }
                        },
                    )
                    val packed = AppState.packedImage
                    if (packed != null) {
                        ArrowPreference(
                            title = "刷入 dtbo 分区",
                            summary = flashOk
                                ?: flashError
                                ?: "危险操作：将覆盖当前分区并自动备份",
                            onClick = {
                                flashError = null
                                flashOk = null
                                countdown = FLASH_COUNTDOWN_SECONDS
                                showFlashDialog = true
                            },
                        )
                    }
                }
            }
        }
    }

    // 刷入确认：3 秒倒计时结束后确认键才可用。
    if (showFlashDialog) {
        LaunchedEffect(Unit) {
            countdown = FLASH_COUNTDOWN_SECONDS
            while (countdown > 0) {
                delay(1000)
                countdown -= 1
            }
        }
        WindowDialog(
            show = showFlashDialog,
            title = "刷入 dtbo 分区",
            summary = "将把打包后的镜像写入当前 dtbo 分区。写错可能导致无法开机，" +
                "请确认已备份、且面板参数与屏幕匹配。",
            onDismissRequest = {
                if (!flashing) {
                    showFlashDialog = false
                    flashError = null
                }
            },
        ) {
            flashError?.let {
                Text(
                    text = it,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    text = "取消",
                    onClick = {
                        if (!flashing) {
                            showFlashDialog = false
                            flashError = null
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !flashing,
                )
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
                        flashError = null
                        scope.launch {
                            val result = AppState.flashDtbo(context)
                            flashing = false
                            result.fold(
                                onSuccess = {
                                    showFlashDialog = false
                                    flashOk = "已刷入并备份到 ${it.backup ?: "（备份失败）"}"
                                },
                                onFailure = { flashError = "刷入失败：${it.message ?: "未知错误"}" },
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

/** 把待写入的改动渲染成一行摘要。 */
private fun PanelPatch.describe(): String {
    if (isEmpty) return "无（请在「刷新率管理」或「电池和充电」里调整）"
    val parts = mutableListOf<String>()
    dfps?.let { parts += "DFPS ${it.joinToString("/")}" }
    framerate?.let { parts += "最高 ${it}Hz" }
    clockrate?.let { parts += "面板频率 ${DtboEditor.clockrateLabel(it)}" }
    shutdownVoltage?.let { parts += "关机电压 0x${it.toInt().toString(16).uppercase()}" }
    return parts.joinToString(" · ")
}
