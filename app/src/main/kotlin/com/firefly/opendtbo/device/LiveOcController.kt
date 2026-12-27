package com.firefly.opendtbo.device

import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.view.Display
import java.io.File
import java.util.Locale
import java.util.regex.Pattern

/**
 * 临时屏幕超频控制器：仅通过现有 root 通道执行 insmod / rmmod 与 settings 命令，
 * 不安装 KSU 模块、不写 /data/adb/modules、不写分区，重启后自动失效。
 *
 * 所有命令用单条 `su -c` 执行，拼接参数前做严格白名单校验，避免注入。
 */
object LiveOcController {

    private const val KO_DIR = "/data/local/tmp"
    private const val TAG = "[drmko]"
    private const val INSMOD_BIN = "/system/bin/insmod"
    private const val BASELINE_PREFS = "live_oc_baseline"
    private val SAFE_TOKEN = Regex("^[A-Za-z0-9_./=:-]+$")
    private val SAFE_SETTING = Regex("^[A-Za-z0-9_.-]+$")
    private val SAFE_LOG_MARKER = Regex("^[A-Za-z0-9_./=:-]+( [A-Za-z0-9_./=:-]+)*$")
    private val INDEXED_VALUE = Regex("^(\\d+):(.*)$")
    private val SHA_PREFIX = Regex("[0-9a-fA-F]{12,}")
    private val DMESG_ERROR_PATTERN = Regex(
        "drmko|module|insmod|vermagic|symbol|kcfi", RegexOption.IGNORE_CASE,
    )

    /** KO 是否已在内核中驻留（按 /proc/modules 首字段精确比较，避免 moduleName 元字符被当正则）。 */
    fun isLoaded(moduleName: String): Boolean {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        // 依据：catalog moduleName 直接拼进正则会误判，改为按空白分词精确比较首字段。
        return isLoadedInProcModules(DeviceInfoCollector.su("cat", "/proc/modules"), moduleName)
    }

    /** 纯函数形式：按空白分词精确比较 /proc/modules 每行首字段，便于离线单测。 */
    internal fun isLoadedInProcModules(procModules: String, moduleName: String): Boolean =
        procModules.lineSequence().any { line ->
            line.trim().split(Regex("\\s+")).firstOrNull() == moduleName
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

    /** 中转 KO 路径，供推送与失败回滚清理共用。 */
    internal fun stagePath(moduleName: String): String {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        return "$KO_DIR/$moduleName.ko"
    }

    /** 把 App 缓存的 KO 推送到 /data/local/tmp/<moduleName>.ko、赋予 0644，并复核远端 size/sha256。 */
    fun stageKo(localKo: File, moduleName: String, expectedSha256: String? = null): Result<String> {
        val remote = stagePath(moduleName)
        // 路径用单引号包裹，兼容缓存目录中含空格/特殊字符的绝对路径。
        val localPath = localKo.absolutePath.replace("'", "'\\''")
        val push = DeviceInfoCollector.suDetailed(
            "cp", "'$localPath'", remote, "&&", "chmod", "0644", remote,
        )
        if (!push.succeeded) {
            return Result.failure(IllegalStateException(
                "推送模块失败（exit ${push.exitCode}）：${push.output.trim().takeLast(400)}；现场文件 $remote",
            ))
        }
        // 依据：跨 SELinux 域 cp 只看退出码不足以证明落盘字节完整，需复核远端大小与 sha256 前 12 位。
        val check = verifyStagedKo(remote, localKo.length(), expectedSha256)
        return if (check == null) Result.success(remote)
        else Result.failure(IllegalStateException("$check；现场文件 $remote"))
    }

    /** 复核远端中转 KO 的 size 与 sha256；返回错误描述，正常时返回 null。 */
    internal fun verifyStagedKo(
        remote: String,
        expectedSize: Long,
        expectedSha256: String?,
    ): String? {
        require(SAFE_TOKEN.matches(remote)) { "模块路径不合法" }
        val expectedPrefix = expectedSha256?.trim()?.lowercase(Locale.US)
            ?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }?.take(12)
        val probe = if (expectedPrefix != null) {
            "echo SIZE:\$(stat -c %s $remote); echo SHA:\$(sha256sum $remote)"
        } else {
            "echo SIZE:\$(stat -c %s $remote)"
        }
        val res = DeviceInfoCollector.suDetailed(probe)
        if (!res.succeeded) {
            return "推送模块复核失败（exit ${res.exitCode}）：${res.output.trim().takeLast(300)}"
        }
        val sizeLine = res.output.lineSequence().firstOrNull { it.startsWith("SIZE:") }
        val actualSize = sizeLine?.removePrefix("SIZE:")?.trim()?.toLongOrNull()
        if (actualSize == null || actualSize != expectedSize) {
            return "推送模块大小校验失败（期望 $expectedSize 字节，实际 ${actualSize ?: "未知"}）"
        }
        if (expectedPrefix != null) {
            // sha256sum 输出 "<hex>  <path>"；取首个十六进制字段的前 12 位比对 catalog。
            val shaLine = res.output.lineSequence().firstOrNull { it.startsWith("SHA:") }
            val actualPrefix = shaLine?.removePrefix("SHA:")?.trim()
                ?.substringBeforeWhitespace()?.lowercase(Locale.US)?.take(12)
                ?.takeIf { SHA_PREFIX.matches(it) }
            if (actualPrefix == null) {
                return "推送模块 sha256 复核失败：未读到 sha256sum 输出"
            }
            if (actualPrefix != expectedPrefix) {
                return "推送模块 sha256 复核失败（期望 $expectedPrefix…，实际 $actualPrefix…）"
            }
        }
        return null
    }

    private fun String.substringBeforeWhitespace(): String =
        takeWhile { !it.isWhitespace() }

    /** 探测 insmod 绝对路径；不存在时回退 PATH 的 insmod。 */
    internal fun resolveInsmodBinary(): String =
        // 依据：root shell 的 PATH 可能极简，绝对路径消除 exit 127 误报；探测不到时回退 PATH。
        if (DeviceInfoCollector.suExitCode("test", "-x", INSMOD_BIN) == 0) INSMOD_BIN else "insmod"

    /** 构建唯一的 insmod 命令，便于集中替换加载方式（如 ksud insmod）与单测顺序。 */
    internal fun buildInsmodCommand(remote: String, insmodParams: String): String =
        buildInsmodCommandWith(resolveInsmodBinary(), remote, insmodParams)

    /** 离线单测用的纯命令构造器：显式指定二进制路径，避免测试依赖 su 探测。 */
    internal fun buildInsmodCommandWith(
        binary: String,
        remote: String,
        insmodParams: String,
    ): String {
        require(SAFE_TOKEN.matches(remote)) { "模块路径不合法" }
        val params = insmodParams.trim()
        if (params.isNotEmpty()) {
            require(params.split(Regex("\\s+")).all { SAFE_TOKEN.matches(it) }) {
                "模块参数不合法"
            }
        }
        return if (params.isEmpty()) "$binary $remote" else "$binary $remote $params"
    }

    /** 把 insmod 的真实报错、dmesg 关键行与 errno 语义拼成可定位的错误消息。 */
    internal fun formatInsmodFailure(
        result: DeviceInfoCollector.SuResult,
        insmodOutput: String = result.output,
        dmesgLines: List<String> = emptyList(),
    ): String = buildString {
        append("insmod 失败（exit ${result.exitCode}${if (result.outcome != DeviceInfoCollector.SuResult.Outcome.OK) "，${result.outcome}" else ""}）")
        val hint = explainInsmodError(result.exitCode, insmodOutput, dmesgLines)
        if (hint != null) append("：$hint")
        val out = insmodOutput.trim().takeLast(600)
        if (out.isNotEmpty()) append("\ninsmod 输出：$out")
        if (dmesgLines.isNotEmpty()) {
            append("\ndmesg 关键行：\n")
            append(dmesgLines.takeLast(20).joinToString("\n"))
        }
    }

    /** 将 insmod 常见 errno/内核报错映射成人话，便于真机一眼定位分支。 */
    internal fun explainInsmodError(
        exitCode: Int,
        output: String,
        dmesgLines: List<String> = emptyList(),
    ): String? {
        val combined = (output + "\n" + dmesgLines.joinToString("\n")).lowercase(Locale.US)
        return when {
            exitCode == 127 || combined.contains("insmod: not found") ||
                combined.contains("not found") && combined.contains("insmod") ->
                "找不到 insmod：/system/bin/insmod 不存在且 PATH 中也没有 insmod"
            combined.contains("invalid module format") || combined.contains("exec format error") ||
                combined.contains("version magic") || combined.contains("disagrees about version of symbol") ->
                "vermagic / CRC 校验不匹配（KO 与当前内核版本或符号 CRC 不一致，可能与 ksud 放宽校验的差异有关）"
            combined.contains("unknown symbol") ->
                "符号未解析（KO 依赖的内核导出符号在当前内核不存在或未导出）"
            combined.contains("required key not available") ->
                "模块签名强制（内核开启了 CONFIG_MODULE_SIG_FORCE，未签名 KO 被拒）"
            combined.contains("operation not permitted") || combined.contains("permission denied") ->
                "权限 / SELinux 拒绝（检查 su 上下文与 /data/local/tmp 的 SELinux 标签）"
            combined.contains("file exists") ->
                "同名模块已加载（请先 rmmod 后再加载；rmmod 不会回滚就地改写，彻底恢复需重启）"
            else -> null
        }
    }

    /** 抓 dmesg 尾部并过滤模块/加载相关关键行，供 insmod 失败时随错误消息展示。 */
    internal fun collectInsmodDmesg(limit: Int = 200): List<String> {
        val out = DeviceInfoCollector.su("dmesg", "|", "tail", "-n", "$limit")
        return extractInsmodDmesgLines(out)
    }

    /** 纯函数形式：从 dmesg 文本中筛选模块/insmod/vermagic/符号/KCFI 关键行。 */
    internal fun extractInsmodDmesgLines(dmesg: String): List<String> =
        dmesg.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && DMESG_ERROR_PATTERN.containsMatchIn(it) }
            .toList()

    /** 加载模块：insmod <remote> <insmodParams>（insmod 调用点唯一入口）。 */
    fun load(remote: String, insmodParams: String): Result<Unit> {
        val command = buildInsmodCommand(remote, insmodParams)
        val result = DeviceInfoCollector.suDetailed(command)
        if (result.succeeded) return Result.success(Unit)
        // 依据：旧实现丢弃 suDetailed 的输出，只报 exit N；失败时必须带真实报错与 dmesg 关键行。
        val dmesgLines = collectInsmodDmesg()
        return Result.failure(IllegalStateException(formatInsmodFailure(result, result.output, dmesgLines)))
    }

    /** 卸载模块。 */
    fun unload(moduleName: String): Result<Unit> {
        require(SAFE_SETTING.matches(moduleName)) { "模块名不合法" }
        val code = DeviceInfoCollector.suExitCode("rmmod", moduleName)
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("rmmod 失败（exit $code）"))
    }

    /** 构建重复写入厂商刷新率设置的脚本；逐条校验键名与值，至少重复 5 次防止开屏重置。 */
    internal fun buildApplySettingsScript(
        settings: List<LiveOcCatalog.Setting>,
        repeats: Int = 5,
    ): String {
        if (settings.isEmpty()) return ""
        require(repeats in 1..20) { "重复次数超出范围" }
        val commands = settings.map {
            require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
            require(SAFE_SETTING.matches(it.key)) { "设置键名不合法" }
            require(SAFE_SETTING.matches(it.value)) { "设置值不合法" }
            // 值加单引号包裹，避免 shell 对特殊字符二次解释导致写入值失真。
            "settings put ${it.namespace} ${it.key} '${it.value}'"
        }
        return buildString {
            for (i in 0 until repeats) {
                commands.forEach { append(it).append("; ") }
                if (i < repeats - 1) append("sleep 1; ")
            }
        }
    }

    /** 应用厂商刷新率设置。 */
    fun applySettings(settings: List<LiveOcCatalog.Setting>, repeats: Int = 5): Result<Unit> {
        val code = DeviceInfoCollector.suExitCode(buildApplySettingsScript(settings, repeats))
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("应用刷新率设置失败（exit $code）"))
    }

    /**
     * 已知黑屏风险提示（确认弹窗与进行中消息共用）。
     * 依据：B-0 对照 2 已证伪关 AOD 止血（2026-12-27），不改动用户 AOD 设置，仅客观提示风险。
     */
    internal const val BLACK_SCREEN_RISK_NOTICE =
        "已知问题：135Hz 生效期间熄屏/唤醒存在黑屏风险，可能需重启恢复（正在开发 KO 侧修复）"

    /** 通知权限被拒时自愈服务缺席的风险提示（确认弹窗与进行中消息共用）。 */
    internal const val SELF_HEAL_PERMISSION_WARNING =
        "自愈服务未启动（通知权限被拒），熄屏后可能无法自动恢复显示状态"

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

    /** 枚举 DRM DSI modes 并合并去重，兼容不同卡号与接口名。 */
    fun drmModeNames(): List<String> {
        val out = DeviceInfoCollector.su(
            "for f in /sys/class/drm/card*/*DSI*/modes; do [ -r \"\$f\" ] && cat \"\$f\"; done",
        )
        return parseDrmModeNames(out)
    }

    /** 纯函数形式：解析合并后的 modes 文本并去重，便于离线单测。 */
    internal fun parseDrmModeNames(raw: String): List<String> =
        raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()

    /** 只读背光读数，供回滚后复核使用；不可读时返回「未知」。 */
    internal fun readBacklightBrightness(): String =
        DeviceInfoCollector.su("cat", "/sys/class/leds/lcd-backlight/brightness 2>/dev/null")
            .trim().ifEmpty { "未知" }

    /** 统计内核日志中 dsi_display_find_mode 失败次数，用于检测改写后的矛盾态。 */
    fun failedModeErrorCount(): Int {
        val out = DeviceInfoCollector.su("dmesg", "|", "grep", "-c", "'failed to find mode'")
        return out.lineSequence().map { it.trim() }.lastOrNull()?.toIntOrNull() ?: 0
    }

    /**
     * 在限定时间内轮询内核改写成功标记（软证据：用户态重启会清空 dmesg，
     * 看不到改写日志不等于改写失败，最终由四项验收兜底）。
     */
    fun waitForVerifyLog(marker: String, timeoutMs: Long = 6000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (hasVerifyLog(marker)) return true
            Thread.sleep(200)
        }
        return hasVerifyLog(marker)
    }

    /**
     * 息屏/Dozing 态 1035 不足以触发就地改写，追加一次真实背光变化后再试一次 1035。
     * 依据：非 Awake 态跳过兜底，避免在 Dozing 态把屏幕点亮造成困扰，并在报告中注明。
     */
    internal fun buildBacklightFallbackScript(): String =
        "cur=\$(cat /sys/class/leds/lcd-backlight/brightness 2>/dev/null); " +
            "case \"\$cur\" in ''|*[!0-9]*) cur=128;; esac; " +
            "if [ \"\$cur\" -gt 0 ]; then alt=\$((cur - 1)); else alt=1; fi; " +
            "echo \"\$alt\" > /sys/class/leds/lcd-backlight/brightness; " +
            "sleep 1; echo \"\$cur\" > /sys/class/leds/lcd-backlight/brightness; " +
            "sleep 1; service call SurfaceFlinger 1035 i32 2; sleep 1; " +
            "service call SurfaceFlinger 1035 i32 0"

    /** 仅当 dumpsys power 显示 Awake 时执行背光变化兜底，返回跳过原因或执行结果。 */
    fun triggerBacklightFallback(marker: String, timeoutMs: Long = 6000): String? {
        val power = DeviceInfoCollector.su("dumpsys", "power")
        val awake = power.lineSequence().any { it.contains("mWakefulness=Awake") }
        if (!awake) {
            // 依据：Dozing 态不应把屏幕点亮，跳过兜底并在诊断报告注明。
            return "背光兜底已跳过：dumpsys power 非 Awake（息屏/Dozing 态不点亮屏幕）"
        }
        DeviceInfoCollector.suExitCode(buildBacklightFallbackScript())
        return if (waitForVerifyLog(marker, timeoutMs)) null
        else "背光变化兜底后仍未在 ${timeoutMs / 1000}s 内观察到改写日志（dmesg 可能已被清空，以四项验收为准）"
    }

    /**
     * 构建 1035 显式 modeset 脚本（insmod 之后、settings 之前执行）。
     * 经 1035 先选 60Hz 档再选 120Hz 档，使 dsi_display_set_mode 收到
     * fps=120/clk=1110990000 的源 mode，激活 OC136 kprobe 完成就地改写。
     */
    internal fun buildTriggerSourceModeSetScript(): String =
        "service call SurfaceFlinger 1035 i32 2; sleep 1; " +
            "service call SurfaceFlinger 1035 i32 0"

    /** 触发一次真实的 120Hz modeset 以激活 OC136 kprobe。 */
    fun triggerSourceModeSet(): Result<Unit> {
        val code = DeviceInfoCollector.suExitCode(buildTriggerSourceModeSetScript())
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("触发显示模式切换失败（exit $code）"))
    }

    /**
     * 回滚 SF 1035 backdoor：显式切回 120Hz 源档。
     * 1035 后门无法用命令彻底清除，完整复位仍依赖重启设备；此处避免继续驻留改写态。
     */
    internal fun buildRollbackSourceModeSetScript(): String =
        "service call SurfaceFlinger 1035 i32 0"

    fun rollbackSourceModeSet(): Result<Unit> {
        val code = DeviceInfoCollector.suExitCode(buildRollbackSourceModeSetScript())
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("复位显示模式后门失败（exit $code）"))
    }

    /**
     * 重启 HWC 并在独立 root shell 中等待显示栈重枚举、补写设置。
     * 用户态重启可能杀死 App 进程，因此等待与补写不能放在 App 协程内；
     * 依据：脚本带 25s 自身超时上限，防止 binder 卡死无限挂起。
     */
    fun restartHwcAndReapply(entry: LiveOcCatalog.Entry): Result<Unit> =
        runHwcScript(
            buildRestartHwcAndReapplyScript(entry),
            "重启显示服务并补写设置失败",
        )

    /** 重启 HWC，使其重新读取 DRM 模式列表。 */
    fun restartHwc(service: String?): Result<Unit> {
        if (service.isNullOrBlank()) return Result.success(Unit)
        require(SAFE_SETTING.matches(service)) { "服务名不合法" }
        return runHwcScript(
            "for p in \$(pidof $service); do kill \$p; done",
            "重启显示合成服务失败",
        )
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

    /** 判定当前实际渲染帧率是否达到目标档（允许 5Hz 容差）。 */
    fun isRenderRateAtTarget(specs: String, targetFps: Int): Boolean =
        isRenderRateAtTargetInDump(specs, targetFps)

    /** 纯函数形式，便于离线单测 render 帧率判定。 */
    internal fun isRenderRateAtTargetInDump(specs: String, targetFps: Int): Boolean =
        Regex("""render:\s*\(\s*0\.0\s+([0-9.]+)\s*\)""").findAll(specs).any { match ->
            match.groupValues[1].toFloatOrNull()?.let { it >= targetFps - 5f } == true
        }

    /** 读取 mDisplayModeSpecs 中的实际渲染帧率限制。 */
    fun isRenderRateAtTarget(targetFps: Int): Boolean =
        isRenderRateAtTargetInDump(
            DeviceInfoCollector.su("dumpsys", "display", "|", "grep", "'mDisplayModeSpecs='"),
            targetFps,
        )

    /** 自愈冷却持久化键：进程被用户态重启杀死后冷却不得归零，避免反复触发杀 HWC。 */
    internal const val LAST_SELF_HEAL_AT_KEY = "last_self_heal_at"
    private const val SELF_HEAL_PREFS = "live_oc_self_heal_state"

    /** 冷却数据源：内存缓存 + SharedPreferences 持久化；enable() 与自愈服务共用此唯一入口。 */
    internal object SelfHealCooldownStore {
        @Volatile
        private var lastSelfHealAt = 0L

        /** 注入 SharedPreferences 获取器，便于离线单测用假实现覆盖进程重启场景。 */
        internal var prefsProvider: () -> SharedPreferences? = { null }

        fun arm(now: Long) {
            lastSelfHealAt = now
            try {
                prefsProvider()?.edit()?.putLong(LAST_SELF_HEAL_AT_KEY, now)?.apply()
            } catch (_: RuntimeException) {
                // 本地单测 android.jar 桩不可用时退化为仅内存冷却。
            }
        }

        fun load(): Long {
            val persisted = try {
                prefsProvider()?.getLong(LAST_SELF_HEAL_AT_KEY, 0L) ?: 0L
            } catch (_: RuntimeException) {
                0L
            }
            lastSelfHealAt = maxOf(lastSelfHealAt, persisted)
            return lastSelfHealAt
        }

        fun lastAt(): Long = lastSelfHealAt
    }

    /**
     * 进入启用流程的 HWC 重启阶段前刷新自愈冷却入口，
     * 避免与 enable() 的 restartHwc 并发双杀 HWC（冷却期内自愈会直接跳过）。
     */
    internal fun armSelfHealCooldown(now: Long = System.currentTimeMillis(), context: Context? = null) {
        if (context != null) {
            SelfHealCooldownStore.prefsProvider = {
                context.getSharedPreferences(SELF_HEAL_PREFS, Context.MODE_PRIVATE)
            }
        }
        SelfHealCooldownStore.arm(now)
    }

    /** 读取持久化冷却时间戳，供服务重建后恢复冷却。 */
    internal fun loadSelfHealCooldown(context: Context): Long {
        SelfHealCooldownStore.prefsProvider = {
            context.getSharedPreferences(SELF_HEAL_PREFS, Context.MODE_PRIVATE)
        }
        return SelfHealCooldownStore.load()
    }

    /** 冷却期内返回 true，调用方应跳过本次自愈。 */
    internal fun isInSelfHealCooldown(now: Long = System.currentTimeMillis(), context: Context? = null): Boolean {
        if (context != null) loadSelfHealCooldown(context)
        return isInSelfHealCooldownInWindow(SelfHealCooldownStore.load(), now)
    }

    /** 标记启用流程进行中（持久化，跨进程可见）。 */
    internal fun setEnableInProgress(context: Context, inProgress: Boolean) {
        context.getSharedPreferences(SELF_HEAL_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(ENABLE_IN_PROGRESS_KEY, inProgress).apply()
    }

    /** 启用流程是否进行中（开屏自愈链见到即跳过）。 */
    internal fun isEnableInProgress(context: Context): Boolean =
        context.getSharedPreferences(SELF_HEAL_PREFS, Context.MODE_PRIVATE)
            .getBoolean(ENABLE_IN_PROGRESS_KEY, false)

    /** 离线单测注入自愈链步骤钩子；真机路径为 null（由 runSelfHealChain 调用真实实现）。 */
    internal var selfHealChainStepProvider: ((String) -> Unit)? = null

    /** 纯函数形式，便于离线单测冷却窗口边界。 */
    internal fun isInSelfHealCooldownInWindow(lastAt: Long, now: Long): Boolean =
        lastAt > 0L && now - lastAt < SELF_HEAL_COOLDOWN_MS

    /** 启用进行中标记（持久化）：开屏自愈链见到即跳过，避免启用窗口内熄屏/点亮引发自愈与启用并发杀 HWC。 */
    private const val ENABLE_IN_PROGRESS_KEY = "live_oc_enable_in_progress"

    /** HWC 相关 root 脚本自身超时上限（秒）：超时强杀，防 binder 卡死无限挂起。 */
    internal const val HWC_SCRIPT_TIMEOUT_SECONDS = 25

    /** 将含单引号的 shell 脚本安全嵌入 sh -c "..."（转义反斜杠、双引号、$ 与反引号）。 */
    internal fun shellDoubleQuote(script: String): String =
        "\"" + script
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`") + "\""

    /**
     * 在独立 root shell 中执行 HWC 相关脚本（timeout 25s 自身超时上限），不依赖 App 协程存活。
     *
     * 依据（2026-12-27 真机定案）：跨进程 flock/mkdir 互斥层整体移除——「锁忙跳过杀 HWC」
     * 曾导致级联失败（跳过杀 HWC → DRM 模式未重枚举 → 验收失败 → 回滚也跳过 → 135vid 残留），
     * 且真机取证显示锁忙时持锁方为不可见的泄漏脚本树（su 超时后 root 侧脚本未随 su 主进程一起死，
     * API 33 无 Process.descendants，destroyTree 只杀 su 主进程）。
     * 启用与自愈的并发已由「启用进行中」持久化闸、30s 冷却与链内并发闸排除，互斥层非必要；
     * 已验证的成功配方（手动复现与 legacy 启用链）本身无锁。
     */
    internal fun runHwcScript(script: String, failurePrefix: String): Result<Unit> {
        val wrapped = "timeout $HWC_SCRIPT_TIMEOUT_SECONDS sh -c ${shellDoubleQuote(script)}"
        val code = DeviceInfoCollector.suDetailed(wrapped).exitCode
        return if (code == 0) Result.success(Unit)
        else Result.failure(IllegalStateException("$failurePrefix（exit $code）"))
    }

    /**
     * 构建重启 HWC 后等待并补写设置的独立 root shell 脚本，不依赖 App 进程存活。
     * repeats 默认 1：杀 HWC 后 sleep 8s 已覆盖用户态重启窗口，单次补写即可 stick；
     * 晚到的设置重置由页面 refreshStatus 的残留检测兜底（reOpen 时复核重应用）。
     */
    internal fun buildRestartHwcAndReapplyScript(
        entry: LiveOcCatalog.Entry,
        repeats: Int = 1,
        waitSeconds: Int = 8,
    ): String {
        require(repeats in 1..20) { "重复次数超出范围" }
        require(waitSeconds in 1..30) { "等待秒数超出范围" }
        val settingsScript = buildString {
            if (entry.settings.isNotEmpty()) {
                val commands = entry.settings.joinToString("; ") {
                    require(it.namespace in setOf("system", "secure", "global")) { "设置命名空间不合法" }
                    require(SAFE_SETTING.matches(it.key) && SAFE_SETTING.matches(it.value)) { "设置不合法" }
                    // 值加单引号包裹，避免 shell 对特殊字符二次解释导致写入值失真。
                    "settings put ${it.namespace} ${it.key} '${it.value}'"
                }
                for (i in 0 until repeats) append(commands).append("; sleep 1; ")
            }
        }
        // 与真机验证通过的恢复时序一致：杀 HWC 后等待 8 秒让显示栈重新枚举，
        // 再补写一次 MIUI 设置（覆盖启动期设置重置）。
        return if (entry.restartHwc.isNullOrBlank()) {
            "sleep $waitSeconds; $settingsScript"
        } else {
            require(SAFE_SETTING.matches(entry.restartHwc)) { "服务名不合法" }
            "for p in \$(pidof ${entry.restartHwc}); do kill \$p; done; " +
                "sleep $waitSeconds; $settingsScript"
        }
    }

    /**
     * 构建开屏自愈的独立 root shell 脚本，便于离线单测验证转义与命令顺序。
     * 不补发 ACTION_SCREEN_ON：自触发广播会在服务重建后再次触发自愈，
     * 进程死亡后冷却归零形成循环杀 HWC，接收器恢复交由真实亮屏事件驱动。
     */
    internal fun buildSelfHealScript(entry: LiveOcCatalog.Entry): String =
        buildRestartHwcAndReapplyScript(entry)

    /**
     * 开屏自愈：仅在超频激活且 DisplayModeRecord 缓存丢失目标档，
     * 或 render 帧率实际回落到 120 时才重启 HWC。
     *
     * 真机证据：熄屏唤醒后 DisplayModeRecord 可能仍保留 135.0，但
     * mDisplayModeSpecs render:(0,120.0) 且随后 last_bl_level=0 /
     * Command transfer failed 暴涨导致黑屏；因此必须以实际 render 帧率为判据，
     * 不能只看 DisplayModeRecord 缓存。错误计数按本次自愈前后增量判定。
     */
    fun ensureRefreshAfterScreenOn(context: Context, entry: LiveOcCatalog.Entry): Result<Boolean> = runCatching {
        val targetFps = entry.targetFps ?: return@runCatching false
        if (!isLoaded(entry.moduleName)) return@runCatching false
        val modeOk = hasTargetDisplayMode(targetFps)
        val renderOk = isRenderRateAtTarget(targetFps)
        if (modeOk && renderOk) return@runCatching false
        if (isInSelfHealCooldown()) return@runCatching false
        // 启用进行中时自愈绝不抢 HWC 锁：启用链自身会重启 HWC 并验收。
        if (isEnableInProgress(context)) return@runCatching false
        armSelfHealCooldown()
        val errorsBefore = failedModeErrorCount()
        // 重启 HWC 会触发 Android 用户态重启，本 App 进程可能被杀，
        // 因此把「等待重启完成 + 补写设置」全部放到独立的 root shell 中，
        // 不依赖 App 协程存活；随后由下一次 ACTION_SCREEN_ON 复核最终状态。
        // 依据：脚本带 25s 自身超时上限；失败（超时/退出码非 0）返回 false，等下一次开屏复核。
        return@runCatching runHwcScript(
            buildSelfHealScript(entry),
            "开屏自愈重启显示服务失败",
        ).isSuccess
        // 若进程未被杀，直接给出验收结果；被杀时下一次开屏会复核。
        // 用户态重启可能清空 dmesg，因此不以 verifyLog 为硬门槛：
        // DRM 含目标 vid + DisplayModeRecord 恢复目标档 + 无新增 find_mode 错误即为成功。
        val drmOk = drmModeNames().any { it.contains("${targetFps}vid") }
        val errOk = failedModeErrorCount() - errorsBefore <= 2
        drmOk && errOk && hasTargetDisplayMode(targetFps) && isRenderRateAtTarget(targetFps)
    }

    /** 删除中转 KO：仅在用户主动关闭或整链验收通过后调用，失败路径保留现场。 */
    fun cleanStage(remote: String) {
        if (SAFE_TOKEN.matches(remote)) DeviceInfoCollector.suExitCode("rm", "-f", remote)
    }

    /** 汇总一键诊断信息（可复制文本），涵盖内核、root、模块、dmesg、现场文件与 7 项 settings。 */
    fun buildDiagnosticDump(
        entry: LiveOcCatalog.Entry,
        remote: String = stagePath(entry.moduleName),
    ): String {
        require(SAFE_TOKEN.matches(remote)) { "模块路径不合法" }
        val script = buildString {
            append("echo '== uname -r =='; uname -r; ")
            append("echo '== ro.product.device =='; getprop ro.product.device; ")
            append("echo '== su -c id =='; id; ")
            append("echo '== lsmod =='; lsmod | grep -i '${entry.moduleName}'; ")
            append("echo '== dmesg drmko =='; dmesg | grep -iE 'drmko|module|insmod|vermagic|symbol|kcfi' | tail -n 40; ")
            append("echo '== staged ko =='; ls -lZ $remote 2>&1; ")
            append("echo '== modules_disabled =='; cat /proc/sys/kernel/modules_disabled 2>&1; ")
            append("echo '== settings =='; ")
            entry.settings.forEach {
                append("echo '${it.namespace} ${it.key} = '\$(settings get ${it.namespace} ${it.key}); ")
            }
        }
        val root = DeviceInfoCollector.su(script)
        return buildString {
            append("Open_dtbo 诊断信息（${entry.id}）\n")
            append("现场 KO 路径：$remote\n")
            append("insmod 命令：${describeScript(remote, entry.insmodParams)}\n")
            append(root.trim().ifEmpty { "（root 诊断命令无输出，请检查 su 授权）" })
        }
    }

    /** 验收结果及逐项诊断原始读数，失败时输出到 UI/日志以定位未通过的判据。 */
    internal data class VerificationDiagnostic(
        val targetFps: Int,
        val drmOk: Boolean,
        val modeOk: Boolean,
        val renderOk: Boolean,
        val errOk: Boolean,
        val drmModes: List<String>,
        val displayModeRecord: String,
        val displayModeSpecs: String,
        val errorDelta: Int,
        val verifyLog: String,
        val modesReadable: Boolean = true,
        val notes: List<String> = emptyList(),
    ) {
        val passed: Boolean get() = drmOk && modeOk && renderOk && errOk

        /** 逐项布尔与原始读数，供失败提示与日志排障；modes 节点不可读时明确报出而非「未含目标 vid」。 */
        fun formatReport(): String = buildString {
            append("验收未通过(target=${targetFps}Hz): ")
            append("drm=$drmOk, modeRecord=$modeOk, render=$renderOk, findModeErr=$errOk(+$errorDelta); ")
            append("modes=$drmModes, ")
            append("DisplayModeRecord=$displayModeRecord, ")
            append("mDisplayModeSpecs=$displayModeSpecs, ")
            append("verifyLog=$verifyLog")
            if (!modesReadable) append("\nmodes 节点不可读（/sys/class/drm/card*/DSI-*/modes）")
            notes.forEach { append("\n$it") }
        }
    }

    /** 按四项判据与原始读数评估验收结果（纯函数，便于离线单测软化判据）。 */
    internal fun evaluateVerification(
        targetFps: Int,
        modes: List<String>,
        modeRecord: String,
        modeSpecs: String,
        errorDelta: Int,
        verifyLog: String,
        modesReadable: Boolean = true,
        notes: List<String> = emptyList(),
    ): VerificationDiagnostic = VerificationDiagnostic(
        targetFps = targetFps,
        drmOk = targetFps > 0 && modes.any { it.contains("${targetFps}vid") },
        modeOk = targetFps > 0 && hasTargetDisplayModeInDump(modeRecord, targetFps),
        renderOk = targetFps > 0 && isRenderRateAtTargetInDump(modeSpecs, targetFps),
        errOk = errorDelta <= 2,
        drmModes = modes,
        displayModeRecord = modeRecord,
        displayModeSpecs = modeSpecs,
        errorDelta = errorDelta,
        verifyLog = verifyLog,
        modesReadable = modesReadable,
        notes = notes,
    )

    /** 采集四项判据与原始读数（纯读数聚合，便于失败诊断）。 */
    internal fun diagnoseVerification(
        entry: LiveOcCatalog.Entry,
        baselineErrors: Int,
        notes: List<String> = emptyList(),
    ): VerificationDiagnostic {
        val targetFps = entry.targetFps ?: 0
        val modes = drmModeNames()
        val modesReadable = modes.isNotEmpty()
        val modeRecord = DeviceInfoCollector.su("dumpsys", "display", "|", "grep", "'DisplayModeRecord'")
        val modeSpecs = DeviceInfoCollector.su("dumpsys", "display", "|", "grep", "'mDisplayModeSpecs='")
        val errorsNow = failedModeErrorCount()
        val marker = entry.verifyLog
        val verifyLog = if (marker.isNullOrBlank()) {
            ""
        } else {
            val trimmed = marker.trim()
            if (SAFE_LOG_MARKER.matches(trimmed)) {
                DeviceInfoCollector.su("dmesg", "|", "grep", "'$trimmed'")
            } else ""
        }
        return evaluateVerification(
            targetFps = targetFps,
            modes = modes,
            modeRecord = modeRecord,
            modeSpecs = modeSpecs,
            errorDelta = errorsNow - baselineErrors,
            verifyLog = verifyLog,
            modesReadable = modesReadable,
            notes = notes,
        )
    }

    /** 构建一条完整的启用命令脚本，供诊断/日志展示（不执行）。 */
    internal fun describeScript(remote: String, params: String): String =
        buildInsmodCommand(remote, params)

    /**
     * 构建与手动验证一致的启用生效脚本（不执行）：
     * insmod → triggerSourceModeSet(1035) → [verifyLog 软证据] → settings → restartHwc。
     * 改写前禁止下发 135 设置，否则触发 find_mode 失败风暴与闪屏；
     * verifyLog 仅作软证据（用户态重启会清空 dmesg），最终由四项验收兜底。
     */
    internal fun buildEnableSequence(
        entry: LiveOcCatalog.Entry,
        remote: String = "$KO_DIR/${entry.moduleName}.ko",
    ): String = buildList {
        add(buildInsmodCommandWith(INSMOD_BIN, remote, entry.insmodParams))
        add(buildTriggerSourceModeSetScript())
        // 依据：verifyLog 仅作软证据（dmesg 可能被清空），保留检查步骤但不作为硬门槛。
        if (!entry.verifyLog.isNullOrBlank()) add("dmesg | grep -q '${entry.verifyLog.trim()}'")
        add(buildBacklightFallbackScript())
        add(buildApplySettingsScript(entry.settings))
        add(buildRestartHwcAndReapplyScript(entry))
    }.filter { it.isNotBlank() }.joinToString("; ")
}
