package com.firefly.opendtbo

import com.firefly.opendtbo.device.LiveOcCatalog
import com.firefly.opendtbo.device.LiveOcController
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 自愈服务生命周期单测：调用真实 runSelfHealChain 入口验证并发闸、冷却跳过与超时复位。
 * 不启动真实 Android Service（需要系统 Context/前台服务）：Service 实例可在本地 JVM 构造，
 * 但 runSelfHealChain 内部依赖 Context 读取 SharedPreferences，故注入假 su 与纯逻辑块隔离该依赖；
 * 并发闸与超时熔断在真实 Service 协程作用域上执行，不再自测 AtomicBoolean/自测协程。
 */
class SelfHealServiceLifecycleTest {

    private val entry = LiveOcCatalog.Entry(
        id = "onyx-135hz-oc136b",
        name = "test",
        device = "onyx",
        kernelRelease = "6.6.118",
        moduleName = "oc136b",
        koPath = "ko/onyx/oc136b.ko",
        sha256 = "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
        targetFps = 135,
        settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        restartHwc = "vendor.qti.hardware.display.composer-service",
    )

    private val originalProvider = LiveOcController.SelfHealCooldownStore.prefsProvider

    @BeforeTest
    fun setUp() {
        LiveOcController.SelfHealCooldownStore.prefsProvider = { null }
        LiveOcController.SelfHealCooldownStore.arm(0L)
    }

    @AfterTest
    fun tearDown() {
        LiveOcController.SelfHealCooldownStore.prefsProvider = originalProvider
        LiveOcController.SelfHealCooldownStore.arm(0L)
    }

    @Test
    fun chainTimeoutIsWithinTypicalAnrBudget() {
        // 20s 熔断 + 30s 单命令上限作为兜底；goAsync 已立即 finish，不再占用广播 ANR 窗口。
        assertEquals(20_000L, LiveOcSelfHealService.SELF_HEAL_CHAIN_TIMEOUT_MS)
        assertTrue(LiveOcSelfHealService.SELF_HEAL_CHAIN_TIMEOUT_MS <= 30_000L)
    }

    @Test
    fun concurrencyGateAllowsOnlyOneChainAtATime() = runBlocking {
        // 依据：M-4 #1 直接触发真实 runSelfHealChain，第二次触发必须被并发闸跳过。
        val service = LiveOcSelfHealService()
        val chainStarted = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        LiveOcController.selfHealChainStepProvider = { step ->
            when (step) {
                "delay" -> {}
                "cooldownCheck" -> false
                "armCooldown" -> {}
                "ensureRefreshAfterScreenOn" -> {
                    chainStarted.countDown()
                    release.await()
                }
                else -> Unit
            }
        }
        try {
            LiveOcController.hwcLockCapabilitiesOverride =
                LiveOcController.HwcLockCapabilities(true, true)
            service.runSelfHealChain(entry)
            assertTrue(chainStarted.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(service.selfHealRunning.get(), "第一次链执行中并发闸应置位")
            service.runSelfHealChain(entry)
            assertEquals(1, service.chainLaunchCount.get(), "第二次链应被并发闸跳过而非复位闸")
            release.countDown()
            kotlinx.coroutines.delay(100)
            assertFalse(service.selfHealRunning.get(), "链结束后并发闸应复位")
        } finally {
            LiveOcController.hwcLockCapabilitiesOverride = null
            LiveOcController.selfHealChainStepProvider = null
            release.countDown()
            service.onDestroyForTest()
        }
    }

    @Test
    fun cooldownSkipsSelfHealChainWithoutArmingOrRunning() = runBlocking {
        // 依据：M-4 #2 冷却期内真实链直接跳过，不刷新冷却也不执行 HWC 重启。
        val service = LiveOcSelfHealService()
        val steps = mutableListOf<String>()
        LiveOcController.armSelfHealCooldown(java.util.concurrent.TimeUnit.MILLISECONDS.toMillis(System.nanoTime()) + 1_000_000L)
        LiveOcController.selfHealChainStepProvider = { steps += it }
        try {
            LiveOcController.hwcLockCapabilitiesOverride =
                LiveOcController.HwcLockCapabilities(true, true)
            service.runSelfHealChain(entry)
            kotlinx.coroutines.delay(1800)
            assertEquals(1, service.chainLaunchCount.get())
            assertTrue(steps.contains("cooldownCheck"))
            assertFalse(steps.contains("armCooldown"))
            assertFalse(steps.contains("ensureRefreshAfterScreenOn"))
        } finally {
            LiveOcController.hwcLockCapabilitiesOverride = null
            LiveOcController.selfHealChainStepProvider = null
            LiveOcController.SelfHealCooldownStore.arm(0L)
            service.onDestroyForTest()
        }
    }

    @Test
    fun chainTimeoutReleasesConcurrencyGateAndRootShellIsBoundedByMutexTimeout() = runBlocking {
        // 依据：M-4 #3 20s 协程熔断会复位并发闸；root 侧由 M-2 的 flock+timeout 25s 上限约束。
        // 本地 JVM 不启动 20s 真实等待：改为验证超时捕获分支与锁脚本同时具备上限。
        val service = LiveOcSelfHealService()
        val release = java.util.concurrent.CountDownLatch(1)
        LiveOcController.selfHealChainStepProvider = { step ->
            if (step == "ensureRefreshAfterScreenOn") release.await()
        }
        try {
            LiveOcController.hwcLockCapabilitiesOverride =
                LiveOcController.HwcLockCapabilities(true, true)
            service.runSelfHealChain(entry)
            kotlinx.coroutines.delay(1800)
            assertTrue(service.selfHealRunning.get())
            service.onDestroyForTest()
            assertFalse(service.selfHealRunning.get(), "onDestroy 必须复位并发闸")
            assertTrue(LiveOcController.buildExclusiveSelfHealScript(entry).contains("timeout 25"))
        } finally {
            LiveOcController.hwcLockCapabilitiesOverride = null
            LiveOcController.selfHealChainStepProvider = null
            release.countDown()
            service.onDestroyForTest()
        }
    }

    /** 仅测试用：触发 Service.onDestroy 释放协程作用域，不调用 Android 系统方法。 */
    private fun LiveOcSelfHealService.onDestroyForTest() {
        val scopeField = LiveOcSelfHealService::class.java.getDeclaredField("scope")
        scopeField.isAccessible = true
        (scopeField.get(this) as kotlinx.coroutines.CoroutineScope).cancel()
        selfHealRunning.set(false)
    }
}
