package com.firefly.opendtbo

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import com.firefly.opendtbo.device.DeviceInfoCollector
import com.firefly.opendtbo.device.LiveOcCatalog
import com.firefly.opendtbo.device.LiveOcController
import com.firefly.opendtbo.device.LiveOcFlowLogParser
import com.firefly.opendtbo.device.LiveOcFlowRunner
import com.firefly.opendtbo.device.LiveOcFlowScript
import com.firefly.opendtbo.device.LiveOcProfile
import com.firefly.opendtbo.device.LiveOcRestore
import com.firefly.opendtbo.device.FlowProgress
import com.firefly.opendtbo.device.FlowTerminalStatus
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
    var diagnosticDump by remember { mutableStateOf<String?>(null) }
    var selfHealPermissionDenied by remember { mutableStateOf(false) }
    // 档位描述文件流程状态：进程被杀后重开 App 从 Prefs + 日志断点续读。
    var flowState by remember { mutableStateOf<LiveOcFlowRunner.State?>(null) }
    var flowProgress by remember { mutableStateOf(FlowProgress()) }
    var flowLog by remember { mutableStateOf("") }
    var flowRunning by remember { mutableStateOf(false) }
    var flowProfile by remember { mutableStateOf<LiveOcProfile?>(null) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var showRebootConfirm by remember { mutableStateOf(false) }
    val requestNotificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        // 依据：M-1 权限拒绝时不阻断启用，但必须让用户知情；授予后模块在驻留时补启自愈服务。
        if (granted) {
            selectedEntry?.takeIf { LiveOcController.isLoaded(it.moduleName) }
                ?.let { LiveOcSelfHealService.start(context, it) }
        } else {
            selfHealPermissionDenied = true
            message = "${LiveOcController.SELF_HEAL_PERMISSION_WARNING}（可授予通知权限后重新启用以恢复自愈）"
        }
    }

    /** 依据：M-1 通知权限被拒时仍继续启用，但确认弹窗与进行中消息如实提示自愈缺席。 */
    fun selfHealPermissionGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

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
        if (entry.profile != null && flowRunning) {
            message = "档位描述文件流程进行中，请查看上方进度与日志…"
            return
        }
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
            // 用户态重启后 MIUI 可能重置刷新率设置，模块仍在时自动补齐，不重启 HWC。
            val values = LiveOcController.readSettingsValues(effectiveSettings)
            val targetReached = effectiveSettings.isNotEmpty() &&
                effectiveSettings.indices.all { i ->
                    LiveOcController.isResidualValue(values[i], effectiveSettings[i].value)
                }
            if (!targetReached) {
                LiveOcController.applySettings(effectiveSettings)
            }
            state = OcState.Active
            val targetFps = effectiveTargetFps?.toFloat()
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
        if (LiveOcController.hasResidualSettings(effectiveSettings)) {
            LiveOcController.restoreSettings(effectiveSettings)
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

    /** 档位描述文件流程终态落到页面状态：成功置 Active，失败/中止置 Error 并给出建议。 */
    fun applyFlowTerminal(progress: FlowProgress) {
        flowRunning = false
        when (progress.terminal) {
            FlowTerminalStatus.SUCCESS -> {
                state = OcState.Active
                message = "档位描述文件流程已通过验收，临时超频生效（重启手机后失效）"
                currentHz = LiveOcController.currentRefreshHz(context)
            }
            FlowTerminalStatus.FAILED, FlowTerminalStatus.ABORTED -> {
                state = OcState.Error
                val reason = progress.abortReason ?: progress.terminalReason ?: "未知原因"
                val kind = if (progress.terminal == FlowTerminalStatus.ABORTED) "已硬中止" else "失败"
                message = "档位描述文件流程$kind：$reason\n" +
                    "建议：先在系统设置切回 120Hz，再点击「恢复原厂」卸载模块并还原设置，然后按提示重启设备。"
            }
            null -> Unit
        }
    }

    /** 带 profile 的条目启用：下载校验 profile → 准备 KO/基线 → 生成并后台启动 root 脚本。 */
    fun startProfileFlow(entry: LiveOcCatalog.Entry, profileRef: LiveOcCatalog.ProfileRef) {
        scope.launch {
            busy = true
            message = "正在下载并校验档位描述文件…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val profile = LiveOcProfile.load(context.cacheDir, profileRef).getOrThrow()
                    val moduleName = profile.effectiveModuleName(entry)
                    val settings = profile.allSettings(entry)
                    // 结束自愈服务，避免与描述文件流程中的 HWC 重启互相干扰。
                    LiveOcSelfHealService.stop(context)
                    if (LiveOcController.isLoaded(moduleName)) {
                        LiveOcController.unload(moduleName).getOrThrow()
                    }
                    if (settings.isNotEmpty() && LiveOcController.hasResidualSettings(settings)) {
                        LiveOcController.restoreSettings(settings)
                    }
                    // 先记录启用前设置基线，恢复原厂时据此还原。
                    val baseline = LiveOcController.readSettingsValues(settings)
                    LiveOcController.saveBaseline(context, settings, baseline)
                    val ko = LiveOcCatalog.downloadKo(context.cacheDir, entry).getOrThrow()
                    val remote = LiveOcController.stageKo(ko, moduleName, entry.sha256).getOrThrow()
                    // 分段执行：kill HWC 会触发用户态软重启并杀死 root 侧脚本（含本 App 进程），
                    // 单脚本跨软重启的顺序执行假设不成立。含 killProcess 的 profile 拆成
                    // pre（到 kill 为止）+ post（软重启完成后由 App 检测并启动）两段脚本。
                    val hasKill = profile.steps.any { it.op == "killProcess" }
                    val script = if (hasKill) {
                        LiveOcFlowScript.generate(entry, profile, remote, LiveOcFlowScript.SEGMENT_PRE)
                    } else {
                        LiveOcFlowScript.generate(entry, profile, remote)
                    }
                    LiveOcFlowRunner.stageScript(context, script).getOrThrow()
                    val prePids = if (hasKill) LiveOcFlowRunner.snapshotWatchPids() else ""
                    val savedState = LiveOcFlowRunner.State(
                        active = true,
                        entryId = entry.id,
                        profileId = profile.id,
                        title = profile.displayTitle(entry),
                        totalSteps = profile.steps.size,
                        startedAt = System.currentTimeMillis(),
                        moduleName = moduleName,
                        phase = if (hasKill) LiveOcFlowScript.SEGMENT_PRE else LiveOcFlowScript.SEGMENT_FULL,
                        prePids = prePids,
                    )
                    // 先持久化「流程进行中」再启动脚本：启动瞬间 App 被杀也能续读日志。
                    LiveOcFlowRunner.saveState(context, savedState)
                    val launch = LiveOcFlowRunner.launchDetached()
                    if (launch.isFailure) {
                        LiveOcFlowRunner.saveState(context, savedState.copy(active = false))
                        throw launch.exceptionOrNull() ?: IllegalStateException("启动流程脚本失败")
                    }
                    savedState to profile
                }
            }
            busy = false
            result.fold(
                onSuccess = { (savedState, loadedProfile) ->
                    flowState = savedState
                    flowProfile = loadedProfile
                    flowProgress = FlowProgress(totalSteps = savedState.totalSteps)
                    flowLog = ""
                    flowRunning = true
                    state = OcState.Ready
                    message = "档位描述文件流程已启动，正在执行…"
                },
                onFailure = { error ->
                    flowRunning = false
                    state = OcState.Ready
                    message = "启动档位描述文件流程失败：${error.message ?: "未知错误"}"
                },
            )
        }
    }

    /**
     * pre 段完成且用户态软重启已发生时，启动 post 段脚本（追加日志、不清 stayon）。
     * 重启未完成时不做任何事，由轮询循环在重启完成后调用本函数。
     */
    fun maybeLaunchPost(state: LiveOcFlowRunner.State) {
        if (state.postLaunched || state.phase != LiveOcFlowRunner.PHASE_PRE_DONE) return
        if (!LiveOcFlowRunner.userSpaceRestarted(state.prePids)) return
        scope.launch {
            val entry = match?.entry ?: return@launch
            val profile = LiveOcProfile.loadCached(context.cacheDir, entry.profile) ?: flowProfile
            if (profile == null) {
                message = "无法继续流程：档位描述文件缓存丢失，请点「恢复原厂」后重试"
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val remote = LiveOcController.stagePath(profile.effectiveModuleName(entry))
                    val script = LiveOcFlowScript.generate(entry, profile, remote, LiveOcFlowScript.SEGMENT_POST)
                    LiveOcFlowRunner.stageScript(context, script).getOrThrow()
                    val advanced = state.copy(phase = LiveOcFlowScript.SEGMENT_POST, postLaunched = true)
                    LiveOcFlowRunner.saveState(context, advanced)
                    flowState = advanced
                    val launch = LiveOcFlowRunner.launchDetached(appendLog = true)
                    if (launch.isFailure) {
                        val rolled = advanced.copy(phase = LiveOcFlowRunner.PHASE_PRE_DONE, postLaunched = false)
                        LiveOcFlowRunner.saveState(context, rolled)
                        flowState = rolled
                        throw launch.exceptionOrNull() ?: IllegalStateException("启动 post 段脚本失败")
                    }
                    android.util.Log.d("OpenDtbo", "post 段脚本已启动")
                }
            }
            result.onFailure { message = "启动 post 段流程失败：${it.message ?: "未知错误"}" }
        }
    }

    /** 流程失败/中止/脚本死亡时兜底清理 stayon（脚本死亡时其自身收尾清理不会执行）。 */
    fun cleanupStayOn() {
        scope.launch {
            withContext(Dispatchers.IO) {
                DeviceInfoCollector.su("svc", "power", "stayon", "false")
                DeviceInfoCollector.su("settings", "delete", "global", "stay_on_while_plugged_in")
            }
        }
    }

    /** 按 profile.restore 恢复原厂：rmmod + 还原 settings 基线 + 必要时重启。 */
    fun restoreFromProfile(entry: LiveOcCatalog.Entry) {
        scope.launch {
            busy = true
            message = "正在恢复原厂（卸载模块并还原设置）…"
            val profile = LiveOcProfile.loadCached(context.cacheDir, entry.profile) ?: flowProfile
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
                    LiveOcFlowRunner.clearState(context)
                    failures to restore.rebootRequired
                }
            }
            busy = false
            result.fold(
                onSuccess = { (failures, rebootRequired) ->
                    flowRunning = false
                    flowState = null
                    flowProgress = FlowProgress()
                    flowLog = ""
                    flowProfile = null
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

    fun rebootNow() {
        scope.launch {
            busy = true
            message = "正在重启设备…"
            val result = withContext(Dispatchers.IO) { LiveOcController.rebootDevice() }
            busy = false
            result.onFailure {
                state = OcState.Error
                message = "重启失败：${it.message ?: "未知错误"}，请手动重启设备"
            }
        }
    }

    fun enable(entry: LiveOcCatalog.Entry) {
        val profileRef = entry.profile
        if (profileRef != null) {
            startProfileFlow(entry, profileRef)
            return
        }
        scope.launch {
            busy = true
            val permissionOk = selfHealPermissionGranted()
            selfHealPermissionDenied = !permissionOk
            /** 依据：M-1 权限被拒时每个进行中阶段都如实提示自愈服务未启动。 */
            fun stage(text: String) {
                message = text + if (permissionOk) "" else "\n${LiveOcController.SELF_HEAL_PERMISSION_WARNING}"
            }
            stage("正在准备临时超频模块…")
            var savedValues: List<String>? = null
            var stagedRemote: String? = null
            val verifyNotes = mutableListOf<String>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 先记录启用前的设置原值，失败或关闭时精确还原（不误删原厂键）。
                    savedValues = LiveOcController.readSettingsValues(entry.settings)
                    LiveOcController.saveBaseline(context, entry.settings, savedValues)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission.POST_NOTIFICATIONS,
                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        // ActivityResult.launch 必须在主线程调用；此处处于 IO 协程，需 post 回主线程。
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            requestNotificationPermissionLauncher.launch(
                                android.Manifest.permission.POST_NOTIFICATIONS,
                            )
                        }
                    }
                    cleanupResidual(entry, savedValues).getOrThrow()
                    val baselineErrors = LiveOcController.failedModeErrorCount()
                    stage("正在下载并校验模块…")
                    val ko = LiveOcCatalog.downloadKo(context.cacheDir, entry).getOrThrow()
                    val remote = LiveOcController.stageKo(ko, entry.moduleName, entry.sha256).getOrThrow()
                    stagedRemote = remote
                    stage("正在加载模块…")
                    LiveOcController.load(remote, entry.insmodParams).getOrThrow()
                    // 依据：insmod 成功后不立即 cleanStage，失败路径必须保留现场文件供手动复现。
                    // 必须在重启 HWC（触发用户态重启、可能杀死 App 进程）之前启动前台服务：
                    // 用户态重启后由服务中的 ACTION_SCREEN_ON 接收器恢复 DisplayModeRecord 缓存。
                    if (permissionOk) {
                        // 依据：M-1 权限被拒时不阻断启用，但已通过弹窗/进行中消息明确告知自愈缺席。
                        LiveOcSelfHealService.start(context, entry)
                    }
                    stage("正在触发显示模式切换…")
                    LiveOcController.triggerSourceModeSet().getOrThrow()
                    if (!entry.verifyLog.isNullOrBlank()) {
                        stage("正在等待显示模式改写完成…")
                        // 依据：用户态重启会清空 dmesg，verifyLog 不可见仅是软证据，不据此判失败。
                        if (!LiveOcController.waitForVerifyLog(entry.verifyLog)) {
                            verifyNotes += "内核改写日志 ${entry.verifyLog} 在 6s 内不可见（dmesg 可能已被清空，仅作告警，由四项验收兜底）"
                            // 真机定论：息屏/Dozing 态 1035 不足以触发改写，Awake 态追加背光变化并重试 1035。
                            LiveOcController.triggerBacklightFallback(entry.verifyLog)?.let { verifyNotes += it }
                        }
                    }
                    // 改写前下发 135 会触发 find_mode 风暴，延后到 verifyLog 之后
                    // （对齐已验证的手动序列：insmod → trigger → verify → settings → restartHwc）。
                    if (entry.settings.isNotEmpty()) {
                        stage("正在应用刷新率设置…")
                        LiveOcController.applySettings(entry.settings).getOrThrow()
                    }
                    // 改写完成后重启 HWC，使其重新枚举含目标 vid 的 DRM 模式列表。
                    // 用户态重启可能杀死 App 进程，等待与补写设置放在独立 root shell 内。
                    if (!entry.restartHwc.isNullOrBlank()) {
                        // 进入 HWC 重启前刷新自愈冷却，避免与 enable() 并发双杀 HWC。
                        LiveOcController.armSelfHealCooldown()
                        stage("正在重启显示服务，系统界面将短暂重启…")
                        LiveOcController.restartHwcAndReapply(entry).getOrThrow()
                    }
                    delay(1500)
                    val diagnostic = LiveOcController.diagnoseVerification(entry, baselineErrors, verifyNotes)
                    require(diagnostic.passed) { diagnostic.formatReport() }
                    // 依据：仅在整链四项验收全部通过后才删除现场中转 KO。
                    LiveOcController.cleanStage(remote)
                    stagedRemote = null
                }
            }
            busy = false
            result.fold(
                onSuccess = {
                    state = OcState.Active
                    diagnosticDump = null
                    message = "临时超频已启用，重启手机后自动失效" +
                        if (permissionOk) "" else "\n${LiveOcController.SELF_HEAL_PERMISSION_WARNING}"
                    currentHz = LiveOcController.currentRefreshHz(context)
                },
                onFailure = {
                    // 中途失败或验收不通过时整链回滚（含重启 HWC 清模式缓存），
                    // 避免留下半状态导致闪屏/黑屏；但保留中转 KO 现场与诊断信息。
                    LiveOcSelfHealService.stop(context)
                    val rollback = withContext(Dispatchers.IO) { rollbackFailedEnable(entry, savedValues) }
                    // 依据：M-3 回滚后做一次只读复核（模块、settings、DRM modes、亮度），
                    // 让 UI 状态与文案基于真实结果而非乐观假设。
                    val review = withContext(Dispatchers.IO) {
                        OcRecovery.reviewRollback(entry, savedValues)
                    }
                    val remote = stagedRemote ?: LiveOcController.stagePath(entry.moduleName)
                    // 依据：一键诊断汇总内核/root/lsmod/dmesg/现场文件/settings，供用户复制反馈。
                    val dump = LiveOcController.buildDiagnosticDump(entry, remote)
                    diagnosticDump = dump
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
                    diagnosticDump = null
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

    // 进程被杀/用户态重启后重开 App：从 Prefs 恢复「流程进行中」并立刻续读日志。
    LaunchedEffect(Unit) {
        val saved = withContext(Dispatchers.IO) { LiveOcFlowRunner.loadState(context) }
        if (saved != null) {
            flowState = saved
            flowProgress = FlowProgress(totalSteps = saved.totalSteps)
            val log = withContext(Dispatchers.IO) { LiveOcFlowRunner.readLog() }
            val progress = LiveOcFlowLogParser.parse(log, saved.totalSteps)
            flowLog = log
            flowProgress = progress
            if (progress.terminal != null) {
                flowRunning = false
                if (saved.active) {
                    LiveOcFlowRunner.saveState(context, saved.copy(active = false))
                }
                applyFlowTerminal(progress)
            } else if (saved.active) {
                flowRunning = true
                // App 可能死于 pre_done 等待窗口：日志已有 PRE_DONE 但 phase 还停在 pre，重新推导。
                var effective = saved
                if (saved.phase == LiveOcFlowScript.SEGMENT_PRE && progress.preDone) {
                    effective = saved.copy(phase = LiveOcFlowRunner.PHASE_PRE_DONE)
                    flowState = effective
                    LiveOcFlowRunner.saveState(context, effective)
                }
                if (effective.phase == LiveOcFlowRunner.PHASE_PRE_DONE && !effective.postLaunched) {
                    maybeLaunchPost(effective)
                }
            }
        }
    }

    // 流程进行中轮询 root 侧日志，实时展示步骤/解锁提示/验收结果；终态写回 Prefs。
    LaunchedEffect(flowRunning, flowState?.startedAt) {
        if (!flowRunning) return@LaunchedEffect
        val saved = flowState ?: return@LaunchedEffect
        while (true) {
            val log = withContext(Dispatchers.IO) { LiveOcFlowRunner.readLog() }
            val progress = LiveOcFlowLogParser.parse(log, saved.totalSteps)
            flowLog = log
            flowProgress = progress
            if (progress.terminal != null) {
                LiveOcFlowRunner.saveState(context, saved.copy(active = false))
                if (progress.terminal != FlowTerminalStatus.SUCCESS) cleanupStayOn()
                applyFlowTerminal(progress)
                break
            }
            // 阶段推进：pre 段完成(PRE_DONE) → 检测用户态软重启完成 → 启动 post 段脚本。
            var current = flowState ?: break
            if (current.phase == LiveOcFlowScript.SEGMENT_PRE && progress.preDone) {
                current = current.copy(phase = LiveOcFlowRunner.PHASE_PRE_DONE)
                flowState = current
                LiveOcFlowRunner.saveState(context, current)
            }
            if (current.phase == LiveOcFlowRunner.PHASE_PRE_DONE && !current.postLaunched) {
                maybeLaunchPost(current)
            }
            // 脚本死亡检测：pre_done 等待窗口脚本退出属设计；其余阶段「无终态 + 进程消失」＝死亡。
            if (current.phase != LiveOcFlowRunner.PHASE_PRE_DONE && log.isNotEmpty()) {
                val alive = withContext(Dispatchers.IO) { LiveOcFlowRunner.isScriptAlive() }
                if (!alive) {
                    LiveOcFlowRunner.saveState(context, current.copy(active = false))
                    cleanupStayOn()
                    flowRunning = false
                    applyFlowTerminal(
                        progress.copy(
                            terminal = FlowTerminalStatus.FAILED,
                            terminalReason = "流程脚本进程异常退出（phase=${current.phase}），后续步骤未执行",
                        ),
                    )
                    break
                }
            }
            delay(1000)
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
        if (flowState != null &&
            (flowState!!.active || flowRunning || flowState!!.entryId == entry?.id)
        ) {
            item(key = "oc_flow") {
                val fs = flowState
                if (fs != null) {
                    LiveOcFlowSection(
                        flowState = fs,
                        progress = flowProgress,
                        log = flowLog,
                        running = flowRunning,
                        onRestore = if (!readOnly && !busy && !flowRunning && entry != null) {
                            { showRestoreConfirm = true }
                        } else {
                            null
                        },
                        onReboot = if (!readOnly && !busy) {
                            { showRebootConfirm = true }
                        } else {
                            null
                        },
                    )
                }
            }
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
                        // 依据：B-0 对照 2 已证伪关 AOD 止血（2026-12-27）；不改动用户 AOD 设置，仅客观提示已知黑屏风险。
                        Text(
                            text = LiveOcController.BLACK_SCREEN_RISK_NOTICE,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        Text(
                            text = message,
                            style = MiuixTheme.textStyles.body2,
                            // 依据：S-1/M-3 回滚或复核失败时用醒目错误色提示需人工处理/重启。
                            color = if (state == OcState.Error) {
                                MiuixTheme.colorScheme.error
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                        // 依据：启用失败后提供一键复制入口，Miuix 现有组件，不引入 material。
                        if (diagnosticDump != null) {
                            TextButton(
                                text = "复制诊断信息",
                                onClick = {
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    clipboard?.setPrimaryClip(
                                        ClipData.newPlainText("Open_dtbo 诊断信息", diagnosticDump),
                                    )
                                },
                                enabled = !busy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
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
                    BasicComponent(
                        title = "启用流程",
                        summary = entry.profile?.let {
                            "档位描述文件驱动（${it.path.substringAfterLast('/')}）"
                        } ?: "内置旧流程",
                    )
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
                    // 依据：B-0 对照 2 已证伪关 AOD 止血（2026-12-27）；无论 AOD 开关均提示已知熄屏/唤醒黑屏风险。
                    Text(
                        text = LiveOcController.BLACK_SCREEN_RISK_NOTICE,
                        style = MiuixTheme.textStyles.body2,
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
                    val flowActiveForEntry =
                        flowRunning || (flowState?.active == true && flowProgress.terminal == null)
                    Button(
                        onClick = {
                            when {
                                active && entry.profile != null -> showRestoreConfirm = true
                                active -> disable(entry)
                                else -> showConfirm = true
                            }
                        },
                        enabled = !busy && !readOnly && !flowActiveForEntry && (active || !deprecated),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = when {
                                busy -> "处理中…"
                                flowActiveForEntry -> "流程执行中…"
                                active && entry.profile != null -> "恢复原厂（卸载模块并重启）"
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
            summary = "将从适配仓库下载并校验 ${entry.koFileName}，通过 root 临时加载并调整刷新率设置，随后触发一次系统界面重启（约 30 秒）。不写入分区、不安装 KSU 模块，重启手机后自动失效；关闭时会恢复原刷新率并重启手机。内核模块属于系统级操作，存在显示异常风险，请确认继续。\n" +
                LiveOcController.BLACK_SCREEN_RISK_NOTICE +
                if (entry.profile != null) {
                    "\n该条目带档位描述文件：将按描述文件步骤执行（会重启显示服务，App 可能被系统重启），过程中请解锁屏幕并保持亮屏。"
                } else {
                    ""
                } +
                if (entry.status == "experimental") {
                    "\n该版本为实验性（未真机验证）：启用前请确认风险；实验性配置的熄屏/唤醒路径已知可能出现黑屏，需重启恢复。"
                } else {
                    ""
                } +
                // 依据：M-1 权限被拒时先让用户知情，但不阻断启用（自愈仅是恢复辅助）。
                if (selfHealPermissionDenied) "\n${LiveOcController.SELF_HEAL_PERMISSION_WARNING}" else "",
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

    if (showRestoreConfirm && entry != null) {
        WindowDialog(
            show = true,
            title = "恢复原厂",
            summary = "将按档位描述文件的 restore 配置执行：卸载内核模块（rmmod）、删除并还原刷新率 settings 基线。" +
                "恢复完成后必须重启设备才能完全恢复原厂（若描述文件要求，将立即重启；否则请手动重启）。" +
                "重启会中断当前操作，请确认继续。",
            onDismissRequest = { showRestoreConfirm = false },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    text = "取消",
                    onClick = { showRestoreConfirm = false },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = "恢复并重启",
                    onClick = {
                        showRestoreConfirm = false
                        restoreFromProfile(entry)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }

    if (showRebootConfirm) {
        WindowDialog(
            show = true,
            title = "重启设备",
            summary = "重启将中断当前操作并清除临时超频状态（内核模块与显示模式改写仅在本次开机内有效）。请确认继续。",
            onDismissRequest = { showRebootConfirm = false },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    text = "取消",
                    onClick = { showRebootConfirm = false },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = "重启",
                    onClick = {
                        showRebootConfirm = false
                        rebootNow()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
