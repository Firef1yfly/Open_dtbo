package com.firefly.opendtbo.device

import java.io.File

/**
 * 临时超频失败回滚 / 关闭 / 只读复核的纯逻辑层。
 * 依据：S-1/M-3 要求每步独立执行、失败不短路，并把真实复核结果反馈给 UI，
 * 此处不依赖 Compose 与 Android Context，便于离线单测注入每步成败。
 */

/** 回滚与关闭流程的可观测步骤名。 */
internal enum class OcRecoveryStep(val label: String) {
    UNLOAD_MODULE("卸载内核模块（rmmod）"),
    RESTORE_SETTINGS("恢复刷新率设置"),
    RESET_SOURCE_MODE("复位显示模式后门（1035）"),
    RESTART_HWC("重启显示合成服务"),
    CLEAR_BASELINE("清除本地基线"),
    STOP_SELF_HEAL("停止自愈服务"),
    CLEAN_STAGE("清理中转 KO"),
    REBOOT_DEVICE("重启设备"),
}

internal data class OcRecoveryStepResult(
    val step: OcRecoveryStep,
    val succeeded: Boolean,
    val reason: String? = null,
)

internal data class OcRecoveryReport(val steps: List<OcRecoveryStepResult>) {
    val allSucceeded: Boolean get() = steps.all { it.succeeded }
    val failures: List<OcRecoveryStepResult> get() = steps.filterNot { it.succeeded }

    /** 汇总失败步骤与原因，供 UI 如实展示。 */
    fun formatFailures(): String = failures.joinToString("\n") {
        "· ${it.step.label}：${it.reason ?: "未知错误"}"
    }
}

/** 回滚/关闭动作抽象：真实实现委托 LiveOcController，单测可注入失败。 */
internal interface OcRecoveryActions {
    fun isLoaded(): Boolean
    fun unload(): Result<Unit>
    fun restoreSettings(): Result<Unit>
    fun rollbackSourceModeSet(): Result<Unit>
    fun restartHwc(): Result<Unit>
    fun clearBaseline()
    fun stopSelfHeal()
    fun cleanStage()
    fun rebootDevice(): Result<Unit>
}

internal object OcRecovery {

    /** 单步收敛 Result 与异常，保证失败原因可展示且不影响后续步骤。 */
    internal fun runStep(step: OcRecoveryStep, action: () -> Result<Unit>): OcRecoveryStepResult =
        runCatching { action() }.fold(
            onSuccess = { result ->
                OcRecoveryStepResult(step, result.isSuccess, result.exceptionOrNull()?.message)
            },
            onFailure = { error -> OcRecoveryStepResult(step, false, error.message) },
        )

    /**
     * 失败整链回滚：每步独立执行、失败不短路，全部步骤跑完再汇总。
     * 依据：S-1 前序 rmmod/设置恢复失败不得跳过 1035 回切与 HWC 重启，否则留下 135 半状态。
     */
    internal fun rollbackFailedEnable(
        actions: OcRecoveryActions,
        restartHwc: Boolean,
    ): OcRecoveryReport {
        val results = mutableListOf<OcRecoveryStepResult>()
        val loadedCheck = runCatching { actions.isLoaded() }
        if (loadedCheck.isFailure) {
            results += OcRecoveryStepResult(
                OcRecoveryStep.UNLOAD_MODULE,
                false,
                "探测模块加载状态失败：${loadedCheck.exceptionOrNull()?.message ?: "未知错误"}",
            )
        } else if (loadedCheck.getOrThrow()) {
            results += runStep(OcRecoveryStep.UNLOAD_MODULE, actions::unload)
        }
        results += runStep(OcRecoveryStep.RESTORE_SETTINGS, actions::restoreSettings)
        // 依据：SF 1035 backdoor 无法用命令彻底清除，此处仅切回 120Hz 源档，彻底复位依赖重启。
        results += runStep(OcRecoveryStep.RESET_SOURCE_MODE, actions::rollbackSourceModeSet)
        if (restartHwc) {
            results += runStep(OcRecoveryStep.RESTART_HWC, actions::restartHwc)
        }
        return OcRecoveryReport(results)
    }

    /**
     * 关闭流程：unload 失败也不得阻断设置恢复、停服、清场。
     * 依据：S-1 同类缺陷——rmmod 失败时若设置未恢复，模块仍在就地改写生效中。
     */
    internal fun disable(actions: OcRecoveryActions, reboot: Boolean): OcRecoveryReport {
        val results = mutableListOf<OcRecoveryStepResult>()
        val loadedCheck = runCatching { actions.isLoaded() }
        if (loadedCheck.isFailure) {
            results += OcRecoveryStepResult(
                OcRecoveryStep.UNLOAD_MODULE,
                false,
                "探测模块加载状态失败：${loadedCheck.exceptionOrNull()?.message ?: "未知错误"}",
            )
        } else if (loadedCheck.getOrThrow()) {
            results += runStep(OcRecoveryStep.UNLOAD_MODULE, actions::unload)
        }
        results += runStep(OcRecoveryStep.RESTORE_SETTINGS, actions::restoreSettings)
        // 依据：清除本地基线、停服与清理现场均不依赖 rmmod 结果，失败需要逐项记录。
        results += runStep(OcRecoveryStep.CLEAR_BASELINE) {
            actions.clearBaseline()
            Result.success(Unit)
        }
        results += runStep(OcRecoveryStep.STOP_SELF_HEAL) {
            actions.stopSelfHeal()
            Result.success(Unit)
        }
        results += runStep(OcRecoveryStep.CLEAN_STAGE) {
            actions.cleanStage()
            Result.success(Unit)
        }
        // 依据：设置恢复失败时先保留现场与可操作状态，避免带着错误设置直接重启。
        val settingsRestored = results.none { it.step == OcRecoveryStep.RESTORE_SETTINGS && !it.succeeded }
        if (reboot && settingsRestored) {
            results += runStep(OcRecoveryStep.REBOOT_DEVICE, actions::rebootDevice)
        }
        return OcRecoveryReport(results)
    }

    /**
     * 启用失败处置策略：现场中转 KO 与诊断文本必须保留，自愈服务必须停止。
     * 依据：失败现场是复现内核改写问题的唯一依据，清理仅允许发生在关闭或验收全绿后。
     */
    internal fun enableFailurePlan(stagedRemote: String): OcEnableFailurePlan =
        OcEnableFailurePlan(
            cleanStagedKo = false,
            stopSelfHealService = true,
            diagnosticRemote = stagedRemote,
        )

    /** 回滚后的只读复核结果。 */
    internal data class OcRollbackReview(
        val moduleUnloaded: Boolean,
        val settingsRestored: Boolean,
        val targetVidCleared: Boolean,
        val settingsValues: List<String>,
        val drmModes: List<String>,
        val brightness: String,
    ) {
        val passed: Boolean get() = moduleUnloaded && settingsRestored && targetVidCleared

        /** 复核读数并入失败提示，不通过时由调用方追加重启建议。 */
        fun formatSummary(): String = buildString {
            append("复核：模块已卸载=$moduleUnloaded，设置回基线=$settingsRestored，")
            append("DRM 目标模式已清除=$targetVidCleared；")
            append("settings 读数=$settingsValues，DRM modes=$drmModes，背光读数=$brightness")
        }
    }

    /**
     * 回滚完成后的只读复核：模块、settings 是否回基线、DRM modes、背光读数。
     * 依据：M-3 回滚后不得乐观置 Ready，复核不通过须提示重启设备。
     */
    internal fun reviewRollback(
        entry: LiveOcCatalog.Entry,
        baselineValues: List<String>?,
    ): OcRollbackReview {
        val loaded = runCatching { LiveOcController.isLoaded(entry.moduleName) }.getOrDefault(true)
        val values = runCatching { LiveOcController.readSettingsValues(entry.settings) }
            .getOrDefault(entry.settings.map { "" })
        val settingsRestored = if (baselineValues != null && baselineValues.size == entry.settings.size) {
            entry.settings.indices.all { i -> values[i].trim() == baselineValues[i].trim() }
        } else {
            // 无基线时以「不含超频目标值」为回退判据，避免误删用户原有设置。
            !entry.settings.indices.any { i ->
                LiveOcController.isResidualValue(values[i], entry.settings[i].value)
            }
        }
        val modes = runCatching { LiveOcController.drmModeNames() }.getOrDefault(emptyList())
        val targetFps = entry.targetFps
        val targetVidCleared = targetFps == null || modes.none { it.contains("${targetFps}vid") }
        val brightness = runCatching { LiveOcController.readBacklightBrightness() }
            .getOrDefault("未知")
        return OcRollbackReview(!loaded, settingsRestored, targetVidCleared, values, modes, brightness)
    }

    /** 基于回滚报告与只读复核生成如实失败文案，禁止无条件声称「已恢复原设置」。 */
    internal fun formatEnableFailureMessage(
        reason: String?,
        rollback: OcRecoveryReport,
        review: OcRollbackReview,
        stagedRemote: String,
    ): String = buildString {
        append("启用失败：${reason ?: "未知错误"}\n")
        if (rollback.allSucceeded && review.passed) {
            append("已恢复原设置（回滚步骤全部成功且复核通过）。\n")
        } else {
            if (rollback.failures.isNotEmpty()) {
                append("以下回滚步骤失败：\n")
                append(rollback.formatFailures()).append("\n")
            }
            append(review.formatSummary()).append("\n")
            append("设备可能仍处于超频残留状态，建议重启设备。\n")
        }
        append("现场文件已保留：$stagedRemote（已生成诊断信息，可点击「复制诊断信息」）\n")
        // 依据：rmmod 不回滚就地改写，S1 黑屏风险载体在重启前一直存在，必须明确告知。
        append("内核模式改写残留（rmmod 不回滚就地改写），彻底恢复需重启设备")
    }
}

internal data class OcEnableFailurePlan(
    val cleanStagedKo: Boolean,
    val stopSelfHealService: Boolean,
    val diagnosticRemote: String,
)

/** 启用流程的可注入步骤实现，便于离线单测按序记录真实命令并注入失败。 */
internal interface OcEnableActions {
    fun readSettingsValues(settings: List<LiveOcCatalog.Setting>): List<String> = emptyList()
    fun saveBaseline(values: List<String>)
    fun requestNotificationPermission()
    fun selfHealPermissionGranted(): Boolean
    fun failedModeErrorCount(): Int
    fun downloadKo(): File
    fun stageKo(ko: File): String
    fun load(remote: String, params: String)
    fun startSelfHealService()
    fun triggerSourceModeSet()
    fun waitForVerifyLog(marker: String): Boolean
    fun triggerBacklightFallback(marker: String): String?
    fun applySettings(settings: List<LiveOcCatalog.Setting>)
    fun armSelfHealCooldown()
    fun restartHwcAndReapply()
    fun delayBeforeVerification()
    fun diagnoseVerification(baselineErrors: Int, notes: List<String>): Boolean
    fun cleanStage(remote: String)
    fun stopSelfHealService()
    fun rollbackFailedEnable(baselineValues: List<String>?): OcRecoveryReport
    fun reviewRollback(baselineValues: List<String>?): OcRecovery.OcRollbackReview
    fun buildDiagnosticDump(remote: String): String
}

/** 启用链结果：失败路径保留现场、产诊断文本并停止自愈服务。 */
internal data class OcEnableOutcome(
    val succeeded: Boolean,
    val failureReason: String?,
    val stagedRemote: String?,
    val cleanedStagedKo: Boolean,
    val stoppedSelfHealService: Boolean,
    val diagnosticDump: String?,
    val rollback: OcRecoveryReport?,
    val review: OcRecovery.OcRollbackReview?,
    val selfHealPermissionGranted: Boolean,
)

/**
 * 启用链驱动的纯编排：与 LiveOcPage.enable 的 action 序列同构，供离线单测验证
 * 改写前无 settings 写入、失败保留现场与回滚复核；真实 UI 仍调用各自 LiveOcController 方法。
 * 依据：M-4 关键路径此前只能用 Compose 页面内联函数覆盖，无法离线断言命令顺序。
 */
internal object OcEnableDriver {
    internal fun run(
        entry: LiveOcCatalog.Entry,
        actions: OcEnableActions,
    ): OcEnableOutcome {
        val permissionOk = actions.selfHealPermissionGranted()
        var savedValues: List<String> = emptyList()
        var stagedRemote: String? = null
        val verifyNotes = mutableListOf<String>()
        try {
            savedValues = actions.readSettingsValues(settingsOf(entry))
            actions.saveBaseline(savedValues)
            if (!permissionOk) actions.requestNotificationPermission()
            actions.failedModeErrorCount()
            val ko = actions.downloadKo()
            stagedRemote = actions.stageKo(ko)
            actions.load(stagedRemote, entry.insmodParams)
            if (permissionOk) actions.startSelfHealService()
            actions.triggerSourceModeSet()
            if (!entry.verifyLog.isNullOrBlank() && !actions.waitForVerifyLog(entry.verifyLog)) {
                verifyNotes += "内核改写日志 ${entry.verifyLog} 在 6s 内不可见（仅作告警）"
                actions.triggerBacklightFallback(entry.verifyLog)?.let { verifyNotes += it }
            }
            if (entry.settings.isNotEmpty()) actions.applySettings(settingsOf(entry))
            if (!entry.restartHwc.isNullOrBlank()) {
                actions.armSelfHealCooldown()
                actions.restartHwcAndReapply()
            }
            actions.delayBeforeVerification()
            val diagOk = actions.diagnoseVerification(0, verifyNotes)
            if (!diagOk) throw IllegalStateException("验收未通过")
            actions.cleanStage(stagedRemote)
            return OcEnableOutcome(
                succeeded = true,
                failureReason = null,
                stagedRemote = null,
                cleanedStagedKo = true,
                stoppedSelfHealService = false,
                diagnosticDump = null,
                rollback = null,
                review = null,
                selfHealPermissionGranted = permissionOk,
            )
        } catch (error: Throwable) {
            val remote = stagedRemote ?: "/data/local/tmp/${entry.moduleName}.ko"
            val plan = OcRecovery.enableFailurePlan(remote)
            if (plan.stopSelfHealService) actions.stopSelfHealService()
            val rollback = actions.rollbackFailedEnable(savedValues)
            val review = actions.reviewRollback(savedValues)
            return OcEnableOutcome(
                succeeded = false,
                failureReason = error.message ?: "未知错误",
                stagedRemote = remote,
                cleanedStagedKo = plan.cleanStagedKo,
                stoppedSelfHealService = plan.stopSelfHealService,
                diagnosticDump = actions.buildDiagnosticDump(remote),
                rollback = rollback,
                review = review,
                selfHealPermissionGranted = permissionOk,
            )
        }
    }

    /** 将 LiveOcCatalog.Setting 转为驱动层设置类型。 */
    private fun settingsOf(entry: LiveOcCatalog.Entry): List<LiveOcCatalog.Setting> = entry.settings
}
