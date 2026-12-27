package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * su 执行加固单测：通过注入真实 OS 进程（假 su shell 脚本）验证超时熔断、
 * stderr 合并输出保留与退出码语义，不依赖真机 root 环境。
 */
class DeviceInfoCollectorSuTest {

    private lateinit var fakeBin: File
    private val originalLauncher = DeviceInfoCollector.suProcessLauncher

    @BeforeTest
    fun setUp() {
        fakeBin = File(System.getProperty("java.io.tmpdir"), "opendtbo-fake-su-${System.nanoTime()}")
        fakeBin.mkdirs()
        DeviceInfoCollector.suProcessLauncher = { command ->
            ProcessBuilder(fakeScript.absolutePath, "-c", command)
                .redirectErrorStream(true).start()
        }
    }

    @AfterTest
    fun tearDown() {
        DeviceInfoCollector.suProcessLauncher = originalLauncher
        fakeBin.listFiles()?.forEach { it.delete() }
        fakeBin.delete()
    }

    private lateinit var fakeScript: File

    private fun fakeSu(script: String) {
        fakeScript = File(fakeBin, "fake-su.sh")
        fakeScript.writeText("#!/bin/sh\n$script\n")
        fakeScript.setExecutable(true)
    }

    @Test
    fun suDetailedPreservesMergedStderrAndExitCode() {
        fakeSu("echo 'insmod: Exec format error' >&2; exit 1")
        val result = DeviceInfoCollector.suDetailed("insmod", "/data/local/tmp/oc136b.ko")
        assertEquals(1, result.exitCode)
        assertEquals(DeviceInfoCollector.SuResult.Outcome.OK, result.outcome)
        assertTrue(result.output.contains("Exec format error"), "stderr 必须合并保留，insmod 报错不能对用户不可见")
        assertTrue(result.elapsedMs >= 0)
        assertEquals("", DeviceInfoCollector.su("insmod", "/data/local/tmp/oc136b.ko"))
        assertEquals(1, DeviceInfoCollector.suExitCode("insmod", "/data/local/tmp/oc136b.ko"))
    }

    @Test
    fun suDetailedReturnsSuccessOutputAndText() {
        fakeSu("echo 'uid=0(root)'; exit 0")
        val result = DeviceInfoCollector.suDetailed("id")
        assertEquals(0, result.exitCode)
        assertTrue(result.succeeded)
        assertEquals("uid=0(root)", result.output.trim())
        assertEquals("uid=0(root)", DeviceInfoCollector.su("id"))
        assertTrue(DeviceInfoCollector.isRootAvailable())
    }

    @Test
    fun suDetailedTimesOutInsteadOfBlockingForever() {
        // 模拟被 kill 的 HWC / binder 卡死 service call 继承管道写端：进程不退出。
        fakeSu("echo 'waiting forever'; sleep 30")
        val start = System.currentTimeMillis()
        val result = DeviceInfoCollector.suDetailed("service", "call", "SurfaceFlinger", "1035", timeoutMs = 800)
        val elapsed = System.currentTimeMillis() - start
        assertEquals(DeviceInfoCollector.SuResult.Outcome.TIMEOUT, result.outcome)
        assertEquals(-1, result.exitCode)
        assertFalse(result.succeeded)
        assertTrue(elapsed < 5000, "超时必须在限定窗口内返回，实际耗时 ${elapsed}ms")
        assertTrue(result.output.contains("waiting forever"), "超时前已读到的输出也应保留")
    }

    @Test
    fun suDetailedReportsIoErrorWhenLauncherFails() {
        DeviceInfoCollector.suProcessLauncher = { throw java.io.IOException("su not found") }
        val result = DeviceInfoCollector.suDetailed("id")
        assertEquals(DeviceInfoCollector.SuResult.Outcome.IO_ERROR, result.outcome)
        assertEquals(-1, result.exitCode)
        assertFalse(result.succeeded)
        assertEquals("", DeviceInfoCollector.su("id"))
    }
}
