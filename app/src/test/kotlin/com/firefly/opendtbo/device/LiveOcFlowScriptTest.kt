package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveOcFlowScriptTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-v3.0",
        name = "Redmi Turbo 4 Pro 135Hz",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "entrymod",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
        insmodParams = "entry=1",
        targetFps = 135,
        settings = listOf(LiveOcCatalog.Setting("secure", "entry_setting", "1")),
    )

    private fun fullProfileJson(
        module: String = "\"oc136b\"",
        params: String = "\"inject=1 prof=2\"",
    ): String = """
        {
          "schemaVersion": 1,
          "id": "onyx-135hz-v3.0",
          "title": "Onyx 135Hz",
          "moduleName": $module,
          "insmodParams": $params,
          "settings": [
            { "namespace": "system", "key": "peak_refresh_rate", "value": "135", "phase": "pre" },
            { "namespace": "secure", "key": "miui_refresh_rate", "value": "135", "phase": "post" }
          ],
          "steps": [
            { "op": "requireAwakeUnlocked", "promptUnlock": true },
            { "op": "keepAwake", "enable": true },
            { "op": "applySettings", "phase": "pre" },
            { "op": "launchApp", "package": "com.hm.fps", "activity": ".MainActivity" },
            { "op": "insmod" },
            { "op": "surfaceflingerModeTrigger", "code": 1035, "args": [2, 0], "delaysMs": [1000, 0], "repeat": 1 },
            { "op": "killProcess", "process": "vendor.qti.hardware.display.composer-service", "signal": "TERM", "immediately": true },
            { "op": "waitUserSpaceRestart", "minSec": 1, "maxSec": 30, "watch": ["zygote64", "surfaceflinger", "system_server"] },
            { "op": "applySettings", "phase": "post", "requireAwakeUnlockedForeground": true },
            { "op": "screenOff", "keyevent": 26, "waitAodOff": true, "expectBacklight": 0, "timeoutSec": 10 },
            { "op": "screenOn", "keyevent": 26 },
            {
              "op": "verify",
              "verify": {}
            },
            { "op": "keepAwake", "enable": false }
          ],
          "verify": {
            "checks": [
              { "type": "moduleLoaded", "module": "oc136b" },
              { "type": "dmesgContains", "pattern": "OC136 IN-PLACE REWRITE" },
              { "type": "drmModesContain", "expect": "135vid" },
              { "type": "dumpsysDisplayContains", "expect": "DisplayModeRecord" },
              { "type": "activeModeFps", "expectFps": 135, "toleranceFps": 2 },
              { "type": "baseModeRenderFps", "expectFps": 120 },
              { "type": "surfaceflingerFpsCur", "expectFps": 135 },
              { "type": "appText", "pattern": "当前刷新率 [0-9]+", "expectFps": 135, "toleranceFps": 2, "package": "com.hm.fps", "activity": ".MainActivity", "name": "fps" },
              { "type": "noCommandTransferFailed" },
              { "type": "failedModeCountNotGrowing" }
            ]
          },
          "restore": { "rmmod": true, "restoreSettings": true, "rebootRequired": true }
        }
    """.trimIndent()

    private fun generateFull(): String {
        val profile = LiveOcProfile.parse(fullProfileJson())
        return LiveOcFlowScript.generate(entry, profile, "/data/local/tmp/oc136b.ko")
    }

    @Test
    fun rendersPreAndPostSettingsSeparatelyInOrder() {
        val script = generateFull()
        val preCmd = "settings put system peak_refresh_rate '135'"
        val postCmd = "settings put secure miui_refresh_rate '135'"
        val preIdx = script.indexOf(preCmd)
        val postIdx = script.indexOf(postCmd)
        val insmodIdx = script.indexOf("'/data/local/tmp/oc136b.ko' inject=1 prof=2")
        val triggerIdx = script.indexOf("service call SurfaceFlinger 1035 i32 2")
        val killIdx = script.indexOf("kill -TERM")
        assertTrue(preIdx >= 0, "缺少 pre 设置写入")
        assertTrue(postIdx >= 0, "缺少 post 设置写入")
        assertTrue(insmodIdx >= 0, "缺少 insmod 命令")
        assertTrue(triggerIdx >= 0, "缺少 1035 触发")
        assertTrue(killIdx >= 0, "缺少 kill 进程")
        assertTrue(preIdx < insmodIdx, "pre 设置应在 insmod 之前")
        assertTrue(insmodIdx < triggerIdx, "insmod 应在 1035 触发之前")
        assertTrue(triggerIdx < killIdx, "1035 触发应在 kill 进程之前")
        assertTrue(killIdx < postIdx, "post 设置应在 kill 之后")
        // post 阶段写入前必须再次确认 Awake+已解锁+目标 app 在前台，并在写完后立即复核。
        val postSection = script.substring(killIdx, postIdx)
        assertTrue(postSection.contains("wait_awake_unlocked"), "post 写入前应复查亮屏解锁")
        assertTrue(postSection.contains("wait_foreground"), "post 写入前应复查前台应用")
        assertTrue(script.contains("is_foreground_pkg()"), "应定义前台应用判定")
        val readbackIdx = script.indexOf("settings get secure miui_refresh_rate")
        assertTrue(readbackIdx > postIdx, "写入后应立即复核值")
    }

    @Test
    fun surfaceflingerTriggerArgsOrderDelaysAndSingleOccurrence() {
        val script = generateFull()
        val call2 = script.indexOf("service call SurfaceFlinger 1035 i32 2")
        val sleep1 = script.indexOf("sleep 1\n", call2)
        val call0 = script.indexOf("service call SurfaceFlinger 1035 i32 0")
        assertTrue(call2 >= 0 && call0 > call2, "应依次出现 2 与 0 两次触发")
        assertTrue(sleep1 in (call2 + 1) until call0, "两次触发之间应按 delaysMs 插入 sleep 1")
        assertTrue(
            Regex("""service call SurfaceFlinger 1035""").findAll(script).count() == 2,
            "1035 触发只应来自该步骤的 args，不应被旧流程额外重复",
        )

        // 单 arg + delaysMs：1035 触发只出现一次
        val singleProfile = LiveOcProfile.parse(
            """{"id":"p","steps":[{"op":"surfaceflingerModeTrigger","code":1035,"args":[2],"delaysMs":[500],"repeat":1}]}""",
        )
        val singleScript = LiveOcFlowScript.generate(entry, singleProfile, "/data/local/tmp/oc136b.ko")
        assertTrue(
            Regex("""service call SurfaceFlinger 1035""").findAll(singleScript).count() == 1,
            "单 arg 时 1035 触发只出现一次",
        )
        assertTrue(singleScript.contains("sleep 0.5"))
    }

    @Test
    fun rejectsRepeatGreaterThanOne() {
        val profile = LiveOcProfile.parse(
            """{"id":"p","steps":[{"op":"surfaceflingerModeTrigger","code":1035,"args":[2],"repeat":2}]}""",
        )
        val error = assertFailsWith<IllegalArgumentException> {
            LiveOcFlowScript.generate(entry, profile, "/data/local/tmp/oc136b.ko")
        }
        assertTrue(error.message!!.contains("repeat"), error.message)
        assertTrue(error.message!!.contains("只能为 1"), error.message)
    }

    @Test
    fun rejectsUnknownStepOpFailClosed() {
        val profile = LiveOcProfile.parse(
            """{"id":"p","steps":[{"op":"rm -rf /"}]}""",
        )
        val error = assertFailsWith<IllegalArgumentException> {
            LiveOcFlowScript.generate(entry, profile, "/data/local/tmp/oc136b.ko")
        }
        assertTrue(error.message!!.contains("档位描述文件包含不支持的步骤"), error.message)
    }

    @Test
    fun rejectsUnknownVerifyCheckType() {
        val profile = LiveOcProfile.parse(
            """{"id":"p","steps":[{"op":"verify"}],"verify":{"checks":[{"type":"magicCheck"}]}}""",
        )
        val error = assertFailsWith<IllegalArgumentException> {
            LiveOcFlowScript.generate(entry, profile, "/data/local/tmp/oc136b.ko")
        }
        assertTrue(error.message!!.contains("档位描述文件包含不支持的校验项"), error.message)
    }

    @Test
    fun rendersKillProcessWaitUserSpaceRestartAndScreenSteps() {
        val script = generateFull()
        assertTrue(script.contains("kill -TERM \$(pidof vendor.qti.hardware.display.composer-service)"))
        assertTrue(script.contains("W_0=\$(pidof zygote64)"))
        assertTrue(script.contains("W_1=\$(pidof surfaceflinger)"))
        assertTrue(script.contains("W_2=\$(pidof system_server)"))
        assertTrue(script.contains("等待用户态重启超时（30s）"))
        // screenOff 等待背光降到 0
        assertTrue(script.contains("input keyevent 26"))
        assertTrue(script.contains("cat /sys/class/leds/lcd-backlight/brightness"))
        assertTrue(script.contains("[ \"\$bl\" = \"0\" ]; then break; fi"))
        assertTrue(script.contains("等待背光变为 0 超时（10s"))
        // 立即杀进程后紧接 waitUserSpaceRestart：不插入额外等待（START 后直接捕获 PID）
        val killStepIdx = script.indexOf("LABEL='killProcess(vendor.qti.hardware.display.composer-service)'")
        val waitStepIdx = script.indexOf("LABEL='waitUserSpaceRestart'")
        assertTrue(killStepIdx in 0 until waitStepIdx)
        val waitStartBlock = script.substring(waitStepIdx, script.indexOf("W_0=\$(pidof zygote64)", waitStepIdx))
        assertTrue(!waitStartBlock.contains("check_abort"), "immediately 后不插入额外检查/等待")
    }

    @Test
    fun keepAwakeFalseCleansStayOnWhilePluggedIn() {
        val script = generateFull()
        val falseStep = script.indexOf("LABEL='keepAwake(false)'")
        assertTrue(falseStep >= 0, "应生成 keepAwake(false) 步骤")
        val tail = script.substring(falseStep)
        assertTrue(tail.contains("svc power stayon false"))
        assertTrue(tail.contains("settings delete global stay_on_while_plugged_in"))
        assertTrue(tail.contains("KEEP_AWAKE_ACTIVE=0"))
        // 收尾兜底与 trap 也清理，避免异常退出后保持亮屏。
        assertTrue(script.contains("trap cleanup_keep_awake EXIT"))
        assertTrue(script.contains("cleanup_keep_awake\nlogline \"[FLOW] SUCCESS\""))
        assertTrue(script.contains("settings put global stay_on_while_plugged_in 3"))
    }

    @Test
    fun requiresUnlockPollsAndLogsNeedUnlockMarker() {
        val script = generateFull()
        assertTrue(script.contains("mWakefulness=Awake"))
        assertTrue(script.contains("[NEED_UNLOCK] 请解锁屏幕并保持亮屏"))
        assertTrue(script.contains("等待解锁/亮屏超时（180s）"))
        assertTrue(script.contains("is_awake_unlocked"))
        assertTrue(script.contains("mDreamingLockscreen=true"))
    }

    @Test
    fun scriptContainsHardAbortRulesAndDoesNotRebootDevice() {
        val script = generateFull()
        assertTrue(script.contains("[ABORT] reason="))
        assertTrue(script.contains("opendtbo_oc_abort_dmesg.txt"))
        assertTrue(script.contains("abort black_screen"))
        assertTrue(script.contains("abort command_transfer_failed"))
        assertTrue(script.contains("abort find_mode_storm"))
        assertTrue(script.indexOf("dmesg > \"\$ABORT_DMESG\"") > 0)
        // 不在脚本里自行重启设备
        assertFalse(Regex("""(?m)^\s*(reboot|svc power reboot|setprop sys\.powerctl)\b""").containsMatchIn(script))
        assertFalse(script.contains("reboot"))
    }

    @Test
    fun verifyStepEmitsReadableReportAndAllCheckTypes() {
        val script = generateFull()
        val verifyStart = script.indexOf("LABEL='verify'")
        assertTrue(verifyStart >= 0)
        val verifySection = script.substring(verifyStart, script.indexOf("LABEL='keepAwake(false)'", verifyStart))
        listOf(
            "moduleLoaded",
            "dmesgContains",
            "drmModesContain",
            "dumpsysDisplayContains",
            "activeModeFps",
            "baseModeRenderFps",
            "surfaceflingerFpsCur",
            "appText",
            "noCommandTransferFailed",
            "failedModeCountNotGrowing",
        ).forEach { type ->
            assertTrue(verifySection.contains("[VERIFY] $type "), "缺少 $type 校验输出")
        }
        assertTrue(verifySection.contains("uiautomator dump"))
        assertTrue(verifySection.contains("VFAIL=1"))
        assertTrue(verifySection.contains("step_fail \"验收未通过\""))
    }

    @Test
    fun insmodUsesProfileModuleAndParamsWithEntryFallback() {
        val profile = LiveOcProfile.parse(fullProfileJson())
        val script = LiveOcFlowScript.generate(entry, profile, "/data/local/tmp/oc136b.ko")
        assertTrue(script.contains("\$INSMOD '/data/local/tmp/oc136b.ko' inject=1 prof=2"))

        val sparseProfile = LiveOcProfile.parse("""{"id":"p","steps":[{"op":"insmod"}]}""")
        val fallbackScript = LiveOcFlowScript.generate(entry, sparseProfile, "/data/local/tmp/entrymod.ko")
        assertTrue(fallbackScript.contains("\$INSMOD '/data/local/tmp/entrymod.ko' entry=1"))
    }

    @Test
    fun generatedScriptPassesShellSyntaxCheck() {
        val script = generateFull()
        val tmp = File.createTempFile("opendtbo-oc-flow-", ".sh")
        try {
            tmp.writeText(script)
            val process = ProcessBuilder("sh", "-n", tmp.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exit = process.waitFor()
            assertTrue(exit == 0, "shell 语法检查失败：$output")
        } finally {
            tmp.delete()
        }
    }
}
