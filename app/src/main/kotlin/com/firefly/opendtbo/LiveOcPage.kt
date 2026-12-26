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
fun LiveOcPage(
    innerPadding: PaddingValues,
    selectedKoId: String? = null,
    onOpenKoSelector: (LiveOcCatalog.Match?) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var state by remember { mutableStateOf(OcState.Loading) }
    var match by remember { mutableStateOf<LiveOcCatalog.Match?>(null) }
    var catalogUpdatedAt by remember { mutableStateOf<String?>(null) }
    var selectedEntry by remember { mutableStateOf<LiveOcCatalog.Entry?>(null) }
    val selectedEntryId = selectedKoId
    var message by remember { mutableStateOf("正在检查适配…") }
    var busy by remember { mutableStateOf(false) }
    var currentHz by remember { mutableStateOf<Float?>(null) }
    var displayModeCacheMissing by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var slowCheck by remember { mutableStateOf(false) }

    /**
     * 清理残留状态：卸载已驻留模块、恢复残留设置。
     * 刻意不重启 HWC —— 杀 HWC 会连带触发用户态重启，绝不能发生在 insmod 之前。
     */
    fun cleanupResidual(
        entry: LiveOcCatalog.Entry,
        previousValues: List<String>? = null,
    ): Result<Unit> = runCatching {
        if (AppState.accessLevel == AccessLevel.READ_ONLY) return@runCatching
        if (LiveOcController.isLoaded(entry.moduleName)) {
            LiveOcController.unload(entry.moduleName).onFailure { throw it }
        }
        if (previousValues != null) {
            LiveOcController.restoreSettings(entry.settings, previousValues).onFailure { throw it }
        } else if (LiveOcController.hasResidualSettings(entry.settings)) {
            LiveOcController.restoreSettings(entry.settings).onFailure { throw it }
        }
    }

    fun refreshStatus(entry: LiveOcCatalog.Entry?) {
        if (entry == null) return
        // 只读预览模式无 root，跳过 su 探测
        if (AppState.accessLevel == AccessLevel.READ_ONLY) {
            currentHz = LiveOcController.currentRefreshHz(context)
            state = OcState.Ready
            message = "已匹配适配，可以临时启用"
            return
        }
        currentHz = LiveOcController.currentRefreshHz(context)
        val loaded = LiveOcController.isLoaded(entry.moduleName)
        if (loaded) {
            // 用户态重启后 MIUI 可能重置刷新率设置，模块仍在时自动补齐，不重启 HWC。
            val values = LiveOcController.readSettingsValues(entry.settings)
            val targetReached = entry.settings.isNotEmpty() &&
                entry.settings.indices.all { i ->
                    LiveOcController.isResidualValue(values[i], entry.settings[i].value)
                }
            if (!targetReached) {
                LiveOcController.applySettings(entry.settings)
            }
            state = OcState.Active
            val targetFps = entry.targetFps?.toFloat()
            displayModeCacheMissing = targetFps != null &&
                !LiveOcController.hasTargetDisplayMode(targetFps.toInt())
            // 用户态重启会清空内核 dmesg ring buffer，verifyLog 可能已不可见；
            // 以实时刷新率是否达到目标值作为首要判定（与 com.hm.fps 口径一致）。
            val effective = targetFps != null && currentHz != null && currentHz!! >= targetFps - 5f
            val rewritten = entry.verifyLog != null && LiveOcController.hasVerifyLog(entry.verifyLog)
            message = when {
                effective -> "模块已加载，临时超频生效中（重启手机后失效）"
                displayModeCacheMissing -> "模块已加载，系统显示模式缓存已回退，可点击「刷新率未生效？点击恢复」"
                rewritten -> "模块已加载并完成模式改写，当前刷新率尚未生效，可尝试重新应用设置"
                else -> "模块已加载，等待显示层重新枚举"
            }
            return
        }
        if (LiveOcController.hasResidualSettings(entry.settings)) {
            LiveOcController.restoreSettings(entry.settings)
            message = "已清理上次残留的刷新率设置，可以临时启用"
        } else {
            message = "已匹配适配，可以临时启用"
        }
        state = OcState.Ready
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
                    catalogUpdatedAt = catalog?.updatedAt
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
                    // 默认选中内核精确匹配的条目；无匹配时优先选同机型最新版本供查看/选择。
                    selectedEntry = m.entry ?: m.candidates.firstOrNull()
                    if (m.entry != null) {
                        refreshStatus(m.entry)
                    } else {
                        state = OcState.Unsupported
                        message = m.reason
                    }
                },
                onFailure = {
                    state = OcState.Unsupported
                    catalogUpdatedAt = null
                    selectedEntry = null
                    match = LiveOcCatalog.Match(null, it.message ?: "无法检查适配")
                    message = match?.reason ?: "无法检查适配"
                },
            )
        }
    }

    fun enable(entry: LiveOcCatalog.Entry) {
        scope.launch {
            busy = true
            message = "正在准备临时超频模块…"
            var savedValues: List<String>? = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 先记录启用前的设置原值，失败或关闭时精确还原（不误删原厂键）。
                    savedValues = LiveOcController.readSettingsValues(entry.settings)
                    LiveOcController.saveBaseline(context, entry.settings, savedValues)
                    cleanupResidual(entry, savedValues).getOrThrow()
                    val baselineErrors = LiveOcController.failedModeErrorCount()
                    message = "正在下载并校验模块…"
                    val ko = LiveOcCatalog.downloadKo(context.cacheDir, entry).getOrThrow()
                    val remote = LiveOcController.stageKo(ko, entry.moduleName).getOrThrow()
                    message = "正在加载模块…"
                    LiveOcController.load(remote, entry.insmodParams).getOrThrow()
                    LiveOcController.cleanStage(remote)
                    if (entry.settings.isNotEmpty()) {
                        message = "正在应用刷新率设置…"
                        LiveOcController.applySettings(entry.settings).getOrThrow()
                    }
                    // HWC 重启只产生 early_trigger，不必然调用 dsi_display_set_mode；
                    // 需显式触发一次 120Hz modeset 激活 KO 的 kprobe 完成就地改写
                    // （同时 REC3 保留 120Hz fallback，避免 find_mode 失败风暴）。
                    message = "正在触发显示模式切换…"
                    LiveOcController.triggerSourceModeSet().getOrThrow()
                    if (!entry.verifyLog.isNullOrBlank()) {
                        message = "正在等待显示模式改写完成…"
                        require(LiveOcController.waitForVerifyLog(entry.verifyLog)) {
                            "内核未完成模式改写"
                        }
                    }
                    if (entry.settings.isNotEmpty()) {
                        LiveOcController.applySettings(entry.settings).getOrThrow()
                    }
                    // 改写完成后重启 HWC，使其重新枚举含 135vid 的 DRM 模式列表。
                    // 用户态重启可能杀死 App 进程，等待与补写设置放在独立 root shell 内。
                    if (!entry.restartHwc.isNullOrBlank()) {
                        message = "正在重启显示服务，系统界面将短暂重启…"
                        LiveOcController.restartHwcAndReapply(entry).getOrThrow()
                    }
                    delay(1500)
                    require(LiveOcController.isVerificationPassed(entry, baselineErrors)) {
                        "显示服务重启后验收未通过"
                    }
                }
            }
            busy = false
            result.fold(
                onSuccess = {
                    state = OcState.Active
                    message = "临时超频已启用，重启手机后自动失效"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
                onFailure = {
                    // 中途失败或验收不通过时整链回滚，避免留下半状态导致闪屏/黑屏。
                    withContext(Dispatchers.IO) { cleanupResidual(entry, savedValues) }
                    state = OcState.Ready
                    message = "启用失败，已恢复原设置：${it.message ?: "未知错误"}"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
            )
        }
    }

    fun disable(entry: LiveOcCatalog.Entry) {
        scope.launch {
            busy = true
            message = "正在恢复原刷新率并重启设备…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val previousValues = LiveOcController.loadBaseline(context, entry.settings)
                    // 无条件先删除全部超频键，再按启用前基线写回非空值；
                    // 没有基线时保持全部删除，绝不能把当前 135/0 当作"原值"写回。
                    LiveOcController.restoreSettings(entry.settings).getOrThrow()
                    if (previousValues != null) {
                        LiveOcController.restoreSettings(entry.settings, previousValues).getOrThrow()
                    }
                    LiveOcController.clearBaseline(context)
                    // 就地改写只存在于运行内存，真重启可彻底清除 135Hz 模式缓存与时钟状态。
                    LiveOcController.rebootDevice().getOrThrow()
                }
            }
            busy = false
            result.onFailure {
                state = OcState.Error
                message = "关闭失败：${it.message ?: "未知错误"}"
                currentHz = LiveOcController.currentRefreshHz(context)
            }
        }
    }

    LaunchedEffect(Unit) { loadCatalog() }

    // 二级页选中版本后回传：按内核 release 精确匹配判定是否支持，而非按条目 ID。
    // 同一内核可存在多个 KO 版本（如 v3.1 推荐 / v3.0 对照），不应因选中非默认条目而误报「不支持」。
    LaunchedEffect(match, selectedEntryId) {
        val m = match ?: return@LaunchedEffect
        val chosen = m.candidates.firstOrNull { it.id == selectedEntryId } ?: m.entry
        selectedEntry = chosen
        showConfirm = false
        val currentKernel = AppState.deviceInfo?.kernelVersion?.trim()
        if (chosen != null && currentKernel != null &&
            chosen.kernelRelease.trim() == currentKernel
        ) {
            refreshStatus(chosen)
        } else if (chosen != null) {
            state = OcState.Unsupported
            message = "内核版本不匹配：需要 ${chosen.kernelRelease}，当前 $currentKernel"
        }
    }

    val entry = selectedEntry
    val active = state == OcState.Active && entry?.id == match?.entry?.id
    val kernelRelease = AppState.deviceInfo?.kernelVersion
    val readOnly = AppState.accessLevel == AccessLevel.READ_ONLY
    val (supportState, supportSummary) = LiveOcSupportState(state, match, entry)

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
                onClick = { onOpenKoSelector(match) },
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
                    BasicComponent(title = "KO 文件", summary = entry.koFileName)
                    BasicComponent(title = "构建 / 提交时间", summary = entry.displayTime)
                    entry.builtAt?.commit?.let {
                        BasicComponent(title = "来源提交", summary = it)
                    }
                    if (catalogUpdatedAt != null) {
                        BasicComponent(title = "适配清单更新", summary = catalogUpdatedAt)
                    }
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
                        text = "启用会加载内核模块并触发一次系统界面重启（约 30 秒）；关闭会恢复原刷新率并重启手机。请避免在通话或重要操作中操作。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    // deprecated 对照条目仅作查看/回退参考，App 运行时加载会触发
                    // failed to find mode 风暴与闪屏/黑屏，禁止直接启用。
                    val deprecated = entry.status.equals("deprecated", ignoreCase = true)
                    if (deprecated && !active) {
                        Text(
                            text = "此版本已弃用，仅作对照/回退参考；在 App 运行时启用会导致显示异常，不可启用。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.error,
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    Button(
                        onClick = { if (active) disable(entry) else showConfirm = true },
                        enabled = !busy && !readOnly && (active || !deprecated),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = when {
                                busy -> "处理中…"
                                active -> "关闭临时超频"
                                deprecated -> "此版本不可启用"
                                else -> "启用临时超频"
                            }
                        )
                    }
                    // 开屏自愈未覆盖或用户想立即恢复时提供手动触发，
                    // 仅在模块已驻留且 DisplayModeRecord 丢失目标档时重启 HWC。
                    if (active && entry.targetFps != null && displayModeCacheMissing) {
                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            text = "刷新率未生效？点击恢复",
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    LiveOcController.ensureRefreshAfterScreenOn(entry)
                                    currentHz = LiveOcController.currentRefreshHz(context)
                                    message = "已尝试恢复显示模式，请查看当前刷新率"
                                }
                            },
                            enabled = !busy && !readOnly,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        text = "选择 KO 版本",
                        onClick = { onOpenKoSelector(match) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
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
            summary = "将从适配仓库下载并校验 ${entry.koFileName}，通过 root 临时加载并调整刷新率设置，随后触发一次系统界面重启（约 30 秒）。不写入分区、不安装 KSU 模块，重启手机后自动失效；关闭时会恢复原刷新率并重启手机。内核模块属于系统级操作，存在显示异常风险，请确认继续。",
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

