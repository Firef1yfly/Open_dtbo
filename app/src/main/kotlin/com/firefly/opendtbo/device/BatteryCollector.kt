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

    /**
     * 一次 root 调用批量探测所有候选节点并回读，避免「每个候选路径一次 su -c」造成的
     * 上百次进程创建（首次进入电池页卡顿的主因）。输出格式：每行 `路径\t内容`，
     * 空文件输出 `路径\t`；未找到的路径不输出。返回值按路径索引，行为完全不变。
     */
    private fun probePaths(paths: List<String>): Map<String, String> {
        if (paths.isEmpty() || !isRootAvailable()) return emptyMap()
        val script = buildString {
            for (path in paths) {
                append("if [ -r '$path' ]; then printf '%s\\t' '$path'; cat '$path' 2>/dev/null | tr '\\n' ' '; printf '\\n'; fi; ")
            }
        }
        return su(script).lineSequence().mapNotNull { line ->
            val tab = line.indexOf('\t').takeIf { it > 0 } ?: return@mapNotNull null
            line.substring(0, tab) to line.substring(tab + 1).trim()
        }.toMap()
    }

    private fun resolve(spec: NodeSpec, probed: Map<String, String>): String? =
        spec.paths.firstOrNull { path -> probed.containsKey(path) && !probed[path].isNullOrBlank() }

    /** 读取全部节点，构造分组。必须在 IO 线程调用。 */
    fun collect(): List<Group> {
        val specs = BATTERY_NODES + CHARGING_NODES
        val allPaths = specs.flatMap { it.paths }.distinct()
        val probed = probePaths(allPaths)
        val battery = BATTERY_NODES.map { readNode(it, probed) }
        val charging = CHARGING_NODES.map { readNode(it, probed) }
        // 实时电流中位数采样 5 次：合并为一次 su 调用。
        val currentNode = (battery + charging).firstOrNull { it.key == "current_now" && it.path != null }
        if (currentNode != null) {
            val path = currentNode.path!!
            val samples = su(buildString {
                append("for i in 1 2 3 4 5; do cat '$path' 2>/dev/null; ")
                append("[ \$i -lt 5 ] && sleep 0.05; done")
            }).lineSequence().mapNotNull { it.trim().toLongOrNull() }.sorted().toList()
            if (samples.isNotEmpty()) {
                val median = samples[samples.size / 2].toString()
                return listOf(
                    Group("电池", battery.map { if (it.key == "current_now") it.copy(value = median) else it }),
                    Group("充电", charging.map { if (it.key == "current_now") it.copy(value = median) else it }),
                )
            }
        }
        return listOf(Group("电池", battery), Group("充电", charging))
    }

    /**
     * 读取当前活跃充电协议。必须在 IO 线程调用。
     *
     * 候选路径分两类：power_supply 标准节点与小米私有 qcom-battery 节点。
     * 后者通过 request_vdm_cmd 是否存在来定位实际目录（不同内核挂点不同）。
     */
    fun collectChargeProtocol(): ChargeProtocol {
        if (!isRootAvailable()) return ChargeProtocol(null, null, null, null, null, null)
        // 一次 su 调用完成：定位 power_supply 目录、单次 find 反查小米私有节点挂点、
        // 批量回读所有协议候选路径。输出 `路径\t内容`，避免上百次 su 进程创建。
        val script = """
            for d in /sys/class/power_supply/usb /sys/class/power_supply/battery /sys/class/power_supply/qcom-battmgr-usb; do
                [ -d "${'$'}d" ] && { echo "BASE=${'$'}d"; break; }
            done
            find /sys/devices \( -name request_vdm_cmd -o -name adapter_id -o -name power_max \) 2>/dev/null
            for p in \
                /sys/class/qcom-battery/real_type /sys/class/qcom-battery/adapter_id \
                /sys/class/qcom-battery/adapter_svid /sys/class/qcom-battery/power_max \
                /sys/class/power_supply/battery/charge_type; do
                if [ -r "${'$'}p" ]; then printf 'VAL:%s\t' "${'$'}p"; cat "${'$'}p" 2>/dev/null | tr '\n' ' '; printf '\n'; fi
            done
        """.trimIndent()
        val lines = su(script).lineSequence().map { it.trim() }.toList()
        val usbBase = lines.firstOrNull { it.startsWith("BASE=") }?.removePrefix("BASE=")
        val privateDirs = buildList {
            add("/sys/class/qcom-battery")
            lines.filter { it.startsWith("/sys/devices/") }.forEach { add(it.substringBeforeLast('/')) }
        }.distinct()
        val values = lines.mapNotNull { line ->
            if (!line.startsWith("VAL:")) return@mapNotNull null
            val body = line.removePrefix("VAL:")
            val tab = body.indexOf('\t').takeIf { it > 0 } ?: return@mapNotNull null
            body.substring(0, tab) to body.substring(tab + 1).trim()
        }.toMap().toMutableMap()

        // 私有目录里的 5 个协议字段合并一次批量读取。
        val extraPaths = privateDirs.flatMap { dir ->
            listOf("real_type", "adapter_id", "adapter_svid", "power_max").map { "$dir/$it" }
        } + listOfNotNull(usbBase?.let { "$it/usb_type" }, usbBase?.let { "$it/type" }, usbBase?.let { "$it/charge_type" })
        val extra = probePaths(extraPaths.distinct())
        values.putAll(extra)

        fun readFrom(vararg paths: String): String? = paths.firstOrNull { path ->
            path.isNotBlank() && !path.startsWith("null/") && !values[path].isNullOrBlank()
        }?.let { values[it] }

        fun readPrivate(name: String): String? =
            readFrom(*(privateDirs.map { "$it/$name" }).toTypedArray())

        val realType = readPrivate("real_type")
        val usbType = readFrom("$usbBase/usb_type", "$usbBase/type")
        // charge_type 在 battery 下（快充档位 Trickle/Fast/Taper），不在 usb 下。
        val chargeType = readFrom("/sys/class/power_supply/battery/charge_type", "$usbBase/charge_type")
        // 全 0 的适配器 ID/SVID 与 0W 功率表示"未协商/无意义"，不展示。
        fun meaningfulId(value: String?): String? = value?.takeIf {
            it.isNotBlank() && it.any { c -> c != '0' }
        }
        val adapterId = meaningfulId(readPrivate("adapter_id"))
        val adapterSvid = meaningfulId(readPrivate("adapter_svid"))
        val powerMax = readPrivate("power_max")?.takeIf { it.toLongOrNull()?.let { w -> w > 0 } == true }

        return ChargeProtocol(realType, usbType, chargeType, adapterId, adapterSvid, powerMax)
    }

    /**
     * 运行时温控快照：把 DTS 静态表（wired_thermal 的 15 档）与真机当前状态对照，
     * 用于界面展示「当前温控档位 / 电池温度 / 是否被温控降流」。
     *
     * 全部来自只读 sysfs，不写设备。字段为 null 表示该节点未找到或读取失败。
     */
    data class RuntimeThermal(
        /** 温控表当前档位（0=不施加表限制，1..15 对应 wired_thermal 的行）。 */
        val wiredCtrlLimit: Int?,
        /** 温控表最大档位数（soc:mca_charger_thermal 里由 len/10 决定，通常 15）。 */
        val wiredMaxLevel: Int?,
        /** battery/charge_control_limit 与 cooling device 的当前/最大档位。 */
        val chargeControlLimit: Int?,
        val chargeControlLimitMax: Int?,
        /** 电池温度（°C，battery/temp 是 0.1°C 口径，已换算）。 */
        val batteryTempC: Double?,
        /** 充电 IC/适配器温度（thermal_zone 里 *_therm 的 m°C 口径，已换算）。 */
        val chargerTempC: Double?,
        /** 电池 NTC 温度（batt_therm zone）。 */
        val battNtcTempC: Double?,
        /** PMIC 结温（pm7550ba_tz / pmxr2230_tz，m°C 口径）。 */
        val pmicTempC: Double?,
        /** 是否处于充电态（从 power_supply battery/status 判断）。 */
        val charging: Boolean,
    ) {
        val found: Boolean get() = wiredCtrlLimit != null || batteryTempC != null || chargerTempC != null
    }

    /**
     * 读取运行时温控快照。必须在 IO 线程调用。
     *
     * 路径按 onyx（SM8735）实测值读取；节点不存在时对应字段为 null。
     * 只在一次 su 脚本里批量读取，不写设备。
     */
    fun collectRuntimeThermal(): RuntimeThermal {
        if (!isRootAvailable()) {
            return RuntimeThermal(null, null, null, null, null, null, null, null, false)
        }
        // 输出 KEY=VALUE，一次 su 完成全部读取。
        val script = """
            emit() { if [ -r "${'$'}1" ]; then printf '%s=%s\n' "${'$'}2" "`cat "${'$'}1" 2>/dev/null | tr '\n' ' '`"; fi; }
            emit /sys/devices/platform/soc/soc:mca_charger_thermal/wired_ctrl_limit WIRED_LIMIT
            emit /sys/devices/platform/soc/soc:mca_charger_thermal/wired_chg_curr WIRED_CHG
            emit /sys/class/power_supply/battery/charge_control_limit CCL
            emit /sys/class/power_supply/battery/charge_control_limit_max CCL_MAX
            emit /sys/class/power_supply/battery/temp BATT_TEMP
            emit /sys/class/power_supply/battery/status STATUS
            emit /sys/class/thermal/cooling_device37/type BAT_COOL_TYPE
            emit /sys/class/thermal/cooling_device37/cur_state BAT_COOL_CUR
            emit /sys/class/thermal/cooling_device37/max_state BAT_COOL_MAX
            for z in /sys/class/thermal/thermal_zone*; do
                t=`cat "${'$'}z/type" 2>/dev/null`
                case "${'$'}t" in
                    charger_therm) emit "${'$'}z/temp" CHARGER_TEMP ;;
                    batt_therm) emit "${'$'}z/temp" BATT_NTC_TEMP ;;
                    pm7550ba_tz|pmxr2230_tz) emit "${'$'}z/temp" PMIC_TEMP ;;
                esac
            done
        """.trimIndent()
        // 同名键（如两个 PMIC zone 都记 PMIC_TEMP）保留首次出现，避免被后一个覆盖。
        val values = LinkedHashMap<String, String>()
        su(script).lineSequence().forEach { line ->
            val eq = line.indexOf('=')
            if (eq > 0) values.putIfAbsent(line.substring(0, eq), line.substring(eq + 1).trim())
        }

        fun intOf(key: String): Int? = values[key]?.toIntOrNull()
        fun tempC(key: String): Double? =
            values[key]?.toIntOrNull()?.let { if (it > 250_000 || it < -100_000) null else it / 1000.0 }
        fun battTempC(): Double? =
            values["BATT_TEMP"]?.toIntOrNull()?.let { it / 10.0 }

        val status = values["STATUS"]?.lowercase().orEmpty()
        val charging = status.contains("charging") && !status.contains("discharging") && !status.contains("not")

        return RuntimeThermal(
            wiredCtrlLimit = intOf("WIRED_LIMIT"),
            wiredMaxLevel = values["BAT_COOL_MAX"]?.toIntOrNull()?.let { (it - 1).coerceAtLeast(0) },
            chargeControlLimit = intOf("CCL"),
            chargeControlLimitMax = intOf("CCL_MAX"),
            batteryTempC = battTempC(),
            chargerTempC = tempC("CHARGER_TEMP"),
            battNtcTempC = tempC("BATT_NTC_TEMP"),
            pmicTempC = tempC("PMIC_TEMP"),
            charging = charging,
        )
    }

    private fun readNode(spec: NodeSpec, probed: Map<String, String>): BatteryNode {
        val path = resolve(spec, probed)
        val value = path?.let { probed[it] }.orEmpty()
        return BatteryNode(
            key = spec.key,
            label = spec.label,
            path = path,
            value = value.ifBlank { "未找到" },
            unit = spec.unit,
            writable = false, // 配置类节点已停用；实时状态只读，不再逐个 test -w。
            hint = spec.hint,
        )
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

    /** 统一复用 DeviceInfoCollector 的超时、管道排空与进程树强杀，避免 su 卡住导致页面 IO 协程挂死。 */
    private fun su(vararg args: String): String =
        DeviceInfoCollector.suDetailed(*args).textOrEmpty

    private fun suExit(vararg args: String): Int =
        DeviceInfoCollector.suExit(*args)
}
