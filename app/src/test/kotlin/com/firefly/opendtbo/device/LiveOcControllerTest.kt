package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveOcControllerTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-oc136b",
        name = "test",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "oc136b",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
        insmodParams = "inject=1",
        targetFps = 135,
        settings = listOf(
            LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135"),
        ),
        restartHwc = "vendor.qti.hardware.display.composer-service",
        verifyLog = "OC136 IN-PLACE REWRITE",
    )

    @Test
    fun enableSequenceOrdersInsmodTriggerVerifySettingsRestartHwc() {
        val script = LiveOcController.buildEnableSequence(entry)
        val insmod = script.indexOf("insmod /data/local/tmp/oc136b.ko inject=1")
        val trigger = script.indexOf("service call SurfaceFlinger 1035 i32 2")
        val verify = script.indexOf("dmesg | grep -q 'OC136 IN-PLACE REWRITE'")
        val settings = script.indexOf("settings put secure miui_refresh_rate '135'")
        val restart = script.indexOf("for p in \$(pidof vendor.qti.hardware.display.composer-service)")

        assertTrue(insmod >= 0, "缺少 insmod")
        assertTrue(trigger > insmod, "1035 modeset 必须在 insmod 之后")
        assertTrue(verify > trigger, "verifyLog 确认必须在 trigger 之后")
        assertTrue(settings > verify, "135 设置必须在 verifyLog 之后，避免 find_mode 风暴")
        assertTrue(restart > settings, "restartHwc 必须在设置之后")
        assertFalse(script.indexOf("service call SurfaceFlinger 1035 i32 0") < insmod)
    }

    @Test
    fun applyAndRestartScriptsQuoteSettingsValues() {
        val script = LiveOcController.buildApplySettingsScript(entry.settings, repeats = 2)
        assertEquals(
            "settings put secure miui_refresh_rate '135'; sleep 1; " +
                "settings put secure miui_refresh_rate '135'; ",
            script,
        )
        val restartScript = LiveOcController.buildRestartHwcAndReapplyScript(entry, repeats = 1, waitSeconds = 3)
        assertTrue(restartScript.contains("settings put secure miui_refresh_rate '135'"))
        assertTrue(restartScript.contains(" kill \$p;"))
    }

    @Test
    fun verificationDiagnosticReportsEachCriterionAndRawReadings() {
        val diag = LiveOcController.VerificationDiagnostic(
            targetFps = 135,
            drmOk = false,
            modeOk = true,
            renderOk = false,
            errOk = true,
            drmModes = listOf("1280x2772x120vid", "1280x2772x90vid"),
            displayModeRecord = "DisplayModeRecord{mMode={id=2, fps=135.0}}",
            displayModeSpecs = "mDisplayModeSpecs={render:  (0.0 120.0)}",
            errorDelta = 1,
            verifyLog = "OC136 IN-PLACE REWRITE ok",
        )
        assertFalse(diag.passed)
        val report = diag.formatReport()
        assertTrue(report.contains("target=135Hz"))
        assertTrue(report.contains("drm=false"))
        assertTrue(report.contains("modeRecord=true"))
        assertTrue(report.contains("render=false"))
        assertTrue(report.contains("findModeErr=true(+1)"))
        assertTrue(report.contains("1280x2772x120vid"))
        assertTrue(report.contains("DisplayModeRecord="))
        assertTrue(report.contains("mDisplayModeSpecs="))
        assertTrue(report.contains("OC136 IN-PLACE REWRITE ok"))

        val passed = diag.copy(drmOk = true, renderOk = true)
        assertTrue(passed.passed)
    }

    @Test
    fun verificationUsesCatalogTargetFps() {
        val target = entry.targetFps ?: error("catalog 必须给出 targetFps")
        assertTrue(LiveOcController.hasTargetDisplayModeInDump("DisplayModeRecord{fps=$target.0}", target))
        assertFalse(LiveOcController.hasTargetDisplayModeInDump("DisplayModeRecord{fps=120.0}", target))
        val specs = "mDisplayModeSpecs={render:  (0.0 120.0)}"
        assertFalse(LiveOcController.isRenderRateAtTargetInDump(specs, target))
        assertTrue(LiveOcController.isRenderRateAtTargetInDump(specs, 120))
    }

    @Test
    fun armingSelfHealCooldownSuppressesConcurrentHwcRestart() {
        val now = 1_000_000L
        LiveOcController.armSelfHealCooldown(now)
        assertTrue(LiveOcController.isInSelfHealCooldown(now + 5_000L))
        assertFalse(LiveOcController.isInSelfHealCooldown(now + 31_000L))
    }

    @Test
    fun insmodCallPointIsCentralizedAndRollbackResetsSourceMode() {
        assertEquals("/system/bin/insmod /data/local/tmp/oc136b.ko inject=1", LiveOcController.buildInsmodCommandWith(
            "/system/bin/insmod",
            LiveOcController.stagePath(entry.moduleName),
            entry.insmodParams,
        ))
        assertEquals("service call SurfaceFlinger 1035 i32 0", LiveOcController.buildRollbackSourceModeSetScript())
        assertEquals(
            LiveOcController.buildTriggerSourceModeSetScript(),
            "service call SurfaceFlinger 1035 i32 2; sleep 1; service call SurfaceFlinger 1035 i32 0",
        )
    }

    // ---- 失败可观测性与取证现场保留 ----

    @Test
    fun blackScreenRiskNoticeIsObjectiveAndWithoutAodClaim() {
        val notice = LiveOcController.BLACK_SCREEN_RISK_NOTICE
        assertTrue(notice.contains("已知问题"))
        assertTrue(notice.contains("135Hz 生效期间熄屏/唤醒存在黑屏风险"))
        assertTrue(notice.contains("可能需重启恢复"))
        assertTrue(notice.contains("正在开发 KO 侧修复"))
        assertFalse(notice.contains("关闭 AOD"), "B-0 对照 2 已证伪关 AOD 止血，不得暗示该方案")
    }

    @Test
    fun explainInsmodErrorMapsErrnoToHumanReadableHints() {
        val cases = listOf(
            Triple(1, "insmod: ERROR: could not insert module: Invalid module format", "vermagic / CRC"),
            Triple(1, "insmod: ERROR: could not insert module: Unknown symbol drm_kms_helper_hotplug_event", "符号未解析"),
            Triple(1, "insmod: ERROR: could not insert module: Required key not available", "模块签名强制"),
            Triple(1, "insmod: ERROR: could not insert module: Operation not permitted", "权限 / SELinux"),
            Triple(1, "insmod: ERROR: could not insert module: File exists", "同名模块已加载"),
            Triple(127, "sh: insmod: not found", "找不到 insmod"),
        )
        cases.forEach { (code, output, expected) ->
            val hint = LiveOcController.explainInsmodError(code, output)
            assertNotNull(hint, "exit=$code / $output 必须给出人话提示")
            assertTrue(hint.contains(expected), "期望包含「$expected」，实际：$hint")
        }
        assertNull(LiveOcController.explainInsmodError(1, "some unknown failure"))
    }

    @Test
    fun formatInsmodFailureIncludesRawOutputDmesgAndHint() {
        val result = DeviceInfoCollector.SuResult(
            exitCode = 1,
            output = "insmod: ERROR: could not insert module /data/local/tmp/oc136b.ko: Invalid module format",
            elapsedMs = 12,
            outcome = DeviceInfoCollector.SuResult.Outcome.OK,
        )
        val dmesg = listOf(
            "[  123.4] oc136b: version magic '6.6.118-4k-ge148935a1d48-dirty' should be '6.6.118-android15-8-g0908354dac1b'",
            "[  123.5] insmod: ERROR: could not insert module",
        )
        val message = LiveOcController.formatInsmodFailure(result, result.output, dmesg)
        assertTrue(message.contains("exit 1"))
        assertTrue(message.contains("vermagic / CRC"))
        assertTrue(message.contains("Invalid module format"))
        assertTrue(message.contains("version magic"))
    }

    @Test
    fun extractInsmodDmesgLinesFiltersRelevantKeywords() {
        val raw = """
            [1.0] random unrelated line
            [1.1] [drmko] OC136 IN-PLACE REWRITE: ok
            [1.2] oc136b: disagrees about version of symbol drm_kms_helper_hotplug_event
            [1.3] insmod: ERROR: could not insert module
            [1.4] kcfi: type mismatch
            [1.5] binder: unrelated
        """.trimIndent()
        val lines = LiveOcController.extractInsmodDmesgLines(raw)
        assertEquals(4, lines.size)
        assertTrue(lines.all {
            it.contains("drmko", true) || it.contains("module", true) ||
                it.contains("insmod", true) || it.contains("vermagic", true) ||
                it.contains("symbol", true) || it.contains("kcfi", true)
        })
    }

    @Test
    fun buildDiagnosticDumpContainsAllRequiredEvidenceFields() {
        // 假 su 回显脚本参数，验证诊断脚本确实包含全部取证命令（真机输出由 suDetailed 采集）。
        val dump = withFakeSu("echo \"\$@\"") { LiveOcController.buildDiagnosticDump(entry) }
        // 假 su 回显的命令可能因输出长度上限被截断，按脚本分段校验。
        val script = dump.substringBefore("\n（root 诊断命令无输出")
        listOf(
            "uname -r", "getprop ro.product.device", "id", "lsmod",
            "dmesg", "ls -lZ /data/local/tmp/oc136b.ko", "/proc/sys/kernel/modules_disabled",
            "settings get secure miui_refresh_rate",
            "/system/bin/insmod /data/local/tmp/oc136b.ko inject=1",
        ).forEach { token ->
            assertTrue(dump.contains(token), "诊断文本缺少 $token：\n$dump")
        }
    }

    @Test
    fun parseDrmModeNamesEnumeratesWithoutHardcodedCardAndDsiName() {
        val raw = "1280x2772x135vid\n1280x2772x120vid\n\n1280x2772x135vid\n"
        assertEquals(listOf("1280x2772x135vid", "1280x2772x120vid"), LiveOcController.parseDrmModeNames(raw))
        val script = withFakeSu("cat /dev/null") { LiveOcController.drmModeNames() }
        assertEquals(emptyList(), script)
    }

    @Test
    fun softenedVerificationDistinguishesUnreadableModesFromMissingTargetVid() {
        val diag = LiveOcController.evaluateVerification(
            targetFps = 135,
            modes = emptyList(),
            modeRecord = "DisplayModeRecord{mode={fps=120.0}}",
            modeSpecs = "mDisplayModeSpecs={render:  (0.0 120.0)}",
            errorDelta = 0,
            verifyLog = "",
            modesReadable = false,
            notes = listOf("内核改写日志不可见，仅作告警"),
        )
        assertFalse(diag.passed)
        val report = diag.formatReport()
        assertTrue(report.contains("modes 节点不可读"), report)
        assertTrue(report.contains("内核改写日志不可见，仅作告警"), report)
        // verifyLog 不可见不作为独立失败判据：四项全绿仍判通过。
        assertTrue(diag.copy(drmOk = true, modeOk = true, renderOk = true).passed)
    }

    @Test
    fun isLoadedMatchesFirstProcModulesFieldExactly() {
        val modules = "oc136b 33536 0 - Live 0xffff0000\noc136b_v3 33152 0 - Live 0xffff1000\n"
        assertTrue(LiveOcController.isLoadedInProcModules(modules, "oc136b"))
        assertFalse(LiveOcController.isLoadedInProcModules(modules, "oc136"))
        assertFalse(LiveOcController.isLoadedInProcModules(modules, "oc136b.v3"))
    }

    @Test
    fun backlightFallbackScriptChangesBrightnessAndRetries1035() {
        val script = LiveOcController.buildBacklightFallbackScript()
        assertTrue(script.contains("/sys/class/leds/lcd-backlight/brightness"))
        assertTrue(script.contains("service call SurfaceFlinger 1035 i32 2"))
        assertTrue(script.contains("service call SurfaceFlinger 1035 i32 0"))
        assertTrue(script.indexOf("echo \"\$alt\"") < script.indexOf("echo \"\$cur\" >"))
    }

    @Test
    fun verifyStagedKoRejectsSizeAndShaMismatch() = withFakeSu(
        "echo 'SIZE:33536'; echo 'SHA:${entry.sha256}  /data/local/tmp/oc136b.ko'",
    ) {
        assertNull(LiveOcController.verifyStagedKo(
            "/data/local/tmp/oc136b.ko", 33536L, entry.sha256,
        ))
        val sizeErr = LiveOcController.verifyStagedKo("/data/local/tmp/oc136b.ko", 100L, entry.sha256)
        assertNotNull(sizeErr)
        assertTrue(sizeErr.contains("大小校验失败"), sizeErr)
        val shaErr = LiveOcController.verifyStagedKo(
            "/data/local/tmp/oc136b.ko", 33536L, "f".repeat(64),
        )
        assertNotNull(shaErr)
        assertTrue(shaErr.contains("sha256 复核失败") && shaErr.contains("810b90147d05"), shaErr)
    }

    @Test
    fun stageKoFailureReportsStagedPath() {
        val local = File(System.getProperty("java.io.tmpdir"), "opendtbo-missing-${System.nanoTime()}.ko")
        val error = withFakeSu("echo 'cp: Permission denied' >&2; exit 1") {
            LiveOcController.stageKo(local, entry.moduleName, entry.sha256).exceptionOrNull()
        }
        assertNotNull(error)
        assertTrue(error.message!!.contains("Permission denied"), error.message)
        assertTrue(error.message!!.contains("/data/local/tmp/oc136b.ko"), error.message)
    }

    private fun <T> withFakeSu(script: String, block: () -> T): T {
        val fakeBin = File(System.getProperty("java.io.tmpdir"), "opendtbo-diag-su-${System.nanoTime()}")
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
