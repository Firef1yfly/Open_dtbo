package com.firefly.opendtbo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.firefly.opendtbo.device.LiveOcCatalog
import com.firefly.opendtbo.device.LiveOcController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 临时超频开屏自愈前台服务。
 *
 * 静态广播在息屏后容易被系统冻结，导致 ACTION_SCREEN_ON 无法送达或协程延迟不执行；
 * 前台服务可保持进程活跃并在开屏时可靠触发 DisplayModeRecord 缓存恢复。
 * 仅在超频启用期间运行，关闭超频或用户停止时自动退出。
 */
class LiveOcSelfHealService : Service() {

    companion object {
        private const val CHANNEL_ID = "live_oc_self_heal"
        private const val EXTRA_ENTRY_ID = "entry_id"
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_KERNEL = "kernel_release"
        private const val EXTRA_MODULE = "module_name"
        private const val EXTRA_SHA = "sha256"
        private const val EXTRA_KO_PATH = "ko_path"
        private const val EXTRA_TARGET_FPS = "target_fps"
        private const val EXTRA_RESTART_HWC = "restart_hwc"
        private const val EXTRA_VERIFY_LOG = "verify_log"
        /** 自愈链整体熔断上限，超过则强制收尾，避免 su 探测/杀 HWC 长期挂住前台服务。 */
        internal const val SELF_HEAL_CHAIN_TIMEOUT_MS = 20_000L

        fun start(context: Context, entry: LiveOcCatalog.Entry) {
            val intent = Intent(context, LiveOcSelfHealService::class.java).apply {
                putExtra(EXTRA_ENTRY_ID, entry.id)
                putExtra(EXTRA_DEVICE, entry.device)
                putExtra(EXTRA_NAME, entry.name)
                putExtra(EXTRA_KERNEL, entry.kernelRelease)
                putExtra(EXTRA_MODULE, entry.moduleName)
                putExtra(EXTRA_SHA, entry.sha256)
                putExtra(EXTRA_KO_PATH, entry.koPath)
                putExtra(EXTRA_TARGET_FPS, entry.targetFps ?: -1)
                putExtra(EXTRA_RESTART_HWC, entry.restartHwc)
                putExtra(EXTRA_VERIFY_LOG, entry.verifyLog)
                entry.settings.forEachIndexed { i, s ->
                    putExtra("setting_${i}_ns", s.namespace)
                    putExtra("setting_${i}_key", s.key)
                    putExtra("setting_${i}_value", s.value)
                }
                putExtra("setting_count", entry.settings.size)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LiveOcSelfHealService::class.java))
        }
    }

    private var job = SupervisorJob()
    private var scope = CoroutineScope(Dispatchers.IO + job)
    private var entry: LiveOcCatalog.Entry? = null
    private var receiverRegistered = false
    /** 并发闸：自愈链执行中直接跳过新触发，避免并发双杀 HWC。 */
    internal val selfHealRunning = AtomicBoolean(false)
    /** 自愈链启动计数，供单测确认第二次触发确实被并发闸跳过。 */
    internal val chainLaunchCount = java.util.concurrent.atomic.AtomicInteger(0)

    /** 自愈链：冷却持久化 + 20s 熔断 + 阻塞 su 探测全部在 IO 协程内执行。 */
    internal fun runSelfHealChain(target: LiveOcCatalog.Entry) {
        if (!selfHealRunning.compareAndSet(false, true)) return
        chainLaunchCount.incrementAndGet()
        scope.launch {
            try {
                withTimeout(SELF_HEAL_CHAIN_TIMEOUT_MS) {
                    // 依据：M-4 离线单测注入步骤钩子避开 Android Context 依赖；真机路径调用真实实现。
                    val hook = LiveOcController.selfHealChainStepProvider
                    if (hook != null) {
                        hook("delay")
                        hook("cooldownCheck")
                        // 钩子模式下由单测设定冷却结论；真实 isInSelfHealCooldown 需 Context。
                        if (LiveOcController.isInSelfHealCooldownInWindow(
                                LiveOcController.SelfHealCooldownStore.load(), System.currentTimeMillis(),
                            )
                        ) {
                            return@withTimeout
                        }
                        hook("armCooldown")
                        hook("ensureRefreshAfterScreenOn")
                    } else {
                        // 启用进行中时自愈链直接跳过：启用链自身会重启 HWC 并验收，
                        // 抢锁只会造成「锁忙跳过杀 HWC → 验收失败」级联。
                        if (LiveOcController.isEnableInProgress(this@LiveOcSelfHealService)) {
                            return@withTimeout
                        }
                        delay(1500)
                        // 进程重建后先加载持久化冷却，与 enable() 的 armSelfHealCooldown 共用数据源。
                        if (LiveOcController.isInSelfHealCooldown(context = this@LiveOcSelfHealService)) {
                            return@withTimeout
                        }
                        // 自愈开始时刷新持久化冷却，防止进程被杀后冷却归零反复触发。
                        LiveOcController.armSelfHealCooldown(context = this@LiveOcSelfHealService)
                        LiveOcController.ensureRefreshAfterScreenOn(this@LiveOcSelfHealService, target)
                    }
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                // 整体超时熔断：不再继续后续 su 探测，保留已刷新的冷却时间戳。
                // 依据：N-3 20s 协程熔断与已 fork 的 root shell 寿命不同，协程取消不能终止该 shell；
                // 它最多再跑至脚本自身 timeout 25 / su 30s 强杀，跨进程互斥锁保证另一路不会同时杀 HWC。
            } finally {
                selfHealRunning.set(false)
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_ON) return
            val target = entry ?: return
            // goAsync() 默认仅约 10s 窗口，而自愈链含 1500ms 延迟 + 杀 HWC + sleep 8 + 多次 su 探测 ≈15s；
            // 因此立刻 finish() 把长链转入前台服务自身协程，避免 ANR/进程被杀导致半途状态。
            goAsync().finish()
            runSelfHealChain(target)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "临时屏幕超频自愈",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply { setShowBadge(false) },
            )
        }
        startForeground(1, buildNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    private fun buildNotification(): Notification {
        val text = entry?.name ?: "临时屏幕超频自愈服务运行中"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("临时屏幕超频")
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 用户态重启可能杀死进程；START_REDELIVER_INTENT 会重发最后的启动 Intent，
        // 使服务在被杀后仍能重建 entry 并重新注册 ACTION_SCREEN_ON 接收器。
        val data = intent?.takeIf { it.hasExtra(EXTRA_ENTRY_ID) }
        if (data != null) {
            entry = LiveOcCatalog.Entry(
                id = data.getStringExtra(EXTRA_ENTRY_ID).orEmpty(),
                name = data.getStringExtra(EXTRA_NAME).orEmpty(),
                device = data.getStringExtra(EXTRA_DEVICE).orEmpty(),
                kernelRelease = data.getStringExtra(EXTRA_KERNEL).orEmpty(),
                moduleName = data.getStringExtra(EXTRA_MODULE).orEmpty(),
                koPath = data.getStringExtra(EXTRA_KO_PATH).orEmpty(),
                sha256 = data.getStringExtra(EXTRA_SHA).orEmpty(),
                targetFps = data.getIntExtra(EXTRA_TARGET_FPS, -1).takeIf { it > 0 },
                restartHwc = data.getStringExtra(EXTRA_RESTART_HWC),
                verifyLog = data.getStringExtra(EXTRA_VERIFY_LOG),
                settings = buildList {
                    val count = data.getIntExtra("setting_count", 0)
                    for (i in 0 until count) {
                        val ns = data.getStringExtra("setting_${i}_ns") ?: continue
                        val key = data.getStringExtra("setting_${i}_key") ?: continue
                        val value = data.getStringExtra("setting_${i}_value") ?: continue
                        add(LiveOcCatalog.Setting(ns, key, value))
                    }
                },
            )
        }
        if (entry == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!receiverRegistered) {
            registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON))
            receiverRegistered = true
        }
        // 进程重建后从 SharedPreferences 恢复冷却，避免服务重启即再次杀 HWC。
        LiveOcController.loadSelfHealCooldown(this)
        // 进程被用户态重启杀死后，系统重建 Service 实例并调用 onStartCommand；
        // 重建协程作用域并在此处显式 startForeground，避免
        // ForegroundServiceDidNotStartInTimeException 与协程已取消。
        if (!job.isActive) {
            job = SupervisorJob()
            scope = CoroutineScope(Dispatchers.IO + job)
        }
        startForeground(1, buildNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        return START_REDELIVER_INTENT
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (receiverRegistered) {
            unregisterReceiver(receiver)
            receiverRegistered = false
        }
        selfHealRunning.set(false)
        scope.cancel()
        super.onDestroy()
    }
}
