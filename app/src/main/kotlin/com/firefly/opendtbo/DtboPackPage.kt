package com.firefly.opendtbo

import com.firefly.opendtbo.ui.theme.pageScrollModifier
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import com.firefly.opendtbo.ui.theme.overScrollTopAppBar
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRestorer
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
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.device.BackupRecord

private const val ROLLBACK_COUNTDOWN_SECONDS = 3

/**
 * DTBO 分区管理页（二级页）：DTBO 备份（主动备份 + 回滚 + 历史列表）与打包刷入两块。
 * 历史列表只显示名字和时间，点条目进三级详情页；详情含改动项目/大小。
 */
@Composable
fun DtboPackPage(
    innerPadding: PaddingValues,
    onOpenMenu: () -> Unit,
    onOpenBackupDetail: (BackupRecord) -> Unit,
    scrollBehavior: ScrollBehavior? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var backups by remember { mutableStateOf<List<BackupRecord>>(emptyList()) }
    var showNameDialog by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    // 回滚弹窗链状态。
    var showBackupPicker by remember { mutableStateOf(false) }
    var showSlotPicker by remember { mutableStateOf(false) }
    var showWarn by remember { mutableStateOf(false) }
    var showRollbackConfirm by remember { mutableStateOf(false) }
    var targetBackup by remember { mutableStateOf<BackupRecord?>(null) }
    var targetSlot by remember { mutableStateOf<String?>(null) }
    var countdown by remember { mutableIntStateOf(ROLLBACK_COUNTDOWN_SECONDS) }
    var rollingBack by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch { backups = AppState.listBackups(context) }
    }
    LaunchedEffect(Unit) { refresh() }

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item(key = "backup_title") { SmallTitle(text = "DTBO备份") }
        item(key = "backup_action") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                TextButton(
                    text = "主动备份当前分区",
                    onClick = { showNameDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
        item(key = "rollback_action") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                TextButton(
                    text = "回滚DTBO历史版本",
                    onClick = {
                        status = null
                        showBackupPicker = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        status?.let { s ->
            item(key = "backup_status") {
                Text(
                    text = s,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                )
            }
        }
        item(key = "backup_list_title") {
            SmallTitle(text = "历史备份（${backups.size}）")
        }
        backups.forEach { record ->
            item(key = "backup_${record.id}") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ArrowPreference(
                        title = record.name,
                        summary = record.timeText,
                        onClick = { onOpenBackupDetail(record) },
                    )
                }
            }
        }

        item(key = "pack_title") { SmallTitle(text = "打包与刷入") }
        item(key = "pack_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                ArrowPreference(
                    title = "打包与刷入",
                    summary = "仅打包 / 打包并刷入 / 导出镜像",
                    onClick = onOpenMenu,
                )
            }
        }
    }

    // 主动备份命名弹窗。
    if (showNameDialog) {
        var name by remember { mutableStateOf("") }
        AdaptiveDialog(
            show = true,
            title = "备份当前分区",
            summary = "为本次备份命名，便于日后识别。",
            onDismissRequest = { showNameDialog = false },
        ) {
            TextField(
                value = name,
                onValueChange = { name = it },
                label = "备份名称",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Row(
                modifier = Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(text = "取消", onClick = { showNameDialog = false }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = "备份",
                    onClick = {
                        showNameDialog = false
                        scope.launch {
                            val patch = AppState.panelPatch
                            val changes = if (patch.isEmpty) {
                                "无改动（当前分区原样）"
                            } else {
                                listOfNotNull(
                                    patch.dfps?.let { "DFPS ${it.joinToString("/")}" },
                                    patch.framerate?.let { "帧率 ${it}Hz" },
                                    patch.clockrate?.let { "时钟" },
                                    patch.shutdownVoltage?.let { "关机电压 0x${it.toInt().toString(16).uppercase()}" },
                                    patch.chargeValues.takeIf { it.isNotEmpty() }?.let { "充电改动 ${it.size} 项" },
                                ).joinToString(" · ")
                            }
                            val result = AppState.createBackup(context, name.trim(), changes)
                            status = result.fold(
                                onSuccess = { "已备份：${it.name}" },
                                onFailure = { "备份失败：${it.message ?: "未知错误"}" },
                            )
                            refresh()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }

    // 回滚①：选历史备份（只显示名字+时间）。
    if (showBackupPicker) {
        AdaptiveDialog(
            show = true,
            title = "选择回滚版本",
            summary = "选择一个历史备份，将把该备份镜像写入分区。",
            onDismissRequest = { showBackupPicker = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                backups.forEach { record ->
                    TextButton(
                        text = "${record.name} · ${record.timeText}",
                        onClick = {
                            showBackupPicker = false
                            targetBackup = record
                            showSlotPicker = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (backups.isEmpty()) {
                    Text(
                        text = "暂无历史备份",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }

    // 回滚②：选槽位。
    if (showSlotPicker) {
        AdaptiveDialog(
            show = true,
            title = "选择目标槽位",
            summary = "回滚镜像将写入所选槽位的 dtbo 分区。",
            onDismissRequest = { showSlotPicker = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "槽位 _a", onClick = {
                    showSlotPicker = false; targetSlot = "a"; showWarn = true
                }, modifier = Modifier.fillMaxWidth())
                TextButton(text = "槽位 _b", onClick = {
                    showSlotPicker = false; targetSlot = "b"; showWarn = true
                }, modifier = Modifier.fillMaxWidth())
                TextButton(text = "当前槽（自动）", onClick = {
                    showSlotPicker = false; targetSlot = null; showWarn = true
                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }

    // 回滚③：风险警告。
    if (showWarn) {
        AdaptiveDialog(
            show = true,
            title = "回滚风险警告",
            summary = "临时 Root / 一次性 Root 禁止用于刷入：进程退出后权限失效，dd 写到一半会导致分区损坏、设备无法开机。" +
                "请使用已持久化的 Root（KernelSU / Magisk 完整环境），并确认已备好救砖手段。" +
                "回滚到错误版本或与当前面板不匹配可能导致无法开机。",
            onDismissRequest = { showWarn = false },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(text = "取消", onClick = { showWarn = false }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = "我已了解，继续",
                    onClick = {
                        showWarn = false
                        countdown = ROLLBACK_COUNTDOWN_SECONDS
                        showRollbackConfirm = true
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }

    // 回滚④：3 秒倒计时强确认。
    if (showRollbackConfirm) {
        LaunchedEffect(Unit) {
            countdown = ROLLBACK_COUNTDOWN_SECONDS
            while (countdown > 0) { delay(1000); countdown -= 1 }
        }
        AdaptiveDialog(
            show = showRollbackConfirm,
            title = "确认回滚",
            summary = "将把「${targetBackup?.name ?: "备份"}」写入${targetSlot?.let { "槽位 _$it" } ?: "当前槽"}。写错可能导致无法开机，请确认已备份。",
            onDismissRequest = { if (!rollingBack) showRollbackConfirm = false },
        ) {
            status?.let {
                Text(text = it, style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(text = "取消", onClick = { if (!rollingBack) showRollbackConfirm = false },
                    modifier = Modifier.weight(1f), enabled = !rollingBack)
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = when {
                        rollingBack -> "刷入中…"
                        countdown > 0 -> "请稍候 ${countdown}s"
                        else -> "确认刷入"
                    },
                    onClick = {
                        if (rollingBack || countdown > 0) return@TextButton
                        val backup = targetBackup ?: return@TextButton
                        rollingBack = true
                        status = null
                        scope.launch {
                            val result = AppState.rollbackBackup(context, backup, targetSlot)
                            rollingBack = false
                            result.fold(
                                onSuccess = {
                                    showRollbackConfirm = false
                                    status = "已回滚 ${it.node} 并备份当前分区到 ${it.backup ?: "（备份失败）"}"
                                },
                                onFailure = { status = "回滚失败：${it.message ?: "未知错误"}" },
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !rollingBack && countdown == 0,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
