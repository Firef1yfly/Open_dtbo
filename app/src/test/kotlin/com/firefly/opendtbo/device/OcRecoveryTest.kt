package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** S-1 / M-3 / M-4：失败回滚不短路、只读复核、如实文案与禁用重启策略。 */
class OcRecoveryTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-oc136b",
        name = "test",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "oc136b",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
        insmodParams = "inject=1 lp_guard=1",
        targetFps = 135,
        settings = listOf(
            LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135"),
            LiveOcCatalog.Setting("secure", "miui_refresh_rate_mode", "0"),
        ),
        restartHwc = "vendor.qti.hardware.display.composer-service",
        verifyLog = "OC136 IN-PLACE REWRITE",
    )

    private class FakeActions(
        private val loaded: Boolean = false,
        private val unloadError: String? = null,
        private val settingsError: String? = null,
        private val sourceModeError: String? = null,
        private val restartHwcError: String? = null,
    ) : OcRecoveryActions {
        val calls = mutableListOf<String>()
        override fun isLoaded(): Boolean {
            calls += "isLoaded"
            return loaded
        }
        override fun unload(): Result<Unit> {
            calls += "unload"
            return if (unloadError == null) Result.success(Unit) else Result.failure(IllegalStateException(unloadError))
        }
        override fun restoreSettings(): Result<Unit> {
            calls += "restoreSettings"
            return if (settingsError == null) Result.success(Unit) else Result.failure(IllegalStateException(settingsError))
        }
        override fun rollbackSourceModeSet(): Result<Unit> {
            calls += "rollbackSourceModeSet"
            return if (sourceModeError == null) Result.success(Unit) else Result.failure(IllegalStateException(sourceModeError))
        }
        override fun restartHwc(): Result<Unit> {
            calls += "restartHwc"
            return if (restartHwcError == null) Result.success(Unit) else Result.failure(IllegalStateException(restartHwcError))
        }
        override fun clearBaseline() { calls += "clearBaseline" }
        override fun stopSelfHeal() { calls += "stopSelfHeal" }
        override fun cleanStage() { calls += "cleanStage" }
        override fun rebootDevice(): Result<Unit> {
            calls += "rebootDevice"
            return Result.success(Unit)
        }
    }

    @Test
    fun rollbackDoesNotShortCircuitWhenUnloadAndRestoreFail() {
        // 依据：M-4 #4 / S-1 前序步骤失败时，1035 回切与 HWC 重启仍必须执行。
        val actions = FakeActions(
            loaded = true,
            unloadError = "rmmod 失败（exit 1）",
            settingsError = "恢复刷新率设置失败（exit 1）",
        )
        val report = OcRecovery.rollbackFailedEnable(actions, restartHwc = true)
        assertEquals(
            listOf("isLoaded", "unload", "restoreSettings", "rollbackSourceModeSet", "restartHwc"),
            actions.calls,
        )
        assertFalse(report.allSucceeded)
        assertEquals(2, report.failures.size)
        assertTrue(report.formatFailures().contains("rmmod 失败（exit 1）"))
        assertTrue(report.formatFailures().contains("恢复刷新率设置失败（exit 1）"))
    }

    @Test
    fun rollbackAggregatesEveryStepFailureAndHonorsRestartHwcFlag() {
        val actions = FakeActions(
            loaded = true,
            sourceModeError = "复位显示模式后门失败（exit 1）",
            restartHwcError = "重启显示合成服务失败（exit 2）",
        )
        val report = OcRecovery.rollbackFailedEnable(actions, restartHwc = true)
        assertEquals(2, report.failures.size)
        assertTrue(report.formatFailures().contains("复位显示模式后门失败"))
        assertTrue(report.formatFailures().contains("重启显示合成服务失败"))
        val skipped = FakeActions(loaded = true, unloadError = "rmmod 失败")
        val shortReport = OcRecovery.rollbackFailedEnable(skipped, restartHwc = false)
        assertFalse(shortReport.steps.any { it.step == OcRecoveryStep.RESTART_HWC })
    }

    @Test
    fun disableRestoresSettingsAndCleansUpEvenWhenUnloadFails() {
        // 依据：M-4 #7 / S-1 unload 失败不得阻断设置恢复、停服与清场。
        val actions = FakeActions(loaded = true, unloadError = "rmmod 失败（exit 1）")
        val report = OcRecovery.disable(actions, reboot = true)
        assertEquals(
            listOf(
                "isLoaded", "unload", "restoreSettings", "clearBaseline",
                "stopSelfHeal", "cleanStage", "rebootDevice",
            ),
            actions.calls,
        )
        assertEquals(1, report.failures.size)
        assertTrue(report.formatFailures().contains("rmmod 失败"))
    }

    @Test
    fun disableSkipsRebootWhenSettingsRestorationFailed() {
        val actions = FakeActions(loaded = true, settingsError = "恢复刷新率设置失败")
        val report = OcRecovery.disable(actions, reboot = true)
        assertFalse(actions.calls.contains("rebootDevice"))
        assertTrue(report.failures.any { it.step == OcRecoveryStep.RESTORE_SETTINGS })
    }

    @Test
    fun failurePlanPreservesStagedKoAndStopsSelfHeal() {
        // 依据：M-4 #3 失败现场是复现内核改写的唯一依据。
        val plan = OcRecovery.enableFailurePlan("/data/local/tmp/oc136b.ko")
        assertFalse(plan.cleanStagedKo)
        assertTrue(plan.stopSelfHealService)
        assertEquals("/data/local/tmp/oc136b.ko", plan.diagnosticRemote)
    }

    @Test
    fun failureMessageReportsOnlyActualSuccessAndListsFailuresAndReview() {
        val goodReview = OcRecovery.OcRollbackReview(
            moduleUnloaded = true,
            settingsRestored = true,
            targetVidCleared = true,
            settingsValues = listOf("120", "0"),
            drmModes = listOf("1280x2772x120vid"),
            brightness = "128",
        )
        val goodReport = OcRecoveryReport(listOf(
            OcRecoveryStepResult(OcRecoveryStep.RESTORE_SETTINGS, true),
        ))
        val okText = OcRecovery.formatEnableFailureMessage("insmod 失败", goodReport, goodReview, "/data/local/tmp/oc136b.ko")
        assertTrue(okText.contains("已恢复原设置"), okText)
        assertFalse(okText.contains("设备可能仍处于超频残留状态"), okText)

        // S-1：任一失败时不得出现无条件「已恢复原设置」，并列出失败步骤 + 原因 + 重启建议。
        val badReport = OcRecoveryReport(listOf(
            OcRecoveryStepResult(OcRecoveryStep.UNLOAD_MODULE, false, "rmmod 失败（exit 1）"),
            OcRecoveryStepResult(OcRecoveryStep.RESTORE_SETTINGS, true),
        ))
        val badReview = goodReview.copy(moduleUnloaded = false, targetVidCleared = false)
        val badText = OcRecovery.formatEnableFailureMessage("验收未通过", badReport, badReview, "/data/local/tmp/oc136b.ko")
        assertFalse(badText.contains("已恢复原设置"), badText)
        assertTrue(badText.contains("卸载内核模块（rmmod）：rmmod 失败（exit 1）"), badText)
        assertTrue(badText.contains("设备可能仍处于超频残留状态，建议重启设备"), badText)
        assertTrue(badText.contains("复核：模块已卸载=false"), badText)
    }

    @Test
    fun reviewRollbackUsesOnlyReadOnlyProbes() {
        val fakeScript = "commands=\"\$*\"; " +
            "case \"\$commands\" in " +
            "*'/proc/modules'*) echo 'oc136b 33536 0 - Live 0xffff';; " +
            "*\"miui_refresh_rate\"*) echo '0:135'; echo '1:0';; " +
            "*'DSI*/modes'*) echo '1280x2772x135vid';; " +
            "*'lcd-backlight/brightness'*) echo '128';; " +
            "esac"
        withFakeSu(fakeScript) {
            val review = OcRecovery.reviewRollback(entry, listOf("120", "0"))
            assertFalse(review.moduleUnloaded)
            assertFalse(review.settingsRestored)
            assertFalse(review.targetVidCleared)
            assertFalse(review.passed)
            assertEquals(listOf("135", "0"), review.settingsValues)
            assertEquals(listOf("1280x2772x135vid"), review.drmModes)
            assertEquals("128", review.brightness)
        }
    }

    private fun <T> withFakeSu(script: String, block: () -> T): T {
        val fakeBin = File(System.getProperty("java.io.tmpdir"), "opendtbo-review-su-${System.nanoTime()}")
        fakeBin.mkdirs()
        val fake = File(fakeBin, "fake-su.sh")
        fake.writeText("#!/bin/sh\n$script\n")
        fake.setExecutable(true)
        val original = DeviceInfoCollector.suProcessLauncher
        DeviceInfoCollector.suProcessLauncher = { command ->
            ProcessBuilder(fake.absolutePath, "-c", command).redirectErrorStream(true).start()
        }
        return try {
            block()
        } finally {
            DeviceInfoCollector.suProcessLauncher = original
            fake.delete()
            fakeBin.delete()
        }
    }
}
