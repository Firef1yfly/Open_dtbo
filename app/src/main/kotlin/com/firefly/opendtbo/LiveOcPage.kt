package com.firefly.opendtbo

import com.firefly.opendtbo.ui.theme.pageScrollModifier
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import com.firefly.opendtbo.ui.component.GlassPrimaryButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import com.firefly.opendtbo.device.DeviceInfoCollector
import com.firefly.opendtbo.device.LiveOcCatalog
import com.firefly.opendtbo.device.LiveOcController
import com.firefly.opendtbo.device.LiveOcProfile
import com.firefly.opendtbo.device.LiveOcSettingPhases
import com.firefly.opendtbo.device.LiveOcRestore
import com.firefly.opendtbo.device.OcRecovery
import com.firefly.opendtbo.device.OcRecoveryActions
import com.firefly.opendtbo.device.OcRecoveryReport

/**
 * 临时屏幕超频：只加载从适配仓库下载并校验过的 KO，不刷分区、不安装 KSU 模块、
 * 不做开机自动加载，重启后失效。仓库里没有当前设备/内核的适配条目时显示「不支持」。
 */
@Composable
fun LiveOcPage(
    innerPadding: PaddingValues,
    selectedKoId: String? = null,
    onOpenKoSelector: (LiveOcCatalog.Match?) -> Unit = {},
    scrollBehavior: ScrollBehavior? = null,
) {
    val listModifier = pageScrollModifier(scrollBehavior)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by AppState::liveOcState
    var match by AppState::liveOcMatch
    var selectedEntry by AppState::liveOcSelectedEntry
    val selectedEntryId = selectedKoId
    var message by AppState::liveOcMessage
    var busy by AppState::liveOcBusy
    var currentHz by AppState::liveOcCurrentHz
    // 两条实验性开关：默认关闭，持久化到 AppSettings。
    var allowKernelMismatch by remember {
        mutableStateOf(AppSettings.loadLiveOcAllowKernelMismatch(context))
    }
    var showExperimental by remember {
        mutableStateOf(AppSettings.loadLiveOcShowExperimental(context))
    }
    var developerOptionsExpanded by remember { mutableStateOf(false) }

    fun currentKernel(): String? = AppState.deviceInfo?.kernelVersion?.trim()

    fun isKernelMismatch(entry: LiveOcCatalog.Entry): Boolean {
        val current = currentKernel() ?: return false
        return entry.kernelRelease.trim() != current
    }

    fun isKernelAllowed(entry: LiveOcCatalog.Entry): Boolean =
        allowKernelMismatch || !isKernelMismatch(entry)

    fun isEntryLoaded(entry: LiveOcCatalog.Entry): Boolean =
        (state == OcState.Active && selectedEntry?.id == entry.id) ||
            (AppState.accessLevel != AccessLevel.READ_ONLY &&
                LiveOcController.isLoaded(entry.moduleName))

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

    /**
     * 失败整链回滚：rmmod → 恢复设置 → 复位 SF 1035 后门 → 重启 HWC 清缓存。
     * 依据：S-1 每步独立执行、失败不短路，全部步骤跑完后再汇总结果；
     * 中转 KO 是失败复现的唯一现场，绝不在此删除，仅在用户手动关闭时清理。
     * SF 1035 backdoor 无法用命令彻底清除，完整复位仍依赖重启设备。
     */
    fun rollbackFailedEnable(
        entry: LiveOcCatalog.Entry,
        previousValues: List<String>?,
    ): OcRecoveryReport {
        if (AppState.accessLevel == AccessLevel.READ_ONLY) {
            return OcRecoveryReport(emptyList())
        }
        return OcRecovery.rollbackFailedEnable(
            actions = object : OcRecoveryActions {
                override fun isLoaded(): Boolean = LiveOcController.isLoaded(entry.moduleName)
                override fun unload(): Result<Unit> = LiveOcController.unload(entry.moduleName)
                override fun restoreSettings(): Result<Unit> =
                    LiveOcController.restoreSettings(entry.settings, previousValues)
                override fun rollbackSourceModeSet(): Result<Unit> =
                    LiveOcController.rollbackSourceModeSet()
                override fun restartHwc(): Result<Unit> = LiveOcController.restartHwc(entry.restartHwc)
                override fun clearBaseline() = Unit
                override fun stopSelfHeal() = Unit
                override fun cleanStage() = Unit
                override fun rebootDevice(): Result<Unit> = Result.success(Unit)
            },
            restartHwc = !entry.restartHwc.isNullOrBlank(),
        )
    }

    fun refreshStatus(entry: LiveOcCatalog.Entry?) {
        if (entry == null) return
        val cachedProfile = if (entry.profile != null) {
            LiveOcProfile.loadCached(context.cacheDir, entry.profile)
        } else {
            null
        }
        val effectiveModule = cachedProfile?.effectiveModuleName(entry) ?: entry.moduleName
        val effectiveSettings = cachedProfile?.allSettings(entry) ?: entry.settings
        val effectiveTargetFps = cachedProfile?.targetFps ?: entry.targetFps
        // 只读预览模式无 root，跳过 su 探测
        if (AppState.accessLevel == AccessLevel.READ_ONLY) {
            currentHz = LiveOcController.currentRefreshHz(context)
            state = OcState.Ready
            message = "已匹配适配，可以临时启用"
            return
        }
        currentHz = LiveOcController.currentRefreshHz(context)
        val loaded = LiveOcController.isLoaded(effectiveModule)
        if (loaded) {
            // 成功配方 post 步骤（重启解锁后）：先 1035 i32 0 显式选 135 档，再一次性写入设置。
            // 仅在设置未达目标时执行；不重启 HWC，也不写入 pre 的 secure user_refresh_rate=120。
            val values = LiveOcController.readSettingsValues(effectiveSettings)
            val targetReached = effectiveSettings.isNotEmpty() &&
                effectiveSettings.indices.all { i ->
                    LiveOcController.isResidualValue(values[i], effectiveSettings[i].value)
                }
            if (!targetReached) {
                LiveOcController.selectMode0()
                LiveOcController.applySettings(effectiveSettings, repeats = 1)
            }
            state = OcState.Active
            val targetFps = effectiveTargetFps?.toFloat()
            // 用户态重启会清空内核 dmesg ring buffer，verifyLog 可能已不可见；
            // 以实时刷新率是否达到目标值作为首要判定（与 com.hm.fps 口径一致）。
            val effective = targetFps != null && currentHz != null && currentHz!! >= targetFps - 5f
            val rewritten = entry.verifyLog != null && LiveOcController.hasVerifyLog(entry.verifyLog)
            message = when {
                effective -> "模块已加载，临时超频生效中（重启手机后失效）"
                rewritten -> "模块已加载并完成模式改写，当前刷新率尚未生效，可尝试重新应用设置"
                else -> "模块已加载，等待显示层重新枚举"
            }
            return
        }
        if (LiveOcController.hasResidualSettings(effectiveSettings)) {
            LiveOcController.restoreSettings(effectiveSettings)
            message = "已清理上次残留的刷新率设置，可以临时启用"
        } else {
            message = "已匹配适配，可以临时启用"
        }
        state = OcState.Ready
    }

    fun resolveChosen(m: LiveOcCatalog.Match): LiveOcCatalog.Entry? {
        val visible = LiveOcCatalog.visibleCandidates(m, showExperimental)
        if (selectedEntryId != null) {
            visible.firstOrNull { it.id == selectedEntryId }?.let { return it }
        }
        // 已生效中的条目即使被实验性开关隐藏也保留选中，确保仍可关闭/恢复原厂。
        if (state == OcState.Active) {
            selectedEntry?.let { active ->
                m.candidates.firstOrNull { it.id == active.id }
            }?.let { return it }
        }
        return LiveOcCatalog.resolveSelection(
            m,
            selectedEntryId ?: selectedEntry?.id,
            showExperimental,
            allowKernelMismatch,
        )
    }

    fun applyCatalogMatch(m: LiveOcCatalog.Match?, refreshRuntimeStatus: Boolean) {
        match = m
        if (m == null) {
            selectedEntry = null
            state = OcState.Unsupported
            message = "暂无适配结果，可下拉检查云端更新"
            return
        }
        val chosen = resolveChosen(m)
        selectedEntry = chosen
        val visible = LiveOcCatalog.visibleCandidates(m, showExperimental)
        when {
            chosen == null -> {
                state = OcState.Unsupported
                message = when {
                    m.entry != null && visible.none { it.id == m.entry.id } ->
                        "当前内核的适配模块为实验性，开启上方「显示实验性模块」后可选择"
                    m.candidates.isNotEmpty() && visible.isEmpty() ->
                        "当前机型仅收录实验性模块，开启上方「显示实验性模块」后可选择"
                    else -> m.reason
                }
                AppState.liveOcRuntimeStatusChecked = true
            }
            !isKernelAllowed(chosen) && !isEntryLoaded(chosen) -> {
                state = OcState.Unsupported
                message = "内核版本不匹配：需要 ${chosen.kernelRelease}，当前 ${currentKernel() ?: "未知"}；可在上方开启「允许加载与本机内核版本不同的模块（实验性）」"
                AppState.liveOcRuntimeStatusChecked = true
            }
            else -> {
                if (refreshRuntimeStatus) {
                    refreshStatus(chosen)
                    if (isKernelMismatch(chosen) && allowKernelMismatch) {
                        message = "${message}\n注意：所选模块适配 ${chosen.kernelRelease}，与本机内核版本不同，可能导致未知问题。"
                    }
                    AppState.liveOcRuntimeStatusChecked = true
                } else if (state == OcState.Loading) {
                    state = OcState.Ready
                    message = "已匹配适配，可以临时启用"
                }
            }
        }
    }

    fun refreshCatalogFromCloud() {
        if (AppState.liveOcCatalogLoading || busy) return
        scope.launch {
            val result = AppState.ensureLiveOcCatalog(context, force = true)
            result.fold(
                onSuccess = { applyCatalogMatch(it, refreshRuntimeStatus = true) },
                onFailure = { error ->
                    val cached = AppState.liveOcMatch
                    if (cached != null) {
                        applyCatalogMatch(cached, refreshRuntimeStatus = false)
                        message = "云端更新失败，继续使用已缓存适配：${error.message ?: "网络错误"}"
                    } else {
                        state = OcState.Unsupported
                        message = "云端更新失败：${error.message ?: "网络错误"}"
                    }
                },
            )
        }
    }

    /** 按 profile.restore 恢复原厂：rmmod + 还原 settings 基线 + 必要时重启。 */
    fun restoreFromProfile(entry: LiveOcCatalog.Entry) {
        scope.launch {
            busy = true
            message = "正在恢复原厂（卸载模块并还原设置）…"
            val profile = LiveOcProfile.loadCached(context.cacheDir, entry.profile)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val restore = profile?.restore ?: LiveOcRestore()
                    val moduleName = profile?.effectiveModuleName(entry) ?: entry.moduleName
                    val settings = profile?.allSettings(entry) ?: entry.settings
                    val failures = mutableListOf<String>()
                    if (restore.rmmod && LiveOcController.isLoaded(moduleName)) {
                        LiveOcController.unload(moduleName).onFailure {
                            failures += "rmmod 失败：${it.message}"
                        }
                    }
                    if (restore.restoreSettings && settings.isNotEmpty()) {
                        val previous = LiveOcController.loadBaseline(context, settings)
                        LiveOcController.restoreSettings(settings).onFailure {
                            failures += "清除超频设置失败：${it.message}"
                        }
                        if (previous != null) {
                            LiveOcController.restoreSettings(settings, previous).onFailure {
                                failures += "还原设置基线失败：${it.message}"
                            }
                        }
                    }
                    LiveOcController.clearBaseline(context)
                    LiveOcSelfHealService.stop(context)
                    failures to restore.rebootRequired
                }
            }
            busy = false
            result.fold(
                onSuccess = { (failures, rebootRequired) ->
                    if (failures.isNotEmpty()) {
                        state = OcState.Error
                        message = "恢复原厂部分步骤失败：\n${failures.joinToString("\n")}\n建议立即重启设备"
                    } else if (rebootRequired) {
                        message = "已卸载模块并还原设置，正在重启设备以完全恢复原厂…"
                        val reboot = withContext(Dispatchers.IO) { LiveOcController.rebootDevice() }
                        reboot.onFailure {
                            state = OcState.Error
                            message = "已卸载模块并还原设置，但自动重启失败：${it.message ?: "未知错误"}；请手动重启设备"
                        }
                    } else {
                        state = OcState.Ready
                        message = "已恢复原厂设置（无需重启）"
                    }
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
                onFailure = {
                    state = OcState.Error
                    message = "恢复原厂失败：${it.message ?: "未知错误"}"
                },
            )
        }
    }

    fun enable(entry: LiveOcCatalog.Entry) {
        if (!isKernelAllowed(entry) && !isEntryLoaded(entry)) {
            state = OcState.Unsupported
            message = "内核版本不匹配：需要 ${entry.kernelRelease}，当前 ${currentKernel() ?: "未知"}；已阻止加载，可在上方开启「允许加载与本机内核版本不同的模块（实验性）」"
            return
        }
        scope.launch {
            busy = true
            // 持久化标记启用进行中：开屏自愈链见到即跳过，避免启用窗口内熄屏/点亮
            // 引发自愈与启用互抢同一把 HWC flock（真机级联失败的竞态根因之一）。
            LiveOcController.setEnableInProgress(context, true)
            fun stage(text: String) {
                message = text
            }
            // 成功配方 pre/post 拆分：优先档位文件 phase（v3.0 档位文件 pre 含 secure user=120），
            // 无档位文件时按 post 键（miui_refresh_rate / user_refresh_rate / is_smart_fps）兜底。
            val enableProfile = LiveOcProfile.loadCached(context.cacheDir, entry.profile)
            val preSettings = LiveOcSettingPhases.pre(entry, enableProfile)
            stage("正在准备临时超频模块…")
            var savedValues: List<String>? = null
            var stagedRemote: String? = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 先记录启用前的设置原值，失败或关闭时精确还原（不误删原厂键）。
                    savedValues = LiveOcController.readSettingsValues(entry.settings)
                    LiveOcController.saveBaseline(context, entry.settings, savedValues)
                    cleanupResidual(entry, savedValues).getOrThrow()
                    stage("正在下载并校验模块…")
                    val ko = LiveOcCatalog.downloadKo(context.cacheDir, entry).getOrThrow()
                    val remote = LiveOcController.stageKo(ko, entry.moduleName, entry.sha256).getOrThrow()
                    stagedRemote = remote
                    // 成功配方：pre 设置在 insmod 之前写入（policy 项，不切换当前刷新率）。
                    stage("正在应用启用前设置…")
                    if (preSettings.isNotEmpty()) {
                        LiveOcController.applySettings(preSettings, repeats = 1).getOrThrow()
                    }
                    stage("正在加载模块…")
                    LiveOcController.load(remote, entry.insmodParams).getOrThrow()
                    stage("正在触发显示模式切换…")
                    LiveOcController.triggerSourceModeSet().getOrThrow()
                    // 成功配方：触发完成后立即杀显示服务（中间不写设置、不等日志）。
                    if (!entry.restartHwc.isNullOrBlank()) {
                        stage("正在重启显示服务，系统界面将短暂重启；重启窗口内 App 可能退出，重开后自动刷新状态")
                        LiveOcController.restartHwc(entry.restartHwc).getOrThrow()
                    }
                }
            }
            busy = false
            LiveOcController.setEnableInProgress(context, false)
            result.fold(
                onSuccess = {
                    state = OcState.Active
                    message = "显示服务已重启，系统恢复后重新打开本应用完成刷新率设置"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
                onFailure = {
                    // 中途失败或验收不通过时整链回滚（含重启 HWC 清模式缓存），
                    // 避免留下半状态导致闪屏/黑屏；但保留中转 KO 现场与诊断信息。
                    val rollback = withContext(Dispatchers.IO) { rollbackFailedEnable(entry, savedValues) }
                    // 依据：M-3 回滚后做一次只读复核（模块、settings、DRM modes、亮度），
                    // 让 UI 状态与文案基于真实结果而非乐观假设。
                    val review = withContext(Dispatchers.IO) {
                        OcRecovery.reviewRollback(entry, savedValues)
                    }
                    val remote = stagedRemote ?: LiveOcController.stagePath(entry.moduleName)
                    // 依据：S-1/M-3 仅回滚全成功且复核通过才可置 Ready；
                    // 有任一失败时置 Error 并明确要求人工处理/重启，沿用现有 OcState 枚举。
                    state = if (rollback.allSucceeded && review.passed) OcState.Ready else OcState.Error
                    message = OcRecovery.formatEnableFailureMessage(
                        it.message,
                        rollback,
                        review,
                        remote,
                    )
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
                // 依据：S-1 unload 失败不得阻断设置恢复、停服与清场；每步独立执行并汇总。
                val report = OcRecovery.disable(
                    actions = object : OcRecoveryActions {
                        override fun isLoaded(): Boolean = LiveOcController.isLoaded(entry.moduleName)
                        override fun unload(): Result<Unit> = LiveOcController.unload(entry.moduleName)
                        override fun restoreSettings(): Result<Unit> =
                            runCatching {
                                val previousValues = LiveOcController.loadBaseline(context, entry.settings)
                                // 无条件先删除全部超频键，再按启用前基线写回非空值；
                                // 没有基线时保持全部删除，绝不能把当前 135/0 当作「原值」写回。
                                LiveOcController.restoreSettings(entry.settings).getOrThrow()
                                if (previousValues != null) {
                                    LiveOcController.restoreSettings(entry.settings, previousValues).getOrThrow()
                                }
                            }
                        override fun rollbackSourceModeSet(): Result<Unit> = Result.success(Unit)
                        override fun restartHwc(): Result<Unit> = Result.success(Unit)
                        override fun clearBaseline() = LiveOcController.clearBaseline(context)
                        override fun stopSelfHeal() = LiveOcSelfHealService.stop(context)
                        // 仅在用户手动关闭时清理中转 KO，失败路径保留现场。
                        override fun cleanStage() =
                            LiveOcController.cleanStage(LiveOcController.stagePath(entry.moduleName))
                        override fun rebootDevice(): Result<Unit> = LiveOcController.rebootDevice()
                    },
                    reboot = true,
                )
                if (report.allSucceeded) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException(
                        "以下关闭步骤失败：\n${report.formatFailures()}\n设备可能仍处于超频残留状态，建议重启设备",
                    ))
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

    // 页面进入只消费首次检测或本地缓存，不再主动访问云端。
    LaunchedEffect(Unit) {
        if (!AppState.liveOcCatalogChecked) {
            AppState.restoreLiveOcCatalogCache(context)
        }
    }

    // 适配清单、选中版本或两条实验性开关变化后，重新解析选中条目并判定是否可启用。
    // 同一内核可存在多个 KO 版本（如 v3.1 推荐 / v3.0 对照），不会因选中非默认条目而误报「不支持」。
    LaunchedEffect(match, selectedEntryId, allowKernelMismatch, showExperimental) {
        if (match == null && !AppState.liveOcCatalogChecked) return@LaunchedEffect
        applyCatalogMatch(match, refreshRuntimeStatus = true)
    }

    val entry = selectedEntry
    val active = state == OcState.Active && entry != null
    val kernelRelease = AppState.deviceInfo?.kernelVersion
    val readOnly = AppState.accessLevel == AccessLevel.READ_ONLY
    val kernelMismatch = entry != null && isKernelMismatch(entry)
    val kernelAllowed = entry != null && isKernelAllowed(entry)
    val (rawSupportState, rawSupportSummary) = LiveOcSupportState(
        state,
        match,
        entry,
        unsupportedSummary = if (state == OcState.Unsupported) message else null,
    )
    val supportState = rawSupportState
    val supportSummary = if (kernelMismatch && kernelAllowed &&
        rawSupportState == LiveOcSupportState.Supported
    ) {
        "$rawSupportSummary（内核版本不同，实验性放行）"
    } else {
        rawSupportSummary
    }

    PullToRefresh(
        isRefreshing = AppState.liveOcCatalogLoading,
        onRefresh = { refreshCatalogFromCloud() },
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = innerPadding.calculateTopPadding()),
    ) {
        LazyColumn(
            modifier = listModifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding(),
                bottom = innerPadding.calculateBottomPadding(),
            ),
        ) {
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
                    GlassTextCard(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                        BasicComponent(
                            title = "正在检查适配",
                            summary = "正在读取设备与内核信息并比对适配清单。",
                        )
                    }
                }
            } else {
                item(key = "oc_state") {
                    GlassTextCard(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                        BasicComponent(
                            title = "当前刷新率",
                            summary = currentHz?.let { LiveOcController.formatHz(it) } ?: "读取中…",
                        )
                        BasicComponent(
                            title = "状态",
                            summary = message,
                            // 依据：S-1/M-3 回滚或复核失败时用醒目错误色提示需人工处理/重启。
                            summaryColor = if (state == OcState.Error) {
                                BasicComponentDefaults.summaryColor(
                                    color = MiuixTheme.colorScheme.error,
                                    disabledColor = MiuixTheme.colorScheme.error,
                                )
                            } else {
                                BasicComponentDefaults.summaryColor(
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    disabledColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            },
                        )
                    }
                }
            }

            item(key = "oc_experimental_switches") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ArrowPreference(
                        title = "开发者选项",
                        summary = "实验性功能开关，仅在必要时启用",
                        modifier = Modifier.semantics {
                            stateDescription = if (developerOptionsExpanded) "已展开" else "已收起"
                        },
                        onClick = { developerOptionsExpanded = !developerOptionsExpanded },
                    )
                    if (developerOptionsExpanded) {
                        SwitchPreference(
                            title = "允许加载与本机内核版本不同的模块（实验性）",
                            summary = "可能导致未知问题，仅在必要时启用",
                            checked = allowKernelMismatch,
                            onCheckedChange = { enabled ->
                                allowKernelMismatch = enabled
                                AppSettings.saveLiveOcAllowKernelMismatch(context, enabled)
                            },
                        )
                        SwitchPreference(
                            title = "显示实验性模块",
                            summary = "开启后在选择菜单显示当前机型的实验性模块，仅在必要时启用",
                            checked = showExperimental,
                            onCheckedChange = { enabled ->
                                showExperimental = enabled
                                AppSettings.saveLiveOcShowExperimental(context, enabled)
                            },
                        )
                    }
                }
            }

            if (entry != null) {
                item(key = "oc_actions") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        val deprecated = entry.status.equals("deprecated", ignoreCase = true)
                        if (deprecated && !active) {
                            GlassTextCard(modifier = Modifier.padding(bottom = 10.dp)) {
                                Text(
                                    text = "此版本已弃用，仅作对照/回退参考；在 App 运行时启用会导致显示异常，不可启用。",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                        }
                        if (!active) {
                            GlassTextCard(modifier = Modifier.padding(bottom = 10.dp)) {
                                BasicComponent(
                                    title = "启用提示",
                                    summary = "启用会加载内核模块并重启显示服务，系统界面将短暂重启且需重启才完全生效；模块常驻直到卸载，恢复原厂需点「恢复原厂」卸载模块并重启。重启完成后请解锁并重新打开本应用、回到本页，以完成刷新率设置。",
                                )
                            }
                        }
                        GlassPrimaryButton(
                            text = when {
                                busy -> "处理中…"
                                active && entry.profile != null -> "恢复原厂（卸载模块并重启）"
                                active -> "关闭临时超频"
                                deprecated -> "此版本不可启用"
                                !kernelAllowed -> "内核版本不匹配，不可启用"
                                else -> "启用临时超频"
                            },
                            onClick = {
                                when {
                                    active && entry.profile != null -> restoreFromProfile(entry)
                                    active -> disable(entry)
                                    else -> enable(entry)
                                }
                            },
                            enabled = !busy && !readOnly && (active || (!deprecated && kernelAllowed)),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            text = "选择 KO 版本",
                            onClick = { onOpenKoSelector(match) },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                item(key = "oc_unsupported") {
                    GlassTextCard(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                        BasicComponent(title = "当前设备不支持临时屏幕超频")
                        if (!kernelRelease.isNullOrBlank()) {
                            BasicComponent(title = "当前内核", summary = kernelRelease)
                        }
                        if (readOnly) {
                            BasicComponent(
                                title = "只读预览模式",
                                summary = "未检测到 Root 权限，无法加载内核模块",
                                summaryColor = BasicComponentDefaults.summaryColor(
                                    color = MiuixTheme.colorScheme.error,
                                    disabledColor = MiuixTheme.colorScheme.error,
                                ),
                            )
                        }
                        BasicComponent(
                            title = "原因",
                            summary = if (state == OcState.Unsupported) {
                                message
                            } else {
                                match?.reason ?: message
                            },
                            summaryColor = BasicComponentDefaults.summaryColor(
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                disabledColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            ),
                        )
                    }
                }
            }
        }

    }
}
