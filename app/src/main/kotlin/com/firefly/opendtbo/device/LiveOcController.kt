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
    private val SAFE_TOKEN = Regex("^[A-Za-z0-9_./=:-]+$")
    private val SAFE_SETTING = Regex("^[A-Za-z0-9_.-]+$")

    /** KO 是否已在内核中驻留（按 moduleName 判定）。 */
    fun isLoaded(moduleName: String): Boolean {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        val out = DeviceInfoCollector.su("grep", "-q", "^$moduleName ", "/proc/modules; echo $?")
        return out.trim() == "0"
    }

    /** 检查内核日志里是否出现模块加载成功标记。 */
    fun hasVerifyLog(marker: String): Boolean {
        if (marker.isBlank() || !SAFE_TOKEN.matches(marker)) return false
        val out = DeviceInfoCollector.su("dmesg", "|", "grep", "-q", "'$marker'; echo $?")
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

    /** 恢复厂商刷新率设置到启用前的原值。 */
    fun restoreSettings(settings: List<LiveOcCatalog.Setting>): Result<Unit> {
        if (settings.isEmpty()) return Result.success(Unit)
        val commands = settings.map {
            require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
            require(SAFE_SETTING.matches(it.key)) { "设置键名不合法" }
            "settings delete ${it.namespace} ${it.key}"
        }
        val code = DeviceInfoCollector.suExitCode(commands.joinToString("; "))
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("恢复刷新率设置失败（exit $code）"))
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

    /** 删除中转 KO，避免长期留在 /data/local/tmp。 */
    fun cleanStage(remote: String) {
        if (SAFE_TOKEN.matches(remote)) DeviceInfoCollector.suExitCode("rm", "-f", remote)
    }

    /** 构建一条完整的启用命令脚本，供诊断/日志展示（不执行）。 */
    internal fun describeScript(remote: String, params: String): String =
        listOfNotNull("insmod $remote", params.takeIf { it.isNotBlank() }).joinToString(" ")
}
