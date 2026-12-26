package com.firefly.opendtbo.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import java.io.File
import java.util.Locale

/**
 * 临时屏幕超频控制器：仅通过现有 root 通道执行 insmod / rmmod 与 settings 命令，
 * 不安装 KSU 模块、不写 /data/adb/modules、不写分区，重启后自动失效。
 *
 * 所有命令用单条 `su -c` 执行，拼接参数前做严格白名单校验，避免注入。
 */
object LiveOcController {

    private const val KO_DIR = "/data/local/tmp"
    private const val TAG = "[drmko]"
    private const val BASELINE_PREFS = "live_oc_baseline"
    private val SAFE_TOKEN = Regex("^[A-Za-z0-9_./=:-]+$")
    private val SAFE_SETTING = Regex("^[A-Za-z0-9_.-]+$")
    private val SAFE_LOG_MARKER = Regex("^[A-Za-z0-9_./=:-]+( [A-Za-z0-9_./=:-]+)*$")
    private val INDEXED_VALUE = Regex("^(\\d+):(.*)$")

    /** KO 是否已在内核中驻留（按 moduleName 判定）。 */
    fun isLoaded(moduleName: String): Boolean {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        val out = DeviceInfoCollector.su("grep", "-q", "^$moduleName ", "/proc/modules; echo $?")
        return out.trim() == "0"
    }

    /** 检查内核日志里是否出现模块加载成功标记（允许空格分隔的词组）。 */
    fun hasVerifyLog(marker: String): Boolean {
        val trimmed = marker.trim()
        if (trimmed.isEmpty() || !SAFE_LOG_MARKER.matches(trimmed)) return false
        val out = DeviceInfoCollector.su("dmesg", "|", "grep", "-q", "'$trimmed'; echo $?")
        return out.trim() == "0"
    }

    /** 实时读取当前显示刷新率（不用 AppState 缓存）。 */
    fun currentRefreshHz(context: Context): Float {
        val display: Display? = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val hz = display?.mode?.refreshRate?.takeIf { it > 0f } ?: display?.refreshRate ?: 0f
        return Math.round(hz * 100f) / 100f
    }

    fun formatHz(hz: Float): String {
        if (hz <= 0f) return "未知"
        val text = if (hz % 1f == 0f) {
            hz.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", hz).trimEnd('0').trimEnd('.')
        }
        return "$text Hz"
    }

    /** 把 App 缓存的 KO 推送到 /data/local/tmp/<moduleName>.ko 并赋予 0644。 */
    fun stageKo(localKo: File, moduleName: String): Result<String> {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        val remote = "$KO_DIR/$moduleName.ko"
        val code = DeviceInfoCollector.suExitCode(
            "cp", localKo.absolutePath, remote, "&&", "chmod", "0644", remote,
        )
        return if (code == 0) Result.success(remote)
        else Result.failure(IllegalStateException("推送模块失败（exit $code）"))
    }

    /** 加载模块：insmod <remote> <insmodParams>。 */
    fun load(remote: String, insmodParams: String): Result<Unit> {
        require(SAFE_TOKEN.matches(remote)) { "模块路径不合法" }
        val params = insmodParams.trim()
        if (params.isNotEmpty()) {
            require(params.split(Regex("\\s+")).all { SAFE_TOKEN.matches(it) }) {
                "模块参数不合法"
            }
        }
        val cmd = if (params.isEmpty()) "insmod $remote" else "insmod $remote $params"
        val code = DeviceInfoCollector.suExitCode(cmd)
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("insmod 失败（exit $code），请查看内核日志"))
    }

    /** 卸载模块。 */
    fun unload(moduleName: String): Result<Unit> {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        val code = DeviceInfoCollector.suExitCode("rmmod", moduleName)
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("rmmod 失败（exit $code）"))
    }

    /** 应用厂商刷新率设置；逐条校验键名与值，至少重复 5 次防止开屏重置。 */
    fun applySettings(settings: List<LiveOcCatalog.Setting>, repeats: Int = 5): Result<Unit> {
        if (settings.isEmpty()) return Result.success(Unit)
        require(repeats in 1..20) { "重复次数超出范围" }
        val commands = settings.map {
            require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
            require(SAFE_SETTING.matches(it.key)) { "设置键名不合法" }
            require(SAFE_SETTING.matches(it.value)) { "设置值不合法" }
            "settings put ${it.namespace} ${it.key} ${it.value}"
        }
        val script = buildString {
            for (i in 0 until repeats) {
                commands.forEach { append(it).append("; ") }
                if (i < repeats - 1) append("sleep 1; ")
            }
        }
        val code = DeviceInfoCollector.suExitCode(script)
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("应用刷新率设置失败（exit $code）"))
    }

    /** 判断当前值是否等于超频目标值（即启用态残留）。 */
    internal fun isResidualValue(current: String, target: String): Boolean {
        val c = current.trim()
        val t = target.trim()
        return c.isNotEmpty() && !c.equals("null", ignoreCase = true) && c == t
    }

    /** 按 settings 列表顺序读取当前值；缺失或 null 返回空字符串。 */
    fun readSettingsValues(settings: List<LiveOcCatalog.Setting>): List<String> {
        if (settings.isEmpty()) return emptyList()
        val commands = settings.map {
            require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
            require(SAFE_SETTING.matches(it.key)) { "设置键名不合法" }
            "settings get ${it.namespace} ${it.key}"
        }
        val script = commands.mapIndexed { index, cmd ->
            "echo \"$index:\$($cmd)\""
        }.joinToString("; ")
        val out = DeviceInfoCollector.su(script)
        val indexed = mutableMapOf<Int, String>()
        out.lineSequence().forEach { line ->
            val m = INDEXED_VALUE.matchEntire(line.trim()) ?: return@forEach
            val idx = m.groupValues[1].toIntOrNull() ?: return@forEach
            indexed[idx] = m.groupValues[2].trim()
        }
        return settings.indices.map { idx ->
            indexed[idx]?.takeIf { !it.equals("null", ignoreCase = true) } ?: ""
        }
    }

    /** 检测厂商刷新率设置是否仍处于超频目标值（即 KO 已卸载但设置残留）。 */
    fun hasResidualSettings(settings: List<LiveOcCatalog.Setting>): Boolean {
        if (settings.isEmpty()) return false
        val values = readSettingsValues(settings)
        return settings.indices.any { i ->
            isResidualValue(values[i], settings[i].value)
        }
    }

    /**
     * 恢复厂商刷新率设置。
     * @param previousValues 启用前读到的原值；为 null 时直接删除全部键。
     */
    fun restoreSettings(
        settings: List<LiveOcCatalog.Setting>,
        previousValues: List<String>? = null,
    ): Result<Unit> {
        if (settings.isEmpty()) return Result.success(Unit)
        val commands = settings.mapIndexed { index, it ->
            require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
            require(SAFE_SETTING.matches(it.key)) { "设置键名不合法" }
            val previous = previousValues?.getOrNull(index)?.trim().orEmpty()
            when {
                previous.isEmpty() || previous.equals("null", ignoreCase = true) ->
                    "settings delete ${it.namespace} ${it.key}"
                SAFE_SETTING.matches(previous) ->
                    "settings put ${it.namespace} ${it.key} $previous"
                else -> "settings delete ${it.namespace} ${it.key}"
            }
        }
        val code = DeviceInfoCollector.suExitCode(commands.joinToString("; "))
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("恢复刷新率设置失败（exit $code）"))
    }

    /** 保存启用前的刷新率设置原值，供关闭时真重启前恢复。 */
    fun saveBaseline(context: Context, settings: List<LiveOcCatalog.Setting>, values: List<String>) {
        val prefs = context.getSharedPreferences(BASELINE_PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            for (i in settings.indices) {
                putString("${settings[i].namespace}/${settings[i].key}", values.getOrNull(i).orEmpty())
            }
            apply()
        }
    }

    /** 读取保存的启用前原值；没有记录时返回空列表（表示按 delete 处理）。 */
    fun loadBaseline(context: Context, settings: List<LiveOcCatalog.Setting>): List<String>? {
        val prefs = context.getSharedPreferences(BASELINE_PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("${settings.firstOrNull()?.namespace}/${settings.firstOrNull()?.key}")) return null
        return settings.map { prefs.getString("${it.namespace}/${it.key}", "").orEmpty() }
    }

    fun clearBaseline(context: Context) {
        context.getSharedPreferences(BASELINE_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** 执行设备重启。 */
    fun rebootDevice(): Result<Unit> {
        val code = DeviceInfoCollector.suExitCode("reboot")
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("重启失败（exit $code）"))
    }

    /** 读取主面板 DRM 模式名列表（如 1280x2772x135vid）。 */
    fun drmModeNames(): List<String> {
        val out = DeviceInfoCollector.su("cat", "/sys/class/drm/card0-DSI-1/modes")
        return out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    /** 统计内核日志中 dsi_display_find_mode 失败次数，用于检测改写后的矛盾态。 */
    fun failedModeErrorCount(): Int {
        val out = DeviceInfoCollector.su("dmesg", "|", "grep", "-c", "'failed to find mode'")
        return out.lineSequence().map { it.trim() }.lastOrNull()?.toIntOrNull() ?: 0
    }

    /** 在限定时间内轮询内核改写成功标记，避免未改写就重启 HWC 制造矛盾态。 */
    fun waitForVerifyLog(marker: String, timeoutMs: Long = 6000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (hasVerifyLog(marker)) return true
            Thread.sleep(200)
        }
        return hasVerifyLog(marker)
    }

    /**
     * 触发一次真实的 120Hz modeset 以激活 OC136 kprobe。
     * 经 1035 先选 60Hz 档再选 120Hz 档，使 dsi_display_set_mode 收到
     * fps=120/clk=1110990000 的源 mode；只有该调用能可靠驱动就地改写。
     */
    fun triggerSourceModeSet(): Result<Unit> {
        val code = DeviceInfoCollector.suExitCode(
            "service call SurfaceFlinger 1035 i32 2; sleep 1; " +
                "service call SurfaceFlinger 1035 i32 0",
        )
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("触发显示模式切换失败（exit $code）"))
    }

    /**
     * 重启 HWC 并在独立 root shell 中等待显示栈重枚举、补写设置。
     * 用户态重启可能杀死 App 进程，因此等待与补写不能放在 App 协程内。
     */
    fun restartHwcAndReapply(entry: LiveOcCatalog.Entry): Result<Unit> {
        val code = DeviceInfoCollector.suExitCode(buildRestartHwcAndReapplyScript(entry))
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("重启显示服务并补写设置失败（exit $code）"))
    }

    /** 重启 HWC，使其重新读取 DRM 模式列表。 */
    fun restartHwc(service: String?): Result<Unit> {
        if (service.isNullOrBlank()) return Result.success(Unit)
        require(SAFE_SETTING.matches(service)) { "服务名不合法" }
        val code = DeviceInfoCollector.suExitCode(
            "for p in \$(pidof $service); do kill \$p; done",
        )
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("重启显示合成服务失败（exit $code）"))
    }

    /**
     * 检查 DisplayManagerService 的 DisplayModeRecord 列表是否包含目标刷新率。
     * 熄屏唤醒后 MIUI/SF 的该缓存可能回退到 120/90/60，与已改写的 DRM 列表脱节。
     */
    fun hasTargetDisplayMode(targetFps: Int): Boolean =
        hasTargetDisplayModeInDump(
            DeviceInfoCollector.su("dumpsys", "display", "|", "grep", "'DisplayModeRecord'"),
            targetFps,
        )

    /** 从 dumpsys display 的 DisplayModeRecord 行判断是否存在目标档，便于离线单测。 */
    internal fun hasTargetDisplayModeInDump(dump: String, targetFps: Int): Boolean =
        Regex("""fps=([0-9.]+)""").findAll(dump).any { match ->
            match.groupValues[1].toFloatOrNull()?.let { it >= targetFps - 5f } == true
        }

    /** 开屏自愈冷却时间，避免用户态重启期间反复触发 HWC 重启。 */
    private const val SELF_HEAL_COOLDOWN_MS = 30_000L
    private var lastSelfHealAt = 0L

    /** 冷却期内返回 true，调用方应跳过本次自愈。 */
    internal fun isInSelfHealCooldown(now: Long = System.currentTimeMillis()): Boolean =
        isInSelfHealCooldownInWindow(lastSelfHealAt, now)

    /** 纯函数形式，便于离线单测冷却窗口边界。 */
    internal fun isInSelfHealCooldownInWindow(lastAt: Long, now: Long): Boolean =
        lastAt > 0L && now - lastAt < SELF_HEAL_COOLDOWN_MS

    /** 构建重启 HWC 后等待并补写设置的独立 root shell 脚本，不依赖 App 进程存活。 */
    internal fun buildRestartHwcAndReapplyScript(
        entry: LiveOcCatalog.Entry,
        repeats: Int = 3,
        waitSeconds: Int = 8,
    ): String {
        require(repeats in 1..20) { "重复次数超出范围" }
        require(waitSeconds in 1..30) { "等待秒数超出范围" }
        val settingsScript = buildString {
            if (entry.settings.isNotEmpty()) {
                val commands = entry.settings.joinToString("; ") {
                    require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
                    require(SAFE_SETTING.matches(it.key) && SAFE_SETTING.matches(it.value)) { "设置不合法" }
                    "settings put ${it.namespace} ${it.key} ${it.value}"
                }
                for (i in 0 until repeats) append(commands).append("; sleep 1; ")
            }
        }
        // 与真机验证通过的恢复时序一致：杀 HWC 后等待 8 秒让显示栈重新枚举，
        // 再连续补写 MIUI 设置（覆盖启动期设置重置）。
        return if (entry.restartHwc.isNullOrBlank()) {
            "sleep $waitSeconds; $settingsScript"
        } else {
            require(SAFE_SETTING.matches(entry.restartHwc)) { "服务名不合法" }
            "for p in \$(pidof ${entry.restartHwc}); do kill \$p; done; " +
                "sleep $waitSeconds; $settingsScript"
        }
    }

    /** 构建开屏自愈的独立 root shell 脚本，便于离线单测验证转义与命令顺序。 */
    internal fun buildSelfHealScript(entry: LiveOcCatalog.Entry): String =
        buildRestartHwcAndReapplyScript(entry)

    /**
     * 开屏自愈：仅在超频激活且 DisplayModeRecord 缓存丢失目标档时才重启 HWC，
     * 避免每次开屏都触发约 30 秒用户态重启。错误计数按本次自愈前后的增量判定，
     * 不受开机以来历史错误影响。
     */
    fun ensureRefreshAfterScreenOn(entry: LiveOcCatalog.Entry): Result<Boolean> = runCatching {
        val targetFps = entry.targetFps ?: return@runCatching false
        if (!isLoaded(entry.moduleName)) return@runCatching false
        if (hasTargetDisplayMode(targetFps)) return@runCatching false
        if (isInSelfHealCooldown()) return@runCatching false
        lastSelfHealAt = System.currentTimeMillis()
        val errorsBefore = failedModeErrorCount()
        // 重启 HWC 会触发 Android 用户态重启，本 App 进程可能被杀，
        // 因此把「等待重启完成 + 补写设置」全部放到独立的 root shell 中，
        // 不依赖 App 协程存活；随后由下一次 ACTION_SCREEN_ON 复核最终状态。
        val code = DeviceInfoCollector.suExitCode(buildSelfHealScript(entry))
        if (code != 0) return@runCatching false
        // 若进程未被杀，直接给出验收结果；被杀时下一次开屏会复核。
        // 用户态重启可能清空 dmesg，因此不以 verifyLog 为硬门槛：
        // DRM 含目标 vid + DisplayModeRecord 恢复目标档 + 无新增 find_mode 错误即为成功。
        val drmOk = drmModeNames().any { it.contains("${targetFps}vid") }
        val errOk = failedModeErrorCount() - errorsBefore <= 2
        drmOk && errOk && hasTargetDisplayMode(targetFps)
    }

    /** 删除中转 KO，避免长期留在 /data/local/tmp。 */
    fun cleanStage(remote: String) {
        if (SAFE_TOKEN.matches(remote)) DeviceInfoCollector.suExitCode("rm", "-f", remote)
    }

    /**
     * 判断启用验收是否通过：DRM 模式含目标档、DisplayModeRecord 已包含目标档、
     * 且无 find_mode 错误风暴。用户态重启会清空 dmesg ring buffer，故不以 verifyLog 为硬门槛；
     * 改写阶段由 waitForVerifyLog 单独确认。
     */
    internal fun isVerificationPassed(
        entry: LiveOcCatalog.Entry,
        baselineErrors: Int,
    ): Boolean {
        val targetFps = entry.targetFps ?: return false
        val drmOk = drmModeNames().any { it.contains("${targetFps}vid") }
        val modeOk = hasTargetDisplayMode(targetFps)
        val errOk = failedModeErrorCount() - baselineErrors <= 2
        return drmOk && modeOk && errOk
    }

    /** 构建一条完整的启用命令脚本，供诊断/日志展示（不执行）。 */
    internal fun describeScript(remote: String, params: String): String =
        listOfNotNull("insmod $remote", params.takeIf { it.isNotBlank() }).joinToString(" ")
}
