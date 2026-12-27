package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 启用链次序离线断言：pre 设置在 insmod 前、post 设置不在链内写、失败保留现场与回滚复核。 */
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
        settings = listOf(
            LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135"),
            LiveOcCatalog.Setting("secure", "user_refresh_rate", "135"),
            LiveOcCatalog.Setting("system", "is_smart_fps", "0"),
            LiveOcCatalog.Setting("system", "peak_refresh_rate", "135"),
            LiveOcCatalog.Setting("system", "min_refresh_rate", "135"),
            LiveOcCatalog.Setting("global", "user_preferred_refresh_rate", "135"),
        ),
        restartHwc = "vendor.qti.hardware.display.composer-service",
        verifyLog = "OC136 IN-PLACE REWRITE",
    )

    private class FakeEnableActions(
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
        override fun applySettings(settings: List<LiveOcCatalog.Setting>) {
            calls += "settings put:" + settings.joinToString(",") { it.key }
        }
        override fun restartHwcAndReapply() { calls += "restartHwcAndReapply" }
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
    fun preSettingsBeforeInsmodAndNoPostSettingsInChain() {
        // 成功配方：pre（policy 项）在 insmod 前写入；post（miui/user/is_smart_fps）留到重启解锁后
        // 由 refreshStatus 写入，链内不得出现。
        val actions = FakeEnableActions()
        val outcome = OcEnableDriver.run(entry, actions)
        assertTrue(outcome.succeeded)
        val settingsPut = actions.calls.first { it.startsWith("settings put:") }
        assertTrue(actions.calls.indexOf(settingsPut) < actions.calls.indexOf("load:/data/local/tmp/oc136b.ko inject=1 lp_guard=1"),
            actions.calls.toString())
        assertTrue(actions.calls.indexOf(settingsPut) < actions.calls.indexOf("triggerSourceModeSet"), actions.calls.toString())
        assertTrue(actions.calls.indexOf("triggerSourceModeSet") < actions.calls.indexOf("restartHwcAndReapply"), actions.calls.toString())
        assertEquals(1, actions.calls.count { it == "settings get" })
        // 链内只允许 pre 三项 policy 设置。
        assertTrue(settingsPut.contains("peak_refresh_rate"), settingsPut)
        assertTrue(settingsPut.contains("min_refresh_rate"), settingsPut)
        assertTrue(settingsPut.contains("user_preferred_refresh_rate"), settingsPut)
        assertFalse(settingsPut.contains("miui_refresh_rate"), "post 设置不得在链内写：$settingsPut")
        assertFalse(settingsPut.contains("user_refresh_rate"), "post 设置不得在链内写：$settingsPut")
        assertFalse(settingsPut.contains("is_smart_fps"), "post 设置不得在链内写：$settingsPut")
    }

    @Test
    fun insmodFailureRollsBackAndKeepsStagedKo() {
        val actions = FakeEnableActions(stageKoFails = true)
        val outcome = OcEnableDriver.run(entry, actions)
        assertFalse(outcome.succeeded)
        assertEquals("/data/local/tmp/oc136b.ko", outcome.stagedRemote)
        assertTrue(outcome.failureReason!!.contains("推送模块失败"), outcome.failureReason)
        assertEquals("dump for /data/local/tmp/oc136b.ko", outcome.diagnosticDump)
        assertTrue(actions.calls.contains("rollbackFailedEnable"))
        assertTrue(actions.calls.contains("reviewRollback"))
    }
}
