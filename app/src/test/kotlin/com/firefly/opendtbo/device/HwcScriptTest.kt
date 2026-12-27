package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * HWC 脚本执行与结构断言（跨进程互斥锁层已移除后的回归）。
 * 依据（2026-12-27 真机定案）：flock/mkdir 互斥层非必要且曾导致「锁忙跳过杀 HWC」级联失败
 * （跳过杀 HWC → DRM 模式未重枚举 → 验收失败 → 回滚也跳过 → 135vid 残留）；
 * 启用与自愈的并发由「启用进行中」持久化闸、30s 冷却与链内并发闸排除。
 */
class HwcScriptTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-oc136b",
        name = "test",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "oc136b",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
        insmodParams = "entry=1",
        targetFps = 135,
        settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        restartHwc = "vendor.qti.hardware.display.composer-service",
    )

    @Test
    fun restartHwcAndReapplyScriptKeepsVerifiedStructure() {
        val script = LiveOcController.buildRestartHwcAndReapplyScript(entry)
        assertTrue(script.contains("kill \$p"), "应杀显示服务进程")
        assertTrue(script.contains("sleep 8"), "杀 HWC 后应等 8s 让显示栈重枚举")
        assertTrue(script.contains("settings put secure miui_refresh_rate '135'"), "应补写设置")
    }

    @Test
    fun runHwcScriptSuccessOnExitZero() = withFakeSu("exit 0") {
        assertTrue(LiveOcController.runHwcScript("true", "重启显示服务失败").isSuccess)
    }

    @Test
    fun runHwcScriptFailureCarriesPrefixAndExitCode() = withFakeSu("exit 1") {
        val result = LiveOcController.runHwcScript("false", "重启显示服务失败")
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("重启显示服务失败"), "失败前缀必须保留：$msg")
        assertTrue(msg.contains("exit 1"), "必须带退出码：$msg")
    }

    @Test
    fun runHwcScriptWrapsTimeoutSelfBound() {
        val original = DeviceInfoCollector.suProcessLauncher
        val captured = arrayOf("")
        DeviceInfoCollector.suProcessLauncher = { command ->
            captured[0] = command
            ProcessBuilder("sh", "-c", "exit 0").redirectErrorStream(true).start()
        }
        try {
            LiveOcController.runHwcScript("true", "重启显示服务失败")
        } finally {
            DeviceInfoCollector.suProcessLauncher = original
        }
        assertTrue(
            captured[0].startsWith("timeout 25 sh -c "),
            "脚本必须带自身超时上限，防 binder 卡死无限挂起：${captured[0]}",
        )
    }

    private fun withFakeSu(script: String, block: () -> Unit) {
        val fakeBin = File(System.getProperty("java.io.tmpdir"), "opendtbo-hwc-su-${System.nanoTime()}")
        fakeBin.mkdirs()
        val fake = File(fakeBin, "fake-su.sh")
        fake.writeText("#!/bin/sh\n$script\n")
        fake.setExecutable(true)
        val original = DeviceInfoCollector.suProcessLauncher
        DeviceInfoCollector.suProcessLauncher = { command ->
            ProcessBuilder(fake.absolutePath, "-c", command).redirectErrorStream(true).start()
        }
        try {
            block()
        } finally {
            DeviceInfoCollector.suProcessLauncher = original
            fake.delete()
            fakeBin.delete()
        }
    }
}
