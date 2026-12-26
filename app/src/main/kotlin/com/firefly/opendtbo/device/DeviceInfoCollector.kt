package com.firefly.opendtbo.device

import android.os.Build
import java.io.File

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

    /** 以 root 执行命令并返回退出码（-1 表示执行失败）。供刷入流程做存在性判断。 */
    fun suExitTest(vararg args: String): Int = suExit(*args)

    /** Executes a command as root via `su -c "<command>"`. Returns exit code, or -1 on failure. */
    private fun suExit(vararg args: String): Int = try {
        val command = args.joinToString(" ")
        val proc = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().use { it.readText() } // drain to avoid blocking
        proc.waitFor()
    } catch (_: Exception) {
        -1
    }

    /** Executes a command as root via `su -c "<command>"`. Returns empty string on failure. */
    private fun su(vararg args: String): String = try {
        val command = args.joinToString(" ")
        val proc = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
        proc.waitFor()
        out
    } catch (_: Exception) {
        ""
    }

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

    fun isRootAvailable(): Boolean = su("id").contains("uid=0")

    /**
     * Resolves the dtbo partition node of the current slot, e.g.
     * `/dev/block/by-name/dtbo_a` or `/dev/block/by-name/dtbo`.
     *
     * 部分机型（如小米 13 Ultra 等 A/B 分区设备）不设置 `ro.boot.slot_suffix`，
     * 此时按 `ro.boot.slot` / 当前槽探测，并回退到实际存在的 `dtbo_a` / `dtbo_b` 节点；
     * 只有这些都不存在时才退到统一别名 `/dev/block/by-name/dtbo`。
     */
    fun dtboNode(): String {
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

    /** 一次 dtbo 分区读取：来源节点与原始字节（常驻运行内存）。 */
    data class DtboSnapshot(val node: String, val bytes: ByteArray)

    /**
     * 以 root 读取当前槽位的 dtbo 分区，原始字节直接返回到运行内存，不落盘。
     * 供启动时静默读取使用；throws on any failure。
     */
    fun readDtboBytes(): DtboSnapshot {
        val node = dtboNode()
        // 应用自身无权读块设备；先由 root dd 到中转路径，再流式读回内存。
        val tmp = "/data/local/tmp/dtbo_dump.img"
        val code = suExit("dd", "if=$node", "of=$tmp")
        if (code != 0) throw IllegalStateException("dd failed (exit $code)")
        try {
            val pull = ProcessBuilder("su", "-c", "cat $tmp").start()
            val bytes = try {
                pull.inputStream.use { it.readBytes() }
            } finally {
                pull.waitFor()
                pull.destroy()
            }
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
    fun dumpDtbo(targetFile: File): String {
        val snapshot = readDtboBytes()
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
            val node = dtboNode()
            val roOut = su("blockdev", "--getro", node)
            when {
                roOut == "0" -> "可读写（$node）"
                roOut == "1" -> "只读（$node）"
                else -> "未知（$node）"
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
