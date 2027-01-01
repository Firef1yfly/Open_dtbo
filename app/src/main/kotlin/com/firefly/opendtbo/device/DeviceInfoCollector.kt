package com.firefly.opendtbo.device

import android.os.Build
import android.util.Log
import com.firefly.opendtbo.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A single "label -> value" row shown on the device info page. */
data class InfoEntry(val label: String, val value: String)

/** Collected device information, grouped for display. */
data class DeviceInfo(
    val rootGranted: Boolean,
    val appVersion: String,
    val systemVersion: String,
    val androidVersion: String,
    val kernelVersion: String,
    val fingerprint: String,
    val selinuxStatus: String,
    val dtboWritable: String,
    val deviceCodename: String,
    val activePanel: String,
    /** cmdline 里的原始面板标识（即 dtbo 里的节点名）。 */
    val panelToken: String,
) {
    fun toGroups(): List<Pair<String, List<InfoEntry>>> = listOf(
        "系统" to listOf(
            InfoEntry("系统版本", systemVersion),
            InfoEntry("安卓版本", androidVersion),
            InfoEntry("内核版本", kernelVersion),
            InfoEntry("系统指纹", fingerprint),
        ),
        "安全" to listOf(
            InfoEntry("SELinux 状态", selinuxStatus),
            InfoEntry("dtbo 分区可写", dtboWritable),
        ),
        "设备" to listOf(
            InfoEntry("设备代号", deviceCodename),
            InfoEntry("活跃面板", activePanel),
        ),
    )
}

object DeviceInfoCollector {

    private const val TAG = "[drmko]"
    /** 管理命令默认超时 30s；超时后强杀进程树，避免继承管道写端的子进程导致 readText() 永久阻塞。 */
    const val DEFAULT_SU_TIMEOUT_MS = 30_000L
    /** 日志中保留的输出尾部长度上限，防止 dmesg/cat 大输出刷屏。 */
    private const val LOG_TAIL_LIMIT = 400

    /** su 执行结果：区分正常结束、超时、IO 失败与中断，并保留合并后的 stdout/stderr。 */
    data class SuResult(
        val exitCode: Int,
        val output: String,
        val elapsedMs: Long,
        val outcome: Outcome,
    ) {
        enum class Outcome { OK, TIMEOUT, IO_ERROR, INTERRUPTED }

        val succeeded: Boolean get() = outcome == Outcome.OK && exitCode == 0
        /** 供旧调用点使用的纯文本视图：仅成功时返回输出，失败统一返回空串。 */
        val textOrEmpty: String get() = if (succeeded) output.trim() else ""
    }

    /** 以 root 执行命令并返回退出码（-1 表示执行失败）。供刷入流程做存在性判断。 */
    fun suExitTest(vararg args: String): Int = suExit(*args)

    /** 强杀 su 及其子进程；Process.descendants() 为 API 34+，低版本反射不可用时退化为强杀主进程。 */
    private fun destroyTree(proc: Process) {
        try {
            // Process.descendants() 返回 java.util.stream.Stream<Process>，不是 List。
            val stream = Process::class.java.getMethod("descendants").invoke(proc)
                as? java.util.stream.Stream<*>
            stream?.use { s ->
                s.forEach { (it as? Process)?.destroyForcibly() }
            }
        } catch (_: ReflectiveOperationException) {
            // API 33 无 descendants()，仅强杀主进程。
        }
        proc.destroyForcibly()
    }

    /**
     * 底层 su 执行：合并 stdout/stderr，独立线程排空管道，waitFor 带超时并在超时时强杀进程。
     * 依据：被 kill 的 HWC 子进程或 binder 卡死的 service call 会继承管道写端，
     * 在主线程 readText() 到 EOF 会永久阻塞并使 UI 卡「处理中…」。
     */
    fun suDetailed(
        vararg args: String,
        timeoutMs: Long = DEFAULT_SU_TIMEOUT_MS,
    ): SuResult {
        val command = args.joinToString(" ")
        val start = System.currentTimeMillis()
        val proc = try {
            suProcessLauncher(command)
        } catch (e: IOException) {
            // 仅默认 launcher 的 IOException 代表 su 二进制不可用；测试注入的 launcher 不缓存。
            if (suProcessLauncher === defaultSuProcessLauncher) suUnavailable = true
            val result = SuResult(-1, "", System.currentTimeMillis() - start, SuResult.Outcome.IO_ERROR)
            logSu(command, result, e)
            return result
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            val result = SuResult(-1, "", System.currentTimeMillis() - start, SuResult.Outcome.INTERRUPTED)
            logSu(command, result, e)
            return result
        }
        val output = StringBuilder()
        val reader = Thread({
            val buf = CharArray(2048)
            try {
                proc.inputStream.bufferedReader().use { br ->
                    while (true) {
                        val n = br.read(buf)
                        if (n < 0) break
                        // 逐块追加而非 readText()：超时强杀时也能保留已读到的 stderr/insmod 报错。
                        synchronized(output) { output.append(buf, 0, n) }
                    }
                }
            } catch (_: IOException) {
                // 强杀进程时管道断开属预期，保留已读到的内容。
            }
        }, "su-output-drainer").apply { isDaemon = true }
        reader.start()
        val outcome = try {
            if (proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                // waitFor 可能在管道排空线程读完最后一块前返回，等待 drainer 收尾避免丢输出。
                reader.join(1000)
                SuResult.Outcome.OK
            } else {
                // 先杀 su 及其子进程（Android init 非 cgroup 时 destroyForcibly 只杀直接子进程），
                // 再让 reader 在超时窗口内收尾，避免残留线程与 FD 泄漏。
                destroyTree(proc)
                reader.join(1000)
                SuResult.Outcome.TIMEOUT
            }
        } catch (e: InterruptedException) {
            destroyTree(proc)
            Thread.currentThread().interrupt()
            SuResult.Outcome.INTERRUPTED
        } finally {
            proc.outputStream.close()
            proc.errorStream.close()
            proc.inputStream.close()
        }
        val code = if (outcome == SuResult.Outcome.OK) proc.exitValue() else -1
        val captured = synchronized(output) { output.toString() }
        val result = SuResult(code, captured, System.currentTimeMillis() - start, outcome)
        logSu(command, result, null)
        return result
    }

    /** 进程启动入口；默认走系统 su，单测可替换成假 su 脚本以验证超时与输出保留。 */
    private val defaultSuProcessLauncher: (String) -> Process = { command ->

        ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
    }

    internal var suProcessLauncher: (String) -> Process = defaultSuProcessLauncher

    /** 记录命令、退出码、耗时与输出尾部；管理命令低频执行，逐条记录便于定位 insmod 真实报错。 */
    private fun logSu(command: String, result: SuResult, error: Exception?) {
        if (!BuildConfig.DEBUG) return
        val tail = result.output.trim().takeLast(LOG_TAIL_LIMIT)
        val err = error?.let { " ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        val line = "su cmd=[$command] exit=${result.exitCode} outcome=${result.outcome} " +
            "elapsed=${result.elapsedMs}ms tail=[$tail]$err"
        // 本地 JVM 单测使用 android.jar 桩，Log.d 会抛 "Method d in android.util.Log not mocked"。
        try {
            Log.d(TAG, line)
        } catch (_: RuntimeException) {
            // 仅本地单测环境忽略；真机正常输出。
        }
    }

    /** Executes a command as root via `su -c "<command>"`. Returns exit code, or -1 on failure. */
    internal fun suExit(vararg args: String): Int = suDetailed(*args).exitCode

    /** Executes a command as root via `su -c "<command>"`. Returns empty string on failure. */
    fun su(vararg args: String): String = suDetailed(*args).textOrEmpty

    /** Executes a plain shell command (no root). */
    private fun sh(command: String): String = try {
        val proc = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
        proc.waitFor()
        out
    } catch (_: Exception) {
        ""
    }

    private fun readSysfs(path: String): String = try {
        File(path).bufferedReader().use { it.readText().trim() }
    } catch (_: Exception) {
        ""
    }

    /** 以 root 执行任意命令并返回退出码，供打包/刷入流程复用。 */
    fun suExitCode(vararg args: String): Int = suExit(*args)

    @Volatile
    private var suUnavailable = false

    /** su 二进制不存在或不可执行时短路后续探测，避免每次启动重复 fork 失败进程。 */
    fun suShortCircuited(): Boolean = suUnavailable

    /** 用户手动重检 Root 时清除不可用缓存，重新探测 su。 */
    fun resetSuAvailability() {
        suUnavailable = false
    }

    fun isRootAvailable(): Boolean = !suUnavailable && su("id").contains("uid=0")

    /**
     * Resolves the dtbo partition node of the current slot, e.g.
     * `/dev/block/by-name/dtbo_a` or `/dev/block/by-name/dtbo`.
     *
     * 部分机型（如小米 13 Ultra 等 A/B 分区设备）不设置 `ro.boot.slot_suffix`，
     * 此时按 `ro.boot.slot` / 当前槽探测，并回退到实际存在的 `dtbo_a` / `dtbo_b` 节点；
     * 只有这些都不存在时才退到统一别名 `/dev/block/by-name/dtbo`。
     */
    @Deprecated("改用 requireDtboNode() 交叉确认当前槽；避免按存在性猜测 a/b 槽。")
    fun dtboNode(): String = requireDtboNode()

    private fun legacyDtboNode(): String {
        val slotSuffix = su("getprop", "ro.boot.slot_suffix").trim()
        val slotIndex = su("getprop", "ro.boot.slot").trim()
        val candidates = buildList {
            if (slotSuffix == "_a" || slotSuffix == "_b") add("/dev/block/by-name/dtbo$slotSuffix")
            if (slotIndex == "a" || slotIndex == "b") add("/dev/block/by-name/dtbo_$slotIndex")
            add("/dev/block/by-name/dtbo_a")
            add("/dev/block/by-name/dtbo_b")
            add("/dev/block/by-name/dtbo")
        }
        return candidates.firstOrNull { suExit("test", "-e", it) == 0 }
            ?: "/dev/block/by-name/dtbo"
    }

    /**
     * 交叉确认当前 dtbo 节点：优先 `ro.boot.slot_suffix` / `ro.boot.slot`，
     * 再查 `bootctl get-current-slot`，最后核对 cmdline 的 `androidboot.slot_suffix`。
     * 无法唯一确定时不猜测 a/b 槽，抛异常阻止自动读写分区。
     */
    fun requireDtboNode(): String {
        val suffix = su("getprop", "ro.boot.slot_suffix").trim().let {
            if (it == "_a" || it == "_b") it
            else if (it == "a" || it == "b") "_$it"
            else ""
        }
        val fromBootctl = runCatching {
            su("bootctl", "get-current-slot").trim().lowercase()
        }.getOrDefault("").let { if (it == "0") "_a" else if (it == "1") "_b" else "" }
        val fromCmdline = runCatching {
            Regex("(?:androidboot\\.slot_suffix|slot_suffix)=([ab])")
                .find(su("cat", "/proc/cmdline"))?.groupValues?.getOrNull(1)
                ?.let { "_$it" } ?: ""
        }.getOrDefault("")
        // 交叉确认：所有非空来源必须一致；任一冲突即拒绝自动读写分区。
        val sources = listOf(
            "ro.boot.slot_suffix" to suffix,
            "bootctl" to fromBootctl,
            "cmdline" to fromCmdline,
        ).filter { it.second.isNotEmpty() }
        if (sources.isEmpty()) {
            throw IllegalStateException("无法确定当前槽位（缺少 ro.boot.slot_suffix / bootctl / cmdline），已禁止自动读写分区")
        }
        val distinct = sources.map { it.second }.distinct()
        if (distinct.size > 1) {
            val detail = sources.joinToString(", ") { "${it.first}=${it.second}" }
            throw IllegalStateException("当前槽位多源不一致（$detail），已禁止自动读写分区")
        }
        val agreed = distinct.single()
        val base = agreed.removePrefix("_")
        val candidates = listOf("/dev/block/by-name/dtbo$agreed", "/dev/block/by-name/dtbo_$base")
        return candidates.firstOrNull { suExit("test", "-e", it) == 0 }
            ?: throw IllegalStateException("当前槽位 $agreed 对应的 dtbo 节点不存在，已禁止自动读写分区")
    }

    /** 一次 dtbo 分区读取：来源节点与原始字节（常驻运行内存）。 */
    data class DtboSnapshot(val node: String, val bytes: ByteArray)

    /**
     * 以 root 读取当前槽位的 dtbo 分区，原始字节直接返回到运行内存，不落盘。
     * 供启动时静默读取使用；throws on any failure。
     */
    fun readDtboBytes(node: String = requireDtboNode()): DtboSnapshot {
        // 应用自身无权读块设备；先由 root dd 到中转路径，再流式读回内存。
        val tmp = "/data/local/tmp/dtbo_dump.img"
        val code = suExit("dd", "if=$node", "of=$tmp")
        if (code != 0) throw IllegalStateException("dd failed (exit $code)")
        try {
            // 同样加超时与子进程强杀，避免 cat 挂起时永久阻塞调用线程。
            val pull = ProcessBuilder("su", "-c", "cat $tmp").start()
            val bytesRef = AtomicReference(ByteArray(0))
            val reader = Thread({
                try {
                    bytesRef.set(pull.inputStream.use { it.readBytes() })
                } catch (_: IOException) {
                    // 超时强杀时管道断开，保留已读字节。
                }
            }, "dtbo-pull-drainer").apply { isDaemon = true }
            reader.start()
            val done = try {
                pull.waitFor(DEFAULT_SU_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                destroyTree(pull)
                Thread.currentThread().interrupt()
                throw e
            }
            if (!done) {
                destroyTree(pull)
                reader.join(1000)
                pull.inputStream.close()
                throw IllegalStateException("dtbo copy out timed out (${DEFAULT_SU_TIMEOUT_MS}ms)")
            }
            reader.join(1000)
            pull.inputStream.close()
            val bytes = bytesRef.get()
            if (bytes.isEmpty()) throw IllegalStateException("copy out failed")
            return DtboSnapshot(node, bytes)
        } finally {
            suExit("rm", "-f", tmp)
        }
    }

    /**
     * Dumps the dtbo partition to [targetFile] as root via `dd`.
     * Returns the node the dump came from; throws on any failure.
     * 保留给需要落盘镜像的场景（备份、刷入前备份）。
     */
    /** 从指定节点读取 dtbo；节点必须由调用方确认（如刷入目标槽）。 */
    fun dumpDtbo(targetFile: File, node: String = requireDtboNode()): String {
        val snapshot = readDtboBytes(node)
        targetFile.parentFile?.mkdirs()
        targetFile.writeBytes(snapshot.bytes)
        return snapshot.node
    }

    /**
     * 从 cmdline 里取原始面板标识，例如 `qcom,mdss_dsi_o10u_42_02_0a_dsc_vid`。
     * 这个值就是 dtbo 里的节点名，用于在解包结果里精确定位面板。
     */
    fun parsePanelToken(cmdline: String): String {
        val token = Regex("msm_drm\\.dsi_display0=([^\\s]*)").find(cmdline)?.groupValues?.getOrNull(1)
            ?: return ""
        return token.substringBefore(':').trim()
    }

    /**
     * Active panel, parsed from the kernel cmdline, e.g.
     * `msm_drm.dsi_display0=qcom,mdss_dsi_o10u_42_02_0a_dsc_vid:` ->
     * "xiaomi o10u 42 02 0a video mode dsc dsi fragment@…".
     */
    fun parsePanel(cmdline: String): String {
        val token = Regex("msm_drm\\.dsi_display0=([^\\s]*)").find(cmdline)?.groupValues?.getOrNull(1)
            ?: return "未从 cmdline 读取到面板参数"
        // Humanize: qcom,mdss_dsi_o10u_42_02_0a_dsc_vid: -> strip prefixes, split tokens.
        val body = token
            .substringAfter("dsi_display0=")
            .removePrefix("qcom,")
            .removePrefix("mdss_dsi_")
            .trimEnd(':')
        val parts = body.split("_").filter { it.isNotBlank() }
        if (parts.isEmpty()) return token
        val vendor = "xiaomi"
        val modeToken = parts.lastOrNull { it == "vid" || it == "cmd" || it == "video" }
        val modeText = when (modeToken) {
            "vid", "video" -> "video mode"
            "cmd" -> "command mode"
            else -> null
        }
        val rest = parts.filter { it != modeToken }
        val fragments = rest.filter { it.startsWith("fragment") }
        val core = rest.filter { !it.startsWith("fragment") }
        val builder = StringBuilder(vendor)
        core.forEach { builder.append(' ').append(it) }
        modeText?.let { builder.append(' ').append(it) }
        builder.append(" dsi")
        if (fragments.isNotEmpty()) builder.append(' ').append(fragments.joinToString(" "))
        return builder.toString()
    }

    fun collect(appVersion: String): DeviceInfo {
        val rootGranted = isRootAvailable()
        val cmdline = if (rootGranted) su("cat", "/proc/cmdline") else sh("cat /proc/cmdline")
        val kernel = sh("uname -r").ifBlank {
            readSysfs("/proc/sys/kernel/osrelease")
        }
        val enforce = if (rootGranted) su("cat", "/sys/fs/selinux/enforce") else readSysfs("/sys/fs/selinux/enforce")
        val selinux = when {
            enforce == "1" -> "Enforcing（强制）"
            enforce == "0" -> "Permissive（宽容）"
            sh("getenforce").equals("Enforcing", true) -> "Enforcing（强制）"
            sh("getenforce").equals("Permissive", true) -> "Permissive（宽容）"
            else -> "未知"
        }

        // dtbo writability: prefer current-slot node via root; report na without root.
        val dtboWritable: String = if (!rootGranted) {
            "需要 Root 权限"
        } else {
            val node = try {
                requireDtboNode()
            } catch (_: IllegalStateException) {
                "槽位无法确定"
            }
            if (node == "槽位无法确定") {
                node
            } else {
                val roOut = su("blockdev", "--getro", node)
                when {
                    roOut == "0" -> "可读写（$node）"
                    roOut == "1" -> "只读（$node）"
                    else -> "未知（$node）"
                }
            }
        }

        val fingerprint = Build.FINGERPRINT ?: ""
        val codename = Build.DEVICE ?: ""

        return DeviceInfo(
            rootGranted = rootGranted,
            appVersion = appVersion,
            systemVersion = getSystemVersion(),
            androidVersion = Build.VERSION.RELEASE ?: "",
            kernelVersion = kernel,
            fingerprint = fingerprint,
            selinuxStatus = selinux,
            dtboWritable = dtboWritable,
            deviceCodename = codename,
            activePanel = parsePanel(cmdline),
            panelToken = parsePanelToken(cmdline),
        )
    }

    /** HyperOS / MIUI style version, falling back to build incremental. */
    private fun getSystemVersion(): String {
        val miOs = getSystemProp("ro.mi.os.version.name")
        if (miOs.isNotBlank()) return miOs
        val miui = getSystemProp("ro.miui.ui.version.name")
        if (miui.isNotBlank()) return miui
        return Build.VERSION.INCREMENTAL ?: ""
    }

    /** android.os.SystemProperties is @hide; read it via reflection. */
    private fun getSystemProp(key: String): String = try {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String)?.trim() ?: ""
    } catch (_: Exception) {
        ""
    }
}
