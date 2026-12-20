package com.firefly.opendtbo.device

import java.io.File

/**
 * 一个电池/充电 sysfs 节点项：展示名 + 探测到的路径 + 当前值 + 单位 + 是否可写。
 * [path] 为 null 表示设备上没找到这个节点（UI 会显示"未找到"且不可点击）。
 */
data class BatteryNode(
    val key: String,
    val label: String,
    val path: String?,
    val value: String,
    val unit: String = "",
    val writable: Boolean = false,
    val hint: String = "",
)

/**
 * 活跃充电协议快照。
 *
 * 小米没有统一的"协议名"节点，因此组合读取：
 * - real_type：PD / PD_PPS（判断 PD/PPS 协商态）；
 * - usb_type / type：SDP / DCP / CDP / PD / HVDCP3P5 等端口大类；
 * - charge_type：快充档位（Trickle / Fast / Taper，不是协议）；
 * - adapter_id / adapter_svid：充电头身份；
 * - power_max：协商峰值功率（W）。
 */
data class ChargeProtocol(
    val realType: String?,
    val usbType: String?,
    val chargeType: String?,
    val adapterId: String?,
    val adapterSvid: String?,
    val powerMaxWatt: String?,
) {
    /** 人类可读的活跃协议描述。 */
    val summary: String get() = buildString {
        val proto = realType?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            ?: usbType?.takeIf { it.isNotBlank() }
        append(proto ?: "未识别")
        if (!realType.isNullOrBlank() && !usbType.isNullOrBlank() &&
            !realType.equals(usbType, true)
        ) append(" · $usbType")
        val watt = powerMaxWatt?.toLongOrNull()
        if (watt != null && watt > 0) append(" · ${watt}W")
    }

    val found: Boolean get() = listOf(
        realType, usbType, chargeType, adapterId, adapterSvid, powerMaxWatt,
    ).any { !it.isNullOrBlank() }
}

/**
 * 电池与充电节点采集器。
 *
 * 各机型 sysfs 路径差异很大，这里对每一项给出若干常见候选路径（高通 / 小米
 * 电量计 bq / charger 芯片），逐个探测，取第一个存在的。探测不到就返回空路径，
 * 界面显示"未找到"——用户可在真机上把实际路径反馈后再补充候选。
 *
 * 读取/写入都走 root（su），因为多数充电节点普通应用无权访问。
 */
object BatteryCollector {

    /** 分组标题 -> 节点项。 */
    data class Group(val title: String, val nodes: List<BatteryNode>)

    /**
     * 关机电压等"电池关键节点"。这些多为只读展示，但按需求统一做成可点击修改。
     */
    private val BATTERY_NODES = listOf(
        NodeSpec(
            key = "voltage_now", label = "当前电压", unit = "µV",
            paths = listOf(
                "/sys/class/power_supply/battery/voltage_now",
                "/sys/class/power_supply/bms/voltage_now",
            ),
            hint = "电池当前电压（实时状态，只读），单位微伏（µV）", range = 1L..30_000_000L, readOnly = true,
        ),
        NodeSpec(
            key = "voltage_min_design", label = "设计最低电压", unit = "µV",
            paths = listOf("/sys/class/power_supply/battery/voltage_min_design"),
            hint = "设计标称的最低电压，单位 µV", range = 1L..30_000_000L,
        ),
        NodeSpec(
            key = "voltage_empty", label = "sysfs 关机电压", unit = "µV",
            paths = listOf(
                "/sys/class/power_supply/battery/voltage_empty",
                "/sys/class/power_supply/bms/voltage_empty",
                "/sys/class/power_supply/battery/shutdown_voltage",
            ),
            hint = "电量计判空/关机电压，单位 µV。改动可能影响关机与续航", range = 1L..30_000_000L,
        ),
        NodeSpec(
            key = "voltage_full", label = "满电电压", unit = "µV",
            paths = listOf(
                "/sys/class/power_supply/battery/voltage_full",
                "/sys/class/power_supply/battery/charge_full_design",
            ),
            hint = "满电判定电压，单位 µV", range = 1L..30_000_000L,
        ),
        NodeSpec(
            key = "capacity", label = "当前电量", unit = "%",
            paths = listOf(
                "/sys/class/power_supply/battery/capacity",
                "/sys/class/power_supply/bms/capacity",
            ),
            hint = "当前电量百分比（实时状态，只读）", range = 0L..100L, readOnly = true,
        ),
        NodeSpec(
            key = "temp", label = "电池温度", unit = "°C×10",
            paths = listOf(
                "/sys/class/power_supply/battery/temp",
                "/sys/class/power_supply/bms/temp",
            ),
            hint = "电池温度（实时状态，只读），通常是摄氏度 ×10", range = -400L..1000L, readOnly = true,
        ),
        NodeSpec(
            key = "health", label = "电池健康", unit = "",
            paths = listOf(
                "/sys/class/power_supply/battery/health",
                "/sys/class/power_supply/bms/health",
            ),
            hint = "电池健康状态（字符串，只读）", range = 0L..1L, readOnly = true, textNode = true,
        ),
    )

    /** 充电关键节点：电流、电压、功率、温控。 */
    private val CHARGING_NODES = listOf(
        NodeSpec(
            key = "current_now", label = "充电电流", unit = "µA",
            paths = listOf(
                "/sys/class/power_supply/battery/current_now",
                "/sys/class/power_supply/bms/current_now",
            ),
            hint = "即时电流（实时状态，只读），单位 µA（放电时常为负）", range = -20_000_000L..20_000_000L, readOnly = true,
        ),
        NodeSpec(
            key = "input_current_limit", label = "输入电流限制", unit = "µA",
            paths = listOf(
                "/sys/class/power_supply/battery/input_current_limit",
                "/sys/class/power_supply/battery/current_max",
            ),
            hint = "充电输入电流上限，单位 µA", range = 1L..20_000_000L,
        ),
        NodeSpec(
            key = "input_voltage_limit", label = "输入电压限制", unit = "µV",
            paths = listOf(
                "/sys/class/power_supply/battery/input_voltage_limit",
                "/sys/class/power_supply/battery/voltage_max",
            ),
            hint = "充电输入电压上限，单位 µV", range = 1L..30_000_000L,
        ),
        NodeSpec(
            key = "constant_charge_current", label = "恒流充电电流", unit = "µA",
            paths = listOf(
                "/sys/class/power_supply/battery/constant_charge_current_max",
                "/sys/class/power_supply/battery/fast_charge_current",
            ),
            hint = "恒流阶段充电电流，单位 µA", range = 1L..20_000_000L,
        ),
        NodeSpec(
            key = "charge_power", label = "充电功率", unit = "µW",
            paths = listOf(
                "/sys/class/power_supply/battery/power_now",
                "/sys/class/power_supply/battery/charge_power",
            ),
            hint = "即时充电功率（实时状态，只读），单位 µW", range = 0L..100_000_000L, readOnly = true,
        ),
        NodeSpec(
            key = "charge_temp", label = "充电温控", unit = "°C×10",
            paths = listOf(
                "/sys/class/power_supply/battery/charge_temp",
                "/sys/class/power_supply/battery/temp",
            ),
            hint = "充电热限制相关温度，通常是摄氏度 ×10", range = -400L..1000L,
        ),
        NodeSpec(
            key = "charge_enabled", label = "充电开关", unit = "",
            paths = listOf(
                "/sys/class/power_supply/battery/charging_enabled",
                "/sys/class/power_supply/battery/charge_enabled",
            ),
            hint = "是否允许充电（1 允许 / 0 停止）", range = 0L..1L,
        ),
    )

    data class NodeSpec(
        val key: String,
        val label: String,
        val unit: String,
        val paths: List<String>,
        val hint: String,
        val range: LongRange,
        /** 实时状态/测量值，只读展示，不允许修改。 */
        val readOnly: Boolean = false,
        val textNode: Boolean = false,
    )

    private fun resolve(spec: NodeSpec): String? {
        if (!isRootAvailable()) return null
        return spec.paths.firstOrNull { path ->
            suExit("test", "-e", path) == 0 && su("cat", path).isNotBlank()
        }
    }

    /** 读取全部节点，构造分组。必须在 IO 线程调用。 */
    fun collect(): List<Group> = listOf(
        Group("电池", BATTERY_NODES.map(::readNode)),
        Group("充电", CHARGING_NODES.map(::readNode)),
    )

    /**
     * 读取当前活跃充电协议。必须在 IO 线程调用。
     *
     * 候选路径分两类：power_supply 标准节点与小米私有 qcom-battery 节点。
     * 后者通过 request_vdm_cmd 是否存在来定位实际目录（不同内核挂点不同）。
     */
    fun collectChargeProtocol(): ChargeProtocol {
        val usbBase = listOf(
            "/sys/class/power_supply/usb",
            "/sys/class/power_supply/battery",
            "/sys/class/power_supply/qcom-battmgr-usb",
        ).firstOrNull { suExit("test", "-d", it) == 0 }

        // su 把 stderr 合并进 stdout，cat 一个不存在的节点会返回
        // "cat: ... No such file or directory"。必须先探测可读性、再过滤错误文本，
        // 否则会把报错当成协议值显示在界面上。
        fun readFrom(vararg paths: String): String? {
            for (path in paths) {
                if (path.isBlank() || path.startsWith("null/")) continue
                if (suExit("test", "-r", path) != 0) continue
                val value = su("cat", path).trim()
                if (value.isBlank()) continue
                if (value.startsWith("cat:") ||
                    value.contains("No such file", ignoreCase = true) ||
                    value.contains("Permission denied", ignoreCase = true) ||
                    value.contains("Invalid argument", ignoreCase = true)
                ) continue
                return value
            }
            return null
        }

        // 小米私有节点的挂点各机型不同：新版在 /sys/class/qcom-battery，
        // 协商信息在 mca_strategy_pd_auth、功率在 mca_business_charger 等。
        // 用特征节点反查父目录，避免写死某一个路径。
        val privateDirs = buildList {
            add("/sys/class/qcom-battery")
            listOf("request_vdm_cmd", "adapter_id", "power_max").forEach { marker ->
                su("find /sys/devices -name $marker 2>/dev/null")
                    .lineSequence().map { it.trim() }.filter { it.isNotBlank() }
                    .forEach { add(it.substringBeforeLast('/')) }
            }
        }.distinct()

        fun readPrivate(name: String): String? =
            readFrom(*(privateDirs.map { "$it/$name" }).toTypedArray())

        val realType = readPrivate("real_type")
        val usbType = readFrom(
            "$usbBase/usb_type",
            "$usbBase/type",
        )
        // charge_type 在 battery 下（快充档位 Trickle/Fast/Taper），不在 usb 下。
        val chargeType = readFrom(
            "/sys/class/power_supply/battery/charge_type",
            "$usbBase/charge_type",
        )
        // 全 0 的适配器 ID/SVID 与 0W 功率表示"未协商/无意义"，不展示。
        fun meaningfulId(value: String?): String? = value?.takeIf {
            it.isNotBlank() && it.any { c -> c != '0' }
        }
        val adapterId = meaningfulId(readPrivate("adapter_id"))
        val adapterSvid = meaningfulId(readPrivate("adapter_svid"))
        val powerMax = readPrivate("power_max")?.takeIf { it.toLongOrNull()?.let { w -> w > 0 } == true }

        return ChargeProtocol(realType, usbType, chargeType, adapterId, adapterSvid, powerMax)
    }

    private fun readNode(spec: NodeSpec): BatteryNode {
        val path = resolve(spec)
        val value = if (path == null) {
            ""
        } else if (spec.key == "current_now") {
            // 高通电量计的 current_now 符号在不同充电态不自洽（SDP 为正、PD 快充可能为负），
            // 且快充协商/插拔瞬间会吐出异常尖峰。连续采样取中位数滤掉尖峰。
            medianOf(path, times = 5, intervalMs = 50)
        } else {
            su("cat", path).trim()
        }
        val writable = path != null && !spec.readOnly && !spec.textNode &&
            suExit("test", "-w", path!!) == 0
        return BatteryNode(
            key = spec.key,
            label = spec.label,
            path = path,
            value = value.ifBlank { "未找到" },
            unit = spec.unit,
            writable = writable,
            hint = spec.hint,
        )
    }

    /** 多次读取同一节点取中位数，滤掉瞬时尖峰。必须在 IO 线程调用。 */
    private fun medianOf(path: String, times: Int, intervalMs: Long): String {
        val samples = mutableListOf<Long>()
        repeat(times) { i ->
            su("cat", path).trim().toLongOrNull()?.let { samples.add(it) }
            if (i < times - 1) Thread.sleep(intervalMs)
        }
        if (samples.isEmpty()) return ""
        samples.sort()
        return samples[samples.size / 2].toString()
    }

    /** 写入一个节点，返回是否成功。必须在 IO 线程调用。 */
    fun write(node: BatteryNode, value: String): Boolean {
        val path = node.path ?: return false
        if (!node.writable) return false
        // 校验只写数字，避免注入；再走 root 的 `echo value > path`。
        if (value.trim().toLongOrNull() == null) return false
        val code = suExit("echo '$value' > $path")
        return code == 0 && su("cat", path).trim() == value.trim()
    }

    fun specFor(key: String): NodeSpec? = (BATTERY_NODES + CHARGING_NODES).firstOrNull { it.key == key }

    // ---- su helpers (same style as DeviceInfoCollector) ------------------------

    private fun isRootAvailable(): Boolean = su("id").contains("uid=0")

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
