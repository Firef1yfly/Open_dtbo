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
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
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
import com.firefly.opendtbo.device.LiveOcProfile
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
    val requestNotificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        // 依据：M-1 权限拒绝时不阻断启用，但必须让用户知情；授予后模块在驻留时补启自愈服务。
        if (granted) {
            selectedEntry?.takeIf { LiveOcController.isLoaded(it.moduleName) }
                ?.let { LiveOcSelfHealService.start(context, it) }
        } else {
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

    fun loadCatalog() {
        scope.launch {
            state = OcState.Loading
            message = "正在检查适配…"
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
        scope.launch {
            busy = true
            // 持久化标记启用进行中：开屏自愈链见到即跳过，避免启用窗口内熄屏/点亮
            // 引发自愈与启用互抢同一把 HWC flock（真机级联失败的竞态根因之一）。
            LiveOcController.setEnableInProgress(context, true)
            val permissionOk = selfHealPermissionGranted()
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
                    // 先刷自愈冷却再启动服务：否则启用窗口内若发生熄屏/点亮，自愈链（1.5s 延迟后
                    // 查冷却）与 enable 自己的 restartHwcAndReapply 抢同一把 HWC flock，
                    // 锁忙跳过杀 HWC → DRM 模式未重枚举 → 验收失败（2026-12-27 真机实测）。
                    LiveOcController.armSelfHealCooldown(context = context)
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
                        stage("正在重启显示服务，系统界面将短暂重启；重启窗口内 App 可能退出，重开后自动刷新状态")
                        LiveOcController.restartHwcAndReapply(entry).getOrThrow()
                    }
                    // 裁冗余：root 脚本内部杀 HWC 后已 sleep 8s 等显示栈重枚举，
                    // App 侧不再补 delay；验收直接读实时状态。
                    val diagnostic = LiveOcController.diagnoseVerification(entry, baselineErrors, verifyNotes)
                    require(diagnostic.passed) { diagnostic.formatReport() }
                    // 依据：仅在整链四项验收全部通过后才删除现场中转 KO。
                    LiveOcController.cleanStage(remote)
                    stagedRemote = null
                }
            }
            busy = false
            LiveOcController.setEnableInProgress(context, false)
            result.fold(
                onSuccess = {
                    state = OcState.Active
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

    LaunchedEffect(Unit) { loadCatalog() }

    // 二级页选中版本后回传：按内核 release 精确匹配判定是否支持，而非按条目 ID。
    // 同一内核可存在多个 KO 版本（如 v3.1 推荐 / v3.0 对照），不应因选中非默认条目而误报「不支持」。
    LaunchedEffect(match, selectedEntryId) {
        val m = match ?: return@LaunchedEffect
        val chosen = m.candidates.firstOrNull { it.id == selectedEntryId } ?: m.entry
        selectedEntry = chosen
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
                    BasicComponent(
                        title = "正在检查适配",
                        summary = "正在读取设备与内核信息并比对适配清单。",
                    )
                }
            }
        } else {
            item(key = "oc_state") {
                Card(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(),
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

        if (entry != null) {
            item(key = "oc_actions") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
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
                        onClick = {
                            when {
                                active && entry.profile != null -> restoreFromProfile(entry)
                                active -> disable(entry)
                                else -> enable(entry)
                            }
                        },
                        enabled = !busy && !readOnly && (active || !deprecated),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = when {
                                busy -> "处理中…"
                                active && entry.profile != null -> "恢复原厂（卸载模块并重启）"
                                active -> "关闭临时超频"
                                deprecated -> "此版本不可启用"
                                else -> "启用临时超频"
                            }
                        )
                    }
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
                Card(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(),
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
                        summary = match?.reason ?: message,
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
