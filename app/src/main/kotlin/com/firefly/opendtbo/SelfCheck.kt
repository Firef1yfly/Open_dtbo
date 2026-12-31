package com.firefly.opendtbo

import com.firefly.opendtbo.device.DeviceInfoCollector

/**
 * 欢迎流程第三页的启动自检结果。
 *
 * 每项有一个结果状态：
 * - [PASS]  通过（绿色勾）。
 * - [WARN]  警告（橙色感叹号），不影响继续。
 * - [ERROR] 错误（红色叉），存在任意错误时禁止进入应用。
 */
enum class SelfCheckStatus { PASS, WARN, ERROR }

data class SelfCheckItem(
    val title: String,
    val detail: String,
    val status: SelfCheckStatus,
)

/** 单次自检的完整结果。 */
data class SelfCheckResult(val items: List<SelfCheckItem>) {
    val hasError: Boolean get() = items.any { it.status == SelfCheckStatus.ERROR }
}

/**
 * 以 root 执行启动自检。所有命令都通过 [DeviceInfoCollector] 暴露的 su 通道执行，
 * 避免在非 root 设备上抛异常。
 */
object SelfCheckRunner {

    fun run(): SelfCheckResult {
        val rootItem = checkRoot()
        val dtboItem = checkDtboWritable()
        val deviceItems = checkSupportedDevice()
        val jailbreakItem = checkPersistentRoot()
        return SelfCheckResult(listOf(rootItem, dtboItem) + deviceItems + jailbreakItem)
    }

    private fun checkRoot(): SelfCheckItem {
        val ok = DeviceInfoCollector.isRootAvailable()
        return SelfCheckItem(
            title = "Root 权限",
            detail = if (ok) "已获取 Root 权限" else "未获取 Root 权限，无法继续",
            status = if (ok) SelfCheckStatus.PASS else SelfCheckStatus.ERROR,
        )
    }

    private fun checkDtboWritable(): SelfCheckItem {
        val node = try {
            DeviceInfoCollector.requireDtboNode()
        } catch (e: IllegalStateException) {
            return SelfCheckItem("DTBO 可写性", e.message ?: "槽位无法确定", SelfCheckStatus.ERROR)
        }
        val ro = su("blockdev", "--getro", node)
        return when (ro) {
            "0" -> SelfCheckItem("DTBO 可写性", "当前槽分区可读写（$node）", SelfCheckStatus.PASS)
            "1" -> SelfCheckItem("DTBO 可写性", "当前槽分区为只读（$node）", SelfCheckStatus.ERROR)
            else -> SelfCheckItem("DTBO 可写性", "无法读取分区状态（$node）", SelfCheckStatus.ERROR)
        }
    }

    /**
     * 受支持的设备：分别检查高通平台、小米品牌、HyperOS 4（OS4）。
     * 非高通 → 错误；非小米或非 OS4 → 警告（功能可能受限）。
     */
    private fun checkSupportedDevice(): List<SelfCheckItem> {
        val hardware = su("getprop", "ro.hardware")
        val platform = su("getprop", "ro.board.platform")
        val cpuInfo = su("cat", "/proc/cpuinfo")
        val isQualcomm = listOf(hardware, platform).any { it.contains("qcom", true) } ||
            cpuInfo.contains("qualcomm", true)

        val brand = su("getprop", "ro.product.brand")
        val manufacturer = su("getprop", "ro.product.manufacturer")
        val isXiaomi = listOf(brand, manufacturer).any {
            it.contains("xiaomi", true) || it.contains("redmi", true) || it.contains("poco", true)
        }

        val osVersion = su("getprop", "ro.mi.os.version.name")
            .ifBlank { su("getprop", "ro.miui.ui.version.name") }
        val isOs4 = osVersion.contains("OS4", true)

        val qualcommItem = SelfCheckItem(
            title = "高通平台",
            detail = if (isQualcomm) "已识别高通平台（$hardware）" else "未识别到高通平台，可能不受支持",
            status = if (isQualcomm) SelfCheckStatus.PASS else SelfCheckStatus.ERROR,
        )
        val xiaomiItem = SelfCheckItem(
            title = "小米设备",
            detail = if (isXiaomi) "已识别小米/Redmi 设备（${brand.ifBlank { manufacturer }}）"
                     else "非小米设备，部分功能可能受限",
            status = if (isXiaomi) SelfCheckStatus.PASS else SelfCheckStatus.WARN,
        )
        val osItem = SelfCheckItem(
            title = "系统版本 OS4",
            detail = if (isOs4) "已识别 HyperOS 4（$osVersion）" else "非 OS4 系统，部分功能可能受限",
            status = if (isOs4) SelfCheckStatus.PASS else SelfCheckStatus.WARN,
        )
        return listOf(qualcommItem, xiaomiItem, osItem)
    }

    /** 是否为持久化 Root（KernelSU / Magisk / APatch）。临时 Root 无 /data/adb 持久目录。 */
    fun isPersistentRoot(): Boolean {
        val context = su("id", "-Z")
        return listOf("ksu", "magisk", "apatch").any { marker ->
            context.contains(marker, true) ||
                suExit("test", "-e", "/data/adb/$marker") == 0
        }
    }

    /**
     * 持久化 Root 检查：临时 Root 无法启用完整 DTBO 分区读写，但允许使用临时屏幕超频。
     * 因此该项仍按 ERROR 阻止进入完整模式，欢迎页会提供「仅临时超频」入口。
     */
    private fun checkPersistentRoot(): SelfCheckItem {
        val context = su("id", "-Z")
        val persistent = isPersistentRoot()
        return SelfCheckItem(
            title = "持久化 Root",
            detail = if (persistent) "已检测到持久化 Root（$context）"
                     else "检测到临时 Root：仅可使用临时屏幕超频，DTBO 分区修改与刷入不可用",
            status = if (persistent) SelfCheckStatus.PASS else SelfCheckStatus.ERROR,
        )
    }

    private fun su(vararg args: String): String = try {
        val proc = ProcessBuilder("su", "-c", args.joinToString(" "))
            .redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
        proc.waitFor()
        out
    } catch (_: Exception) {
        ""
    }

    private fun suExit(vararg args: String): Int = try {
        val proc = ProcessBuilder("su", "-c", args.joinToString(" "))
            .redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().use { it.readText() }
        proc.waitFor()
    } catch (_: Exception) {
        -1
    }
}
