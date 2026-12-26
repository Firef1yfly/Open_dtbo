package com.firefly.opendtbo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import com.firefly.opendtbo.device.LiveOcCatalog
import com.firefly.opendtbo.device.LiveOcController

/**
 * 临时屏幕超频：只加载从适配仓库下载并校验过的 KO，不刷分区、不安装 KSU 模块、
 * 不做开机自动加载，重启后失效。仓库里没有当前设备/内核的适配条目时显示「不支持」。
 */
@Composable
fun LiveOcPage(innerPadding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var state by remember { mutableStateOf(OcState.Loading) }
    var match by remember { mutableStateOf<LiveOcCatalog.Match?>(null) }
    var message by remember { mutableStateOf("正在检查适配…") }
    var busy by remember { mutableStateOf(false) }
    var currentHz by remember { mutableStateOf<Float?>(null) }
    var showConfirm by remember { mutableStateOf(false) }
    var slowCheck by remember { mutableStateOf(false) }

    fun refreshStatus(entry: LiveOcCatalog.Entry?) {
        currentHz = LiveOcController.currentRefreshHz(context)
        if (entry == null) return
        val loaded = LiveOcController.isLoaded(entry.moduleName)
        state = if (loaded) OcState.Active else OcState.Ready
        message = if (loaded) {
            "模块已加载，临时超频生效中（重启后失效）"
        } else {
            "已匹配适配，可以临时启用"
        }
    }

    fun loadCatalog() {
        scope.launch {
            state = OcState.Loading
            message = "正在检查适配…"
            slowCheck = false
            val slowHint = launch {
                delay(LIVE_OC_SLOW_CHECK_MILLIS)
                if (state == OcState.Loading) slowCheck = true
            }
            val result = withContext(Dispatchers.IO) {
                LiveOcCatalog.load(context.cacheDir).mapCatching { catalog ->
                    val info = AppState.ensureDeviceInfo(BuildConfig.VERSION_NAME)
                    if (catalog == null) {
                        LiveOcCatalog.Match(null, "无法获取适配清单，请检查网络")
                    } else {
                        LiveOcCatalog.match(
                            catalog,
                            info.deviceCodename,
                            info.kernelVersion,
                        )
                    }
                }
            }
            slowHint.cancel()
            slowCheck = false
            result.fold(
                onSuccess = { m ->
                    match = m
                    if (m.supported) {
                        refreshStatus(m.entry)
                    } else {
                        state = OcState.Unsupported
                        message = m.reason
                    }
                },
                onFailure = {
                    state = OcState.Unsupported
                    match = LiveOcCatalog.Match(null, it.message ?: "无法检查适配")
                    message = match?.reason ?: "无法检查适配"
                },
            )
        }
    }

    fun enable(entry: LiveOcCatalog.Entry) {
        scope.launch {
            busy = true
            message = "正在下载并校验模块…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val ko = LiveOcCatalog.downloadKo(context.cacheDir, entry).getOrThrow()
                    val remote = LiveOcController.stageKo(ko, entry.moduleName).getOrThrow()
                    message = "正在加载模块…"
                    LiveOcController.load(remote, entry.insmodParams).getOrThrow()
                    if (entry.settings.isNotEmpty()) {
                        message = "正在应用刷新率设置…"
                        LiveOcController.applySettings(entry.settings).getOrThrow()
                    }
                    if (!entry.restartHwc.isNullOrBlank()) {
                        message = "正在重启显示合成服务…"
                        LiveOcController.restartHwc(entry.restartHwc).getOrThrow()
                    }
                    // 等待模式重新枚举后读取实时刷新率。
                    delay(1500)
                    LiveOcController.cleanStage(remote)
                }
            }
            busy = false
            result.fold(
                onSuccess = {
                    state = OcState.Active
                    message = "临时超频已启用，重启后自动失效"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
                onFailure = {
                    state = OcState.Ready
                    message = "启用失败：${it.message ?: "未知错误"}"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
            )
        }
    }

    fun disable(entry: LiveOcCatalog.Entry) {
        scope.launch {
            busy = true
            message = "正在关闭临时超频…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    LiveOcController.unload(entry.moduleName).getOrThrow()
                    LiveOcController.restoreSettings(entry.settings).getOrThrow()
                    if (!entry.restartHwc.isNullOrBlank()) {
                        LiveOcController.restartHwc(entry.restartHwc)
                    }
                    delay(1000)
                }
            }
            busy = false
            result.fold(
                onSuccess = {
                    state = OcState.Ready
                    message = "已关闭，刷新率恢复系统默认"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
                onFailure = {
                    state = OcState.Error
                    message = "关闭失败：${it.message ?: "未知错误"}"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
            )
        }
    }

    LaunchedEffect(Unit) { loadCatalog() }

    val entry = match?.entry
    val active = state == OcState.Active
    val kernelRelease = AppState.deviceInfo?.kernelVersion
    val readOnly = AppState.accessLevel == AccessLevel.READ_ONLY
    val (supportState, supportSummary) = LiveOcSupportState(state, match)

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        ),
    ) {
        item(key = "oc_title") {
            SmallTitle(text = "临时屏幕超频")
        }
        item(key = "oc_status_card") {
            LiveOcStatusCard(
                state = supportState,
                summary = supportSummary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (state == OcState.Loading) {
            item(key = "oc_wait_hint") {
                Card(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(),
                ) {
                    Column {
                        Text(
                            text = "正在检查适配，请耐心等待…",
                            style = MiuixTheme.textStyles.body2,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                        )
                        if (slowCheck) {
                            Text(
                                text = "首次连接适配仓库或网络较慢时可能需要更久，请保持网络畅通；若长时间无响应，可稍后点击下方「重新检查适配」。",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                            )
                        } else {
                            Text(
                                text = "正在读取设备与内核信息并比对适配清单。",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            )
                        }
                    }
                }
            }
        } else {
            item(key = "oc_state") {
                Card(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(),
                ) {
                    Column {
                        BasicComponent(
                            title = "当前刷新率",
                            summary = currentHz?.let { LiveOcController.formatHz(it) } ?: "读取中…",
                        )
                        Text(
                            text = message,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }

        if (entry != null) {
            item(key = "oc_detail") {
                SmallTitle(text = "模块信息")
            }
            item(key = "oc_detail_card") {
                Card(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(),
                ) {
                    BasicComponent(title = "适配名称", summary = entry.name)
                    BasicComponent(title = "当前设备", summary = AppState.deviceInfo?.deviceCodename ?: "未知")
                    if (!kernelRelease.isNullOrBlank()) {
                        BasicComponent(title = "当前内核", summary = kernelRelease)
                    }
                    BasicComponent(title = "适配设备", summary = entry.device)
                    BasicComponent(title = "适配内核", summary = entry.kernelRelease)
                    BasicComponent(title = "模块", summary = entry.moduleName)
                    if (entry.targetFps != null) {
                        BasicComponent(title = "目标刷新率", summary = "${entry.targetFps} Hz")
                    }
                    if (entry.targetClockHz != null) {
                        val mhz = entry.targetClockHz / 1_000_000
                        BasicComponent(
                            title = "目标 DSI 时钟",
                            summary = "0x${"%X".format(entry.targetClockHz)} / ${entry.targetClockHz} Hz（${mhz} MHz）",
                        )
                    }
                    entry.notes?.let {
                        Text(
                            text = it,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            item(key = "oc_actions") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "启用时会自动热重启显示服务，屏幕可能短暂闪烁或黑屏数秒；请避免在通话或重要操作中启用。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    Button(
                        onClick = { if (active) disable(entry) else showConfirm = true },
                        enabled = !busy && !readOnly,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = when {
                                busy -> "处理中…"
                                active -> "关闭临时超频"
                                else -> "启用临时超频"
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        text = "重新检查适配",
                        onClick = ::loadCatalog,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            item(key = "oc_unsupported") {
                Card(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(),
                ) {
                    Column {
                        Text(
                            text = "当前设备不支持临时屏幕超频",
                            style = MiuixTheme.textStyles.title3,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                        )
                        if (!kernelRelease.isNullOrBlank()) {
                            BasicComponent(title = "当前内核", summary = kernelRelease)
                        }
                        if (readOnly) {
                            Text(
                                text = "只读预览模式：未检测到 Root 权限，无法加载内核模块",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                        Text(
                            text = match?.reason ?: message,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
                TextButton(
                    text = "重新检查适配",
                    onClick = ::loadCatalog,
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (showConfirm && entry != null) {
        WindowDialog(
            show = true,
            title = "启用临时屏幕超频",
            summary = "将从适配仓库下载并校验 ${entry.moduleName}.ko，通过 root 临时加载并调整刷新率设置，并自动热重启显示服务（屏幕可能短暂闪烁或黑屏数秒）。不写入分区、不安装 KSU 模块，重启后自动失效。内核模块属于系统级操作，存在显示异常风险，请确认继续。",
            onDismissRequest = { showConfirm = false },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    text = "取消",
                    onClick = { showConfirm = false },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = "继续",
                    onClick = {
                        showConfirm = false
                        enable(entry)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
