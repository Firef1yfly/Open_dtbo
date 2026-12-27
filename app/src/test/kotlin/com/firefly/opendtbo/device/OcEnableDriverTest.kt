package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 启用链次序离线断言：改写前无 settings 写入、失败保留现场与回滚复核。 */
class OcEnableDriverTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-oc136b",
        name = "test",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "oc136b",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
        insmodParams = "inject=1 lp_guard=1",
        targetFps = 135,
        settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        restartHwc = "vendor.qti.hardware.display.composer-service",
        verifyLog = "OC136 IN-PLACE REWRITE",
    )

    private class FakeEnableActions(
        private val verificationPassed: Boolean = true,
        private val stageKoFails: Boolean = false,
    ) : OcEnableActions {
        val calls = mutableListOf<String>()
        override fun readSettingsValues(settings: List<LiveOcCatalog.Setting>): List<String> {
            calls += "settings get"
            return listOf("120")
        }
        override fun saveBaseline(values: List<String>) { calls += "saveBaseline" }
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
        override fun triggerSourceModeSet() { calls += "triggerSourceModeSet" }
        override fun applySettings(settings: List<LiveOcCatalog.Setting>) { calls += "settings put" }
        override fun restartHwcAndReapply() { calls += "restartHwcAndReapply" }
        override fun diagnoseVerification(baselineErrors: Int, notes: List<String>): Boolean {
            calls += "diagnoseVerification"
            return verificationPassed
        }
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
        // 依据：改写前只允许 settings get 读基线，禁止任何 settings put。
        val actions = FakeEnableActions()
        val outcome = OcEnableDriver.run(entry, actions)
        assertTrue(outcome.succeeded)
        val firstPut = actions.calls.indexOf("settings put")
        assertTrue(firstPut > actions.calls.indexOf("load:"), actions.calls.toString())
        assertTrue(firstPut > actions.calls.indexOf("triggerSourceModeSet"), actions.calls.toString())
        assertTrue(firstPut < actions.calls.indexOf("restartHwcAndReapply"), actions.calls.toString())
        assertEquals(1, actions.calls.count { it == "settings get" })
        assertEquals(1, actions.calls.count { it == "settings put" })
    }

    @Test
    fun failurePreservesStagedKoGeneratesDumpAndReviews() {
        // 依据：验收不通过时保留现场 + 诊断 + 回滚复核。
        val actions = FakeEnableActions(verificationPassed = false)
        val outcome = OcEnableDriver.run(entry, actions)
        assertFalse(outcome.succeeded)
        assertEquals("/data/local/tmp/oc136b.ko", outcome.stagedRemote)
        assertEquals("dump for /data/local/tmp/oc136b.ko", outcome.diagnosticDump)
        assertTrue(actions.calls.contains("rollbackFailedEnable"))
        assertTrue(actions.calls.contains("reviewRollback"))
    }

    @Test
    fun insmodFailureRollsBackAndKeepsStagedKo() {
        val actions = FakeEnableActions(stageKoFails = true)
        val outcome = OcEnableDriver.run(entry, actions)
        assertFalse(outcome.succeeded)
        assertTrue(outcome.failureReason!!.contains("推送模块失败"), outcome.failureReason)
        assertTrue(actions.calls.contains("rollbackFailedEnable"))
        assertTrue(actions.calls.contains("reviewRollback"))
    }
}
