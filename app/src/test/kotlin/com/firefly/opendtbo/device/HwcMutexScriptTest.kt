package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** M-4 #5 / M-2：跨进程互斥锁脚本生成、探测分支与真实并发「只允许一个」。 */
class HwcMutexScriptTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-oc136b",
        name = "test",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "oc136b",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
        settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        restartHwc = "vendor.qti.hardware.display.composer-service",
    )

    @BeforeTest
    fun setUp() {
        LiveOcController.resetHwcLockCapabilitiesProbe()
    }

    @AfterTest
    fun tearDown() {
        LiveOcController.resetHwcLockCapabilitiesProbe()
    }

    @Test
    fun flockScriptIsWrappedWithTimeoutAndSharedLockPath() {
        val caps = LiveOcController.HwcLockCapabilities(flock = true, timeout = true)
        val script = LiveOcController.buildExclusiveRestartHwcAndReapplyScript(entry, caps)
        assertTrue(script.startsWith("flock -n ${LiveOcController.HWC_LOCK_PATH} timeout 25 sh -c \""), script)
        assertTrue(script.contains("kill \\\$p"), "单引号脚本须安全转义进 sh -c 双引号：$script")
        assertTrue(script.contains("settings put secure miui_refresh_rate '135'"), script)
        // 自愈侧与启用侧共用同一把锁与超时上限。
        val selfHeal = LiveOcController.buildExclusiveSelfHealScript(entry, caps)
        assertEquals(script, selfHeal)
    }

    @Test
    fun mkdirFallbackUsesAtomicLockPidLivenessAndScriptTimeout() {
        val caps = LiveOcController.HwcLockCapabilities(flock = false, timeout = false)
        val script = LiveOcController.buildExclusiveSelfHealScript(entry, caps)
        assertTrue(script.startsWith("mkdir ${LiveOcController.HWC_LOCK_PATH} 2>/dev/null || {"), script)
        assertTrue(script.contains("kill -0 \"\$pid\""), "必须检查持锁 PID 存活：$script")
        assertTrue(script.contains("stat -c %Y"), script)
        assertTrue(script.contains("rm -rf"), script)
        assertTrue(script.contains("echo \$\$ > ${LiveOcController.HWC_LOCK_PATH}/pid"), "必须写入持锁 PID：$script")
        assertTrue(script.contains("[ \"\$p\" = \"\$\$\" ] && rm -f"), "trap 只删自己的锁（PID 不一致绝不动）：$script")
        assertFalse(script.contains("timeout 25"), "无 timeout 时不应调用不存在的命令")
        assertFalse(script.contains("flock -n"), "无 flock 时不应调用不存在的命令")
    }

    @Test
    fun capabilityProbeUsesCommandV() = withFakeSu("echo FLOCK; echo TIMEOUT") {
        val caps = LiveOcController.probeHwcLockCapabilities()
        assertTrue(caps.flock)
        assertTrue(caps.timeout)
    }

    @Test
    fun concurrentExclusiveScriptsAllowOnlyOneToKillHwc() {
        // 依据：M-2 在宿主 shell 用真实 flock 验证两路并发只有一路进入临界区。
        val lock = File(System.getProperty("java.io.tmpdir"), "opendtbo-hwc-mutex-${System.nanoTime()}.lock")
        val marker = File(System.getProperty("java.io.tmpdir"), "opendtbo-hwc-mutex-${System.nanoTime()}.out")
        val inner = "echo acquired >> '$marker'; sleep 1"
        // 用相同结构但指向临时锁路径，避免触碰真机 /data/local/tmp。
        val scriptA = LiveOcController.buildHwcExclusiveScript(
            inner, LiveOcController.HwcLockCapabilities(true, true),
        ).replace(LiveOcController.HWC_LOCK_PATH, lock.absolutePath)
        val scriptB = scriptA
        try {
            val p1 = ProcessBuilder("sh", "-c", scriptA).redirectErrorStream(true).start()
            Thread.sleep(150)
            val p2 = ProcessBuilder("sh", "-c", scriptB).redirectErrorStream(true).start()
            assertEquals(0, p1.waitFor())
            assertEquals(1, p2.waitFor())
            assertEquals(1, marker.readLines().size)
            // 依据：flock -n 在锁忙时返回 1 且临界区只执行一次；
            // runExclusiveHwcScript 在 flock 路径下已把 exit 1 映射为专门的锁忙文案（见下一用例）。
        } finally {
            lock.delete()
            marker.delete()
        }
    }

    @Test
    fun flockBusyExitOneMapsToDedicatedLockBusyMessage() = withFakeSu("exit 1") {
        LiveOcController.hwcLockCapabilitiesOverride =
            LiveOcController.HwcLockCapabilities(flock = true, timeout = true)
        val result = LiveOcController.runExclusiveHwcScript(
            "for p in \$(pidof vendor.qti.hardware.display.composer-service); do kill \$p; done",
            "重启显示合成服务失败",
        )
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("HWC 互斥锁忙"), "flock -n 锁忙 exit 1 必须映射为锁忙文案：$msg")
        assertTrue(msg.contains("另一方正在重启显示服务（HWC）"), "必须明确另一方在重启 HWC：$msg")
        assertTrue(msg.contains("已跳过本次杀 HWC"), msg)
        assertFalse(msg.contains("重启显示合成服务失败"), "不能落到笼统失败前缀：$msg")
    }

    @Test
    fun mkdirBusyExit71MapsToDedicatedLockBusyMessage() = withFakeSu("exit 71") {
        LiveOcController.hwcLockCapabilitiesOverride =
            LiveOcController.HwcLockCapabilities(flock = false, timeout = false)
        val result = LiveOcController.runExclusiveHwcScript("false", "重启显示合成服务失败")
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("HWC 互斥锁忙"), msg)
        assertTrue(msg.contains("已跳过本次杀 HWC"), msg)
    }

    @Test
    fun mkdirFallbackDoesNotExpireLockWhenHolderPidIsAlive() {
        // 依据：N-1 持锁 PID 存活（kill -0 成功）时，即使 mtime 远超 30s 也判锁忙，绝不 rm -rf 活跃锁。
        val lock = newTempLock()
        val marker = newTempMarker()
        try {
            val holder = ProcessBuilder("sh", "-c", "mkdir $lock; echo \$\$ > $lock/pid; sleep 3").start()
            Thread.sleep(250)
            // 把锁目录 mtime 回拨到 120s 前，模拟持锁 shell 卡死超 30s。
            val touch = ProcessBuilder("touch", "-d", "120 seconds ago", lock.absolutePath).start()
            assertEquals(0, touch.waitFor())
            val script = LiveOcController.buildMkdirFallbackLockScript(
                "echo acquired >> '$marker'", lock.absolutePath,
            )
            val contender = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            val output = contender.inputStream.bufferedReader().readText()
            assertEquals(LiveOcController.HWC_LOCK_BUSY_EXIT, contender.waitFor(), output)
            assertTrue(output.contains("HWC lock busy"), output)
            assertFalse(marker.exists(), "活跃锁不得被误删并进入临界区")
            assertTrue(File(lock, "pid").exists(), "持锁 PID 文件不得被删除")
            assertEquals(0, holder.waitFor())
        } finally {
            cleanup(lock, marker)
        }
    }

    @Test
    fun mkdirFallbackTrapDeletesOnlyOwnLockNotNewHolders() {
        // 依据：N-1 非持锁者（PID 与锁内 PID 不一致）退出时 trap 绝不能删他人锁目录。
        // 用真实子进程直接执行生产 trap 片段，让「非持锁者」跑 trap 并断言新持锁者锁目录完好。
        val lock = newTempLock()
        val marker = newTempMarker()
        try {
            val holder = ProcessBuilder("sh", "-c", "mkdir $lock; echo \$\$ > $lock/pid; sleep 2").start()
            Thread.sleep(200)
            val holderPid = File(lock, "pid").readText().trim()
            assertTrue(holderPid.toIntOrNull() != null)
            // 提取生产脚本中的 trap 定义，在另一个进程（其 $$ != holderPid）注册并立即 EXIT。
            val productionScript = LiveOcController.buildMkdirFallbackLockScript(
                "true", lock.absolutePath,
            )
            val trapStart = productionScript.indexOf("trap '")
            val trapEnd = productionScript.indexOf("EXIT INT TERM;", trapStart) + "EXIT INT TERM;".length
            assertTrue(trapStart > 0 && trapEnd > trapStart, "生产脚本须包含 trap：$productionScript")
            val trapSnippet = productionScript.substring(trapStart, trapEnd)
            val intruder = ProcessBuilder("sh", "-c", "$trapSnippet echo intruder-exit")
                .redirectErrorStream(true).start()
            assertEquals(0, intruder.waitFor(), intruder.inputStream.bufferedReader().readText())
            assertTrue(lock.exists(), "PID 不一致的进程退出时不得删除他人锁目录")
            assertEquals(holderPid, File(lock, "pid").readText().trim(), "他人 PID 文件必须完好")
            assertEquals(0, holder.waitFor())
            // 持锁者用的是裸 sh 命令（无 trap），此处只断言非持锁者未误删他人锁。
        } finally {
            cleanup(lock, marker)
        }
    }

    @Test
    fun mkdirFallbackOnlyCleansStaleLockWhenPidMissingOrInvalidAndOld() {
        // 依据：N-1 仅当 PID 文件缺失/非法或持锁 PID 已死，且 mtime > 30s 才清理并抢占。
        val cases = listOf("missing-pid", "invalid-pid", "dead-pid")
        for (caseName in cases) {
            val lock = newTempLock()
            val marker = newTempMarker()
            try {
                val setup = when (caseName) {
                    "invalid-pid" -> "echo 'not-a-number' > $lock/pid"
                    "dead-pid" -> "echo 999999 > $lock/pid"
                    else -> ""
                }
                val prepare = "mkdir $lock; ${setup.ifBlank { ":" }}; touch -d '120 seconds ago' $lock"
                assertEquals(0, ProcessBuilder("sh", "-c", prepare).start().waitFor())
                val script = LiveOcController.buildMkdirFallbackLockScript(
                    "echo acquired >> '$marker'", lock.absolutePath,
                )
                val proc = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
                val output = proc.inputStream.bufferedReader().readText()
                assertEquals(0, proc.waitFor(), "$setup 应清理陈旧锁并进入临界区：$output")
                assertEquals(listOf("acquired"), marker.readLines())
                assertFalse(lock.exists(), "正常退出后 trap 应清理自己的锁目录")
            } finally {
                cleanup(lock, marker)
            }
        }
    }

    @Test
    fun mkdirFallbackDoesNotCleanRecentLockEvenWithoutPid() {
        // 依据：N-1 PID 文件缺失但 mtime 未超 30s 时按锁忙处理（fail-closed）。
        val lock = newTempLock()
        val marker = newTempMarker()
        try {
            assertEquals(0, ProcessBuilder("mkdir", lock.absolutePath).start().waitFor())
            val script = LiveOcController.buildMkdirFallbackLockScript(
                "echo acquired >> '$marker'", lock.absolutePath,
            )
            val proc = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().readText()
            assertEquals(LiveOcController.HWC_LOCK_BUSY_EXIT, proc.waitFor(), output)
            assertTrue(output.contains("HWC lock busy"), output)
            assertFalse(marker.exists())
            assertTrue(lock.exists())
        } finally {
            cleanup(lock, marker)
        }
    }

    private fun newTempLock(): File =
        File(System.getProperty("java.io.tmpdir"), "opendtbo-mkdir-lock-${System.nanoTime()}.lock")

    private fun newTempMarker(): File =
        File(System.getProperty("java.io.tmpdir"), "opendtbo-mkdir-lock-${System.nanoTime()}.out")

    private fun cleanup(vararg files: File) {
        for (f in files) {
            f.listFiles()?.forEach { it.delete() }
            f.delete()
        }
    }

    private fun <T> withFakeSu(script: String, block: () -> T): T {
        val fakeBin = File(System.getProperty("java.io.tmpdir"), "opendtbo-mutex-su-${System.nanoTime()}")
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
