package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** M-4：启用链次序、无改写前 settings 写入、失败现场保留与通知权限知情。 */
class OcEnableDriverTest {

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
        settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        restartHwc = "vendor.qti.hardware.display.composer-service",
        verifyLog = "OC136 IN-PLACE REWRITE",
    )

    private class FakeEnableActions(
        private val permissionOk: Boolean = true,
        private val verifyLogVisible: Boolean = false,
        private val verificationPassed: Boolean = true,
        private val stageKoFails: Boolean = false,
    ) : OcEnableActions {
        val calls = mutableListOf<String>()
        override fun readSettingsValues(settings: List<LiveOcCatalog.Setting>): List<String> {
            calls += "settings get"
            return listOf("120")
        }
        override fun saveBaseline(values: List<String>) { calls += "saveBaseline" }
        override fun requestNotificationPermission() { calls += "requestNotificationPermission" }
        override fun selfHealPermissionGranted(): Boolean = permissionOk
        override fun failedModeErrorCount(): Int {
            calls += "dmesg failedModeErrorCount"
            return 0
        }
        override fun downloadKo(): File {
            calls += "downloadKo"
            return File("/tmp/fake.ko")
        }
        override fun stageKo(ko: File): String {
            calls += "stageKo"
            if (stageKoFails) throw IllegalStateException("推送模块失败")
            return "/data/local/tmp/oc136b.ko"
        }
        override fun load(remote: String, params: String) {
            calls += "load:$remote $params"
            if (stageKoFails) throw IllegalStateException("insmod 失败")
        }
        override fun startSelfHealService() { calls += "startSelfHealService" }
        override fun triggerSourceModeSet() { calls += "triggerSourceModeSet" }
        override fun waitForVerifyLog(marker: String): Boolean {
            calls += "waitForVerifyLog"
            return verifyLogVisible
        }
        override fun triggerBacklightFallback(marker: String): String? {
            calls += "triggerBacklightFallback"
            return null
        }
        override fun applySettings(settings: List<LiveOcCatalog.Setting>) { calls += "settings put" }
        override fun armSelfHealCooldown() { calls += "armSelfHealCooldown" }
        override fun restartHwcAndReapply() { calls += "restartHwcAndReapply" }
        override fun delayBeforeVerification() { calls += "delayBeforeVerification" }
        override fun diagnoseVerification(baselineErrors: Int, notes: List<String>): Boolean {
            calls += "diagnoseVerification"
            return verificationPassed
        }
        override fun cleanStage(remote: String) { calls += "cleanStage:$remote" }
        override fun stopSelfHealService() { calls += "stopSelfHealService" }
        override fun rollbackFailedEnable(baselineValues: List<String>?): OcRecoveryReport {
            calls += "rollbackFailedEnable"
            return OcRecoveryReport(listOf(OcRecoveryStepResult(OcRecoveryStep.RESTORE_SETTINGS, true)))
        }
        override fun reviewRollback(baselineValues: List<String>?): OcRecovery.OcRollbackReview {
            calls += "reviewRollback"
            return OcRecovery.OcRollbackReview(
                moduleUnloaded = true, settingsRestored = true, targetVidCleared = true,
                settingsValues = listOf("120"), drmModes = listOf("1280x2772x120vid"), brightness = "128",
            )
        }
        override fun buildDiagnosticDump(remote: String): String {
            calls += "buildDiagnosticDump:$remote"
            return "dump for $remote"
        }
    }

    @Test
    fun noSettingsPutBeforeInsmodAndTrigger() {
        // 依据：M-4 #2 改写前只允许 settings get 读基线，禁止任何 settings put。
        val actions = FakeEnableActions()
        val outcome = OcEnableDriver.run(entry, actions)
        assertTrue(outcome.succeeded)
        val firstPut = actions.calls.indexOf("settings put")
        assertTrue(firstPut > actions.calls.indexOf("load:"), actions.calls.toString())
        assertTrue(firstPut > actions.calls.indexOf("triggerSourceModeSet"), actions.calls.toString())
        assertTrue(firstPut > actions.calls.indexOf("waitForVerifyLog"), actions.calls.toString())
        assertTrue(firstPut < actions.calls.indexOf("restartHwcAndReapply"), actions.calls.toString())
        assertEquals(1, actions.calls.count { it == "settings get" })
        assertEquals(1, actions.calls.count { it == "settings put" })
    }

    @Test
    fun failurePreservesStagedKoGeneratesDumpStopsSelfHealAndReviews() {
        // 依据：M-4 #6 验收不通过时保留现场 + 诊断 + 停服 + 回滚复核。
        val actions = FakeEnableActions(verificationPassed = false)
        val outcome = OcEnableDriver.run(entry, actions)
        assertFalse(outcome.succeeded)
        assertFalse(outcome.cleanedStagedKo)
        assertEquals("/data/local/tmp/oc136b.ko", outcome.stagedRemote)
        assertTrue(outcome.stoppedSelfHealService)
        assertEquals("dump for /data/local/tmp/oc136b.ko", outcome.diagnosticDump)
        assertTrue(actions.calls.contains("stopSelfHealService"))
        assertTrue(actions.calls.contains("rollbackFailedEnable"))
        assertTrue(actions.calls.contains("reviewRollback"))
        assertFalse(actions.calls.any { it.startsWith("cleanStage:") })
    }

    @Test
    fun permissionDeniedStillEnablesButRequestsPermissionAndSkipsSelfHeal() {
        // 依据：M-1 不阻断启用，但请求权限并让用户知情。
        val actions = FakeEnableActions(permissionOk = false)
        val outcome = OcEnableDriver.run(entry, actions)
        assertTrue(outcome.succeeded)
        assertFalse(outcome.selfHealPermissionGranted)
        assertTrue(actions.calls.contains("requestNotificationPermission"))
        assertFalse(actions.calls.contains("startSelfHealService"))
        assertTrue(actions.calls.contains("restartHwcAndReapply"))
    }

    @Test
    fun insmodFailureRollsBackAndKeepsStagedKo() {
        val actions = FakeEnableActions(stageKoFails = true)
        val outcome = OcEnableDriver.run(entry, actions)
        assertFalse(outcome.succeeded)
        assertTrue(outcome.failureReason!!.contains("推送模块失败"), outcome.failureReason)
        assertTrue(actions.calls.contains("stopSelfHealService"))
        assertTrue(actions.calls.contains("rollbackFailedEnable"))
        assertFalse(actions.calls.any { it.startsWith("cleanStage:") })
    }
}
