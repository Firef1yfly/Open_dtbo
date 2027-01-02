package com.firefly.opendtbo.device

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * 关机电压在 dtbo 里的位置：节点路径 + 属性名 + 当前原始值（u32）。
 * 同一含义可能出现在多个节点（如 mca_qcom_subpmic_proxy 的 qcom,shutdown-voltage
 * 与 strategy-fg 的 vcutoff_sw/vcutoff_fw），全部列出以便统一改写。
 */
data class ShutdownVoltageProp(
    val node: String,
    val name: String,
    val value: Long,
)

/** 关机电压读取结果。 */
data class ShutdownVoltageInfo(
    val props: List<ShutdownVoltageProp>,
) {
    /** 是否读到至少一个可改属性。 */
    val found: Boolean get() = props.isNotEmpty()

    /** 主要展示值：优先 mca_qcom_subpmic_proxy 的 shutdown-voltage。 */
    val primary: ShutdownVoltageProp? get() =
        props.firstOrNull { it.name == "qcom,shutdown-voltage" } ?: props.firstOrNull()
}

/** 充电功率/电流/温控 u32 属性的语义单位。 */
enum class ChargeUnit {
    MILLIWATT,  // 毫瓦（quick_charge.max_power）
    WATT,       // 瓦（protocol_pd_class.max_power，协商声明值）
    MILLIAMP,   // 毫安（单值电流限制）
    CELSIUS,    // 摄氏度
    TABLE,      // 温控电流表（15 档×10 列）
    CURRENT_ARRAY, // 电流数组（如 div_max_curr 3 元素 mA），定长就地改写
}

/**
 * 充电策略里一个可改的 u32 属性：节点路径 + 属性名 + 当前值 + 单位。
 * [key] 作为补丁定位符，打包时按它精确匹配，避免同名属性被一改全改。
 * 数组类属性（如 wired_thermal）用 [values] 保存全部 u32，[value] 恒为 -1。
 */
data class ChargeProp(
    val node: String,
    val name: String,
    val value: Long,
    val unit: ChargeUnit,
    /** 界面分组：功率上限 / 协议电流 / 温度保护。 */
    val group: ChargeGroup,
    /** 数组类属性的全部 u32 值；单值属性为空。 */
    val values: List<Long> = emptyList(),
) {
    val key: String get() = "$node|$name"
    /** 数组类属性（温控表 / 电流数组）都用 values 保存全部 u32，需弹多值输入窗。 */
    val isArray: Boolean get() = unit == ChargeUnit.TABLE || unit == ChargeUnit.CURRENT_ARRAY
    /** 兼容旧调用：是否走表格输入弹窗。 */
    val isTable: Boolean get() = isArray

    /** 友好展示名。 */
    val label: String get() = LABELS[name] ?: name

    /** 原始值 + 人类可读换算。 */
    fun display(): String = when (unit) {
        ChargeUnit.MILLIWATT -> "$value mW (%.1f W)".format(value / 1000.0)
        ChargeUnit.WATT -> "$value W（协商声明值）"
        ChargeUnit.MILLIAMP -> "$value mA"
        ChargeUnit.CELSIUS -> "$value °C"
        ChargeUnit.TABLE -> "温控电流表 ${values.size} 项（${values.size / 10} 档×10 列）"
        ChargeUnit.CURRENT_ARRAY -> "电流数组 ${values.size} 项：${values.joinToString("/")} mA"
    }

    /** 把人类可读数值换算回 u32 原始值。 */
    fun toRaw(human: Double): Long = when (unit) {
        ChargeUnit.MILLIWATT -> (human * 1000).toLong()
        ChargeUnit.WATT, ChargeUnit.MILLIAMP, ChargeUnit.CELSIUS -> human.toLong()
        ChargeUnit.TABLE, ChargeUnit.CURRENT_ARRAY -> human.toLong()
    }

    /** 输入提示：单位与推荐范围。 */
    val hint: String get() = when (unit) {
        ChargeUnit.MILLIWATT -> "输入功率上限，单位 mW（如 67000 = 67W），也支持带小数点的 W（如 67）"
        ChargeUnit.WATT -> "这是充电头协商的功率声明值（如 90），改它通常不会改变实际充电速度；真正的限流请改下方电流项。单位 W。"
        ChargeUnit.MILLIAMP -> "输入电流上限，单位 mA（如 3000 = 3A）"
        ChargeUnit.CELSIUS -> "输入温度阈值，单位 °C（如 45）"
        ChargeUnit.TABLE -> "温控电流表：共 ${values.size} 个十进制 mA 值，空格分隔。必须保持 ${values.size} 个不变。每 10 个为一组（电压-温度档），请勿随意改动顺序。"
        ChargeUnit.CURRENT_ARRAY -> "分流电流数组：共 ${values.size} 个十进制 mA 值，空格分隔。必须保持 ${values.size} 个不变。这是决定实际充电速度的关键项，改动前请了解双电芯分流含义。"
    }

    companion object {
        val LABELS = mapOf(
            "max_power" to "协商功率声明值",
            "in_sdp" to "SDP 输入电流上限",
            "in_dcp" to "DCP 输入电流上限",
            "in_cdp" to "CDP 输入电流上限",
            "in_hvdcp" to "HVDCP 输入电流上限",
            "in_hvdcp3" to "HVDCP3 输入电流上限",
            "in_hvdcp3p5" to "HVDCP3+ 输入电流上限",
            "in_pd" to "PD 输入电流上限",
            "in_float" to "悬浮充电输入电流上限",
            "qc3_max_ibus_limit" to "QC3.0 输入电流上限",
            "qc3p5_max_ibus_limit" to "QC3+ 输入电流上限",
            "qc3_ibat_max_limit" to "QC3.0 电池电流上限",
            "qc3p5_ibat_max_limit" to "QC3+ 电池电流上限",
            "div_max_curr" to "分流最大电流数组",
            "div_single_curr" to "单路最大电流数组",
            "die_temp_max" to "充电 IC 温度上限",
            "adp_temp_max" to "适配器温度上限",
            "ffc_temp_low" to "FFC 快充最低温度",
            "ffc_temp_high" to "FFC 快充最高温度",
            "wired_thermal" to "有线充电温控表",
        )
    }
}

/** 充电属性分组。 */
enum class ChargeGroup { POWER, CURRENT, TEMPERATURE }


/** 充电功率/温控属性读取结果。 */
data class ChargeInfo(
    val props: List<ChargeProp>,
) {
    val found: Boolean get() = props.isNotEmpty()
    fun byKey(key: String): ChargeProp? = props.firstOrNull { it.key == key }
    fun byGroup(group: ChargeGroup): List<ChargeProp> = props.filter { it.group == group }
}

/** 面板上可调的三类数值。 */
data class PanelTuning(
    /** 面板节点路径，例如 `/fragment@113/__overlay__/qcom,mdss_dsi_o10u_42_02_0a_dsc_vid`。 */
    val panelNode: String,
    val panelName: String,
    /** 动态刷新率档位（`qcom,dsi-supported-dfps-list`）；该面板未声明时为空。 */
    val dfps: List<Int>,
    /** 最高刷新率（`qcom,mdss-dsi-panel-framerate`）。 */
    val framerate: Int,
    /** 面板频率（`qcom,mdss-dsi-panel-clockrate`，单位 Hz）。 */
    val clockrate: Long,
    /** 面板分辨率，仅用于展示。 */
    val width: Int,
    val height: Int,
    /** 是否声明了 DFPS 属性（区分「无此属性」与「属性为空」）。 */
    val hasDfpsProp: Boolean = false,
    /** 同面板下各 timing 子节点的帧率（按节点名排序），多 timing 面板用于指定目标。 */
    val timingRates: List<PanelTiming> = emptyList(),
) {
    val clockrateMhz: Int get() = if (clockrate > 0) (clockrate / 1_000_000).toInt() else 0
}

/** 面板下的一个 timing 子节点（不同刷新率/时序对应不同子节点）。 */
data class PanelTiming(
    val node: String,
    val framerate: Int,
    val clockrate: Long,
) {
    val label: String get() = "${node.substringAfterLast('/')} · ${framerate}Hz"
}

/** 修改后的候选值；null 表示保持原值。 */
data class PanelPatch(
    val dfps: List<Int>? = null,
    val framerate: Int? = null,
    val clockrate: Long? = null,
    /** 多 timing 面板上要改写的 timing 节点路径；null 表示自动选最高帧率的 timing。 */
    val timingNode: String? = null,
    /** 关机电压目标值（原始 u32，单位 mV，如 0x9c4=2500mV=2.5V）；null 表示不改。 */
    val shutdownVoltage: Long? = null,
    /**
     * 充电功率/温控改写：key（"节点路径|属性名"）-> 目标 u32 原始值。
     * 用 key 精确定位，避免同名 max_power 被一改全改。
     */
    val chargeValues: Map<String, Long> = emptyMap(),
    /** 数组类充电属性改写：key -> 新的 u32 列表（长度必须与原值一致）。 */
    val chargeTables: Map<String, List<Long>> = emptyMap(),
    /**
     * 曲线类充电属性改写（temp_para 引用的 normal_para 与 ffc_para 系列等 NUL 分隔字符串属性）：
     * key（"节点路径|属性名"）-> 新的曲线点（每点 电压mV 最大电流mA 最小电流mA）。
     * 改写时要求新点数量与原曲线点数量一致（等长原位改写，长度不变）。
     */
    val chargeCurves: Map<String, List<ChargeCurvePoint>> = emptyMap(),
) {
    val isEmpty: Boolean get() =
        dfps == null && framerate == null && clockrate == null && timingNode == null &&
            shutdownVoltage == null && chargeValues.isEmpty() && chargeTables.isEmpty() &&
            chargeCurves.isEmpty()
}

/** 打包结果。 */
data class PackResult(
    val output: String,
    val sizeBytes: Long,
    /** AVB 摘要是否已重算（仅无签名的镜像可重算）。 */
    val avbResealed: Boolean,
    /** 说明文字，用于界面展示。 */
    val detail: String,
)

/**
 * 在 dtbo 镜像里定位当前活跃面板，并改写它的刷新率相关属性。
 *
 * 所有可调属性都是长度固定的 u32（dfps 列表是 N 个 u32，N 不变时长度不变），
 * 因此可以就地改写字节，不需要重建整棵设备树。
 */
object DtboEditor {

    private const val DT_TABLE_MAGIC = 0xd7b7ab1e.toInt()
    private const val FDT_MAGIC = 0xd00dfeed.toInt()

    private const val FDT_BEGIN_NODE = 1
    private const val FDT_END_NODE = 2
    private const val FDT_PROP = 3
    private const val FDT_NOP = 4
    private const val FDT_END = 9

    private const val PROP_DFPS = "qcom,dsi-supported-dfps-list"
    private const val PROP_FRAMERATE = "qcom,mdss-dsi-panel-framerate"
    private const val PROP_CLOCKRATE = "qcom,mdss-dsi-panel-clockrate"
    private const val PROP_WIDTH = "qcom,mdss-dsi-panel-width"
    private const val PROP_HEIGHT = "qcom,mdss-dsi-panel-height"
    private const val PROP_PANEL_NAME = "qcom,mdss-dsi-panel-name"

    // 关机电压相关属性：电源管理节点 mca_qcom_subpmic_proxy 的
    // qcom,shutdown-voltage，以及电量计 strategy-fg 的 vcutoff_sw / vcutoff_fw。
    private val SHUTDOWN_VOLTAGE_PROPS = listOf(
        "qcom,shutdown-voltage",
        "vcutoff_sw",
        "vcutoff_fw",
    )

    // 充电功率/电流/温控：这些都是定长 u32 属性，可就地改写。
    // 单位依据：官方 OSS dtsi 多机型交叉验证（max_power 在 quick_charge 是 mW、
    // 在 protocol_pd_class / 无线策略是 W；in_*/qc*_ibus_limit 是 mA；温度是 °C）。
    private data class ChargeSpec(
        val nodeSuffix: String,
        val name: String,
        val unit: ChargeUnit,
        val group: ChargeGroup,
    )

    private val CHARGE_SPECS = listOf(
        // 协商功率声明值（改它通常不改变实际速度，真正的限流在下面的电流项）
        ChargeSpec("mca_strategy_quick_charge", "max_power", ChargeUnit.MILLIWATT, ChargeGroup.POWER),
        ChargeSpec("mca_protocol_pd_class", "max_power", ChargeUnit.WATT, ChargeGroup.POWER),
        // 各协议输入电流（mA）
        ChargeSpec("mca_strategy_buckchg_class", "in_sdp", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_dcp", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_cdp", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_hvdcp", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_hvdcp3", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_hvdcp3p5", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_pd", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_buckchg_class", "in_float", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_quick_charge", "qc3_max_ibus_limit", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_quick_charge", "qc3p5_max_ibus_limit", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_quick_charge", "qc3_ibat_max_limit", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_quick_charge", "qc3p5_ibat_max_limit", ChargeUnit.MILLIAMP, ChargeGroup.CURRENT),
        // 分流电流数组（双电芯/多电荷泵，决定实际功率的核心项）：3 元素 mA 数组。
        ChargeSpec("mca_strategy_quick_charge", "div_max_curr", ChargeUnit.CURRENT_ARRAY, ChargeGroup.CURRENT),
        ChargeSpec("mca_strategy_quick_charge", "div_single_curr", ChargeUnit.CURRENT_ARRAY, ChargeGroup.CURRENT),
        // 温度保护
        ChargeSpec("mca_strategy_quick_charge", "die_temp_max", ChargeUnit.CELSIUS, ChargeGroup.TEMPERATURE),
        ChargeSpec("mca_strategy_quick_charge", "adp_temp_max", ChargeUnit.CELSIUS, ChargeGroup.TEMPERATURE),
        ChargeSpec("mca_strategy_buckchg_class", "ffc_temp_low", ChargeUnit.CELSIUS, ChargeGroup.TEMPERATURE),
        ChargeSpec("mca_strategy_buckchg_class", "ffc_temp_high", ChargeUnit.CELSIUS, ChargeGroup.TEMPERATURE),
        // 硬件温控主表：15 档 × 10 列 mA 值，定长数组，可就地改写。
        ChargeSpec("mca_charger_thermal", "wired_thermal", ChargeUnit.TABLE, ChargeGroup.TEMPERATURE),
    )

    /** 读取当前镜像里活跃面板的可调参数；找不到面板时返回 null。 */
    fun read(image: File, activePanel: String?): PanelTuning? = readBytes(image.readBytes(), activePanel)

    /** 从运行内存中的 dtbo 字节读取活跃面板参数。 */
    fun readBytes(bytes: ByteArray, activePanel: String?): PanelTuning? {
        val table = readTable(bytes) ?: return null
        // 多 overlay 机型（如小米 13 Ultra）的面板定义在后续 overlay 中，必须全表扫描。
        val props = collectAllProperties(bytes, table)
        if (props.isEmpty()) return null

        val wanted = normalizePanelToken(activePanel)
        val panelNode = locatePanel(props, wanted) ?: return null
        val own = props[panelNode].orEmpty()

        // 遍历同一面板下的 timing 子节点；不同机型可能把 framerate/clockrate 放在
        // timing@N 子节点、也可能放在面板节点自身。
        val timings = props.keys
            .filter { it.startsWith("$panelNode/") && it.substringAfter("$panelNode/").contains("timing@") }
            .sorted()
            .map { path ->
                val list = props[path].orEmpty()
                val rate = u32Prop(list, PROP_FRAMERATE, bytes)?.toInt() ?: 0
                val clk = u32Prop(list, PROP_CLOCKRATE, bytes) ?: 0L
                PanelTiming(path, rate, clk)
            }
            .filter { it.framerate > 0 || it.clockrate > 0 }

        // 默认编辑/展示目标是 timing@0（主时序档），与 packBytes 的默认 timing 选择一致。
        val primaryTiming = timings.firstOrNull()
        val dfpsProp = own.firstOrNull { it.name == PROP_DFPS }
        val dfps = dfpsProp?.let { prop ->
            (0 until prop.length / 4).map { readU32(bytes, prop.valueOffset + it * 4).toLong() and 0xFFFFFFFFL }
                .filter { it in RATE_MIN.toLong()..RATE_MAX.toLong() }
                .map { it.toInt() }
        }.orEmpty()

        val panelName = own.firstOrNull { it.name == PROP_PANEL_NAME }
            ?.let { readString(bytes, it.valueOffset, it.length) }
            ?: panelNode.substringAfterLast('/')

        val primaryProps = primaryTiming?.node?.let { props[it] }.orEmpty()
        fun displayProp(name: String, bytes: ByteArray): Long? =
            u32Prop(primaryProps, name, bytes) ?: u32Prop(own, name, bytes)

        return PanelTuning(
            panelNode = panelNode,
            panelName = panelName,
            dfps = dfps,
            framerate = primaryTiming?.framerate ?: u32Prop(own, PROP_FRAMERATE, bytes)?.toInt() ?: 0,
            clockrate = primaryTiming?.clockrate ?: u32Prop(own, PROP_CLOCKRATE, bytes) ?: 0L,
            width = displayProp(PROP_WIDTH, bytes)?.toInt() ?: 0,
            height = displayProp(PROP_HEIGHT, bytes)?.toInt() ?: 0,
            hasDfpsProp = dfpsProp != null,
            timingRates = timings,
        )
    }

    /**
     * 在全部属性中定位活跃面板节点：先精确匹配节点名，再按面板关键字模糊匹配。
     * 只在存在明确的 cmdline 标识时才启用模糊匹配和 fallback，避免误选测试/示例面板。
     */
    private fun locatePanel(
        props: Map<String, List<EditableProp>>,
        wanted: String,
    ): String? {
        fun isPanelCandidate(path: String): Boolean {
            if (isMetadataPath(path) || path.contains("/timing@")) return false
            val name = path.trimEnd('/').substringAfterLast('/')
            if (!name.startsWith("qcom,mdss_dsi_") && !name.contains("_dsi_")) return false
            val own = props[path].orEmpty()
            // 面板本体带 panel-name、dfps 或带 timing 子节点。
            return own.any { it.name == PROP_PANEL_NAME || it.name == PROP_DFPS } ||
                props.keys.any { it.startsWith("$path/") && it.contains("timing@") }
        }

        val candidates = props.keys.filter(::isPanelCandidate)
        if (wanted.isEmpty()) return null
        candidates.firstOrNull { it.trimEnd('/').substringAfterLast('/').equals(wanted, ignoreCase = true) }
            ?.let { return it }
        // cmdline 面板标识可能带后缀/前缀差异；按公共 token 相似度匹配。
        // 移动端 SoC 面板节点名统一以 qcom,mdss_dsi_ 开头，属于严格标识；
        // 精确匹配失败就返回 null，避免把不相关的面板误当成活跃面板。
        if (wanted.lowercase().contains("mdss_dsi_")) return null
        val tokens = wanted.lowercase().split('_').filter { it.length >= 3 }
        if (tokens.isNotEmpty()) {
            candidates.maxByOrNull { path ->
                val lower = path.lowercase()
                tokens.count { lower.contains(it) }
            }?.let { best ->
                if (tokens.count { best.lowercase().contains(it) } >= 2) return best
            }
        }
        return null
    }

    private fun u32Prop(props: List<EditableProp>, name: String, bytes: ByteArray): Long? {
        val prop = props.firstOrNull { it.name == name } ?: return null
        if (prop.length != 4) return null
        return readU32(bytes, prop.valueOffset).toLong() and 0xFFFFFFFFL
    }

    /**
     * 从镜像里读取关机电压相关属性（按属性名全树搜索，不限面板节点）。
     * 这些属性分散在电源管理节点里，用属性名匹配最稳妥。必须在 IO 线程调用。
     */
    fun readShutdownVoltage(image: File): ShutdownVoltageInfo = try {
        readShutdownVoltageBytes(image.readBytes())
    } catch (_: Exception) {
        ShutdownVoltageInfo(emptyList())
    }

    /** 从运行内存中的 dtbo 字节读取关机电压属性。 */
    fun readShutdownVoltageBytes(bytes: ByteArray): ShutdownVoltageInfo {
        val table = readTable(bytes) ?: return ShutdownVoltageInfo(emptyList())
        val props = collectAllProperties(bytes, table)
        val found = mutableListOf<ShutdownVoltageProp>()
        props.forEach { (path, list) ->
            if (isMetadataPath(path)) return@forEach
            list.forEach { prop ->
                if (prop.name in SHUTDOWN_VOLTAGE_PROPS && prop.length == 4) {
                    found.add(
                        ShutdownVoltageProp(
                            node = path,
                            name = prop.name,
                            value = readU32(bytes, prop.valueOffset).toLong() and 0xFFFFFFFFL,
                        ),
                    )
                }
            }
        }
        return ShutdownVoltageInfo(found)
    }

    /** 从运行内存中的 dtbo 字节读取充电功率/温控属性。 */
    fun readChargeInfoBytes(bytes: ByteArray): ChargeInfo {
        val table = readTable(bytes) ?: return ChargeInfo(emptyList())
        val props = collectAllProperties(bytes, table)
        val found = mutableListOf<ChargeProp>()
        props.forEach { (path, list) ->
            if (isMetadataPath(path)) return@forEach
            val node = path.trimEnd('/')
            list.forEach { prop ->
                val spec = CHARGE_SPECS.firstOrNull { s ->
                    node.endsWith(s.nodeSuffix) && prop.name == s.name &&
                        (if (s.unit == ChargeUnit.TABLE || s.unit == ChargeUnit.CURRENT_ARRAY)
                            prop.length % 4 == 0 && prop.length > 0
                        else prop.length == 4)
                }
                if (spec != null) {
                    val isArray = spec.unit == ChargeUnit.TABLE || spec.unit == ChargeUnit.CURRENT_ARRAY
                    val values = if (isArray) {
                        (0 until prop.length / 4).map { i ->
                            readU32(bytes, prop.valueOffset + i * 4).toLong() and 0xFFFFFFFFL
                        }
                    } else emptyList()
                    found.add(
                        ChargeProp(
                            node = path,
                            name = prop.name,
                            value = if (isArray) -1L
                            else readU32(bytes, prop.valueOffset).toLong() and 0xFFFFFFFFL,
                            unit = spec.unit,
                            group = spec.group,
                            values = values,
                        ),
                    )
                }
            }
        }
        return ChargeInfo(found)
    }

    /**
     * 从运行内存中的 dtbo 字节读取电池充电的温控墙、温控曲线与满速范围。
     *
     * 数据来源（均为原版 DTBO 的节点属性）：
     * - `mca_charger_thermal/wired_thermal`：15 档 × 10 列电流表；
     * - `mca_strategy_quick_charge`：die/adp 温度上限、max_power、min/max_vbat，以及
     *   `batt_para` 指向的 `temp_para1/temp_para2`（每段 11 字段）与其引用的电压-电流曲线；
     * - `mca_strategy_buckchg_class`：FFC 温区（ffc_temp_low/high）；
     * - `mca_vbat_ovp_mon`：OVP 阈值（FFC/normal/迟滞）；
     * - `connector_antiburn`：连接器防烧阈值。
     */
    fun readChargeThermalBytes(bytes: ByteArray): ChargeThermalInfo {
        val table = readTable(bytes) ?: return emptyChargeThermal()
        val props = collectAllProperties(bytes, table)
        if (props.isEmpty()) return emptyChargeThermal()

        // 属性按节点后缀定位；同名属性可能出现在多个节点，取第一个匹配。
        fun nodePathOf(nodeSuffix: String): String? =
            props.entries.firstOrNull { it.key.trimEnd('/').endsWith(nodeSuffix) }?.key?.trimEnd('/')
        fun propsOf(nodeSuffix: String): List<EditableProp> {
            val path = props.entries.firstOrNull { it.key.trimEnd('/').endsWith(nodeSuffix) }?.key
                ?: return emptyList()
            return props[path].orEmpty()
        }
        fun prop(nodeSuffix: String, name: String): EditableProp? =
            propsOf(nodeSuffix).firstOrNull { it.name == name }

        fun u32Of(nodeSuffix: String, name: String): Int? =
            prop(nodeSuffix, name)?.takeIf { it.length == 4 }
                ?.let { readU32(bytes, it.valueOffset) }

        fun stringList(nodeSuffix: String, name: String): List<String>? {
            val p = prop(nodeSuffix, name) ?: return null
            return readNulSeparated(bytes, p.valueOffset, p.length)
        }

        fun curve(nodeSuffix: String, name: String): List<ChargeCurvePoint> {
            val tokens = stringList(nodeSuffix, name) ?: return emptyList()
            return parseCurve(tokens)
        }

        /** 曲线属性的定位 key（"节点路径|属性名"）；属性不存在时返回空串。 */
        fun curveKey(nodeSuffix: String, name: String): String {
            if (name == "null" || name.isBlank()) return ""
            val node = nodePathOf(nodeSuffix) ?: return ""
            val p = prop(nodeSuffix, name) ?: return ""
            return "$node|${p.name}"
        }

        /** 单值 u32 属性的定位 key（"节点路径|属性名"）；不存在时返回空串。 */
        fun propKey(nodeSuffix: String, name: String): String {
            val node = nodePathOf(nodeSuffix) ?: return ""
            val p = prop(nodeSuffix, name)?.takeIf { it.length == 4 } ?: return ""
            return "$node|${p.name}"
        }

        /** 任意长度属性的定位 key（数组/曲线/字符串）；不存在时返回空串。 */
        fun anyPropKey(nodeSuffix: String, name: String): String {
            val node = nodePathOf(nodeSuffix) ?: return ""
            val p = prop(nodeSuffix, name) ?: return ""
            return "$node|${p.name}"
        }

        // ---- wired_thermal：150 个 u32 = 15 档 × 10 列 ----
        val wired = prop("mca_charger_thermal", "wired_thermal")
            // 必须是完整行（10 列 × 4 字节），否则尾部会被 floor 掉形成"看似正常"的残缺表。
            ?.takeIf { it.length > 0 && it.length % 40 == 0 }
            ?.let { p ->
                (0 until p.length / 40).map { row ->
                    val base = p.valueOffset + row * 40
                    fun at(i: Int) = readU32(bytes, base + i * 4)
                    WiredThermalRow(
                        level = row + 1,
                        buck5vIn = at(0),
                        buck9vIn = at(1),
                        buck5vIch = at(2),
                        buck9vIch = at(3),
                        div1Single = at(4),
                        div1Multi = at(5),
                        div2Single = at(6),
                        div2Multi = at(7),
                        div4Single = at(8),
                        div4Multi = at(9),
                    )
                }
            }.orEmpty()

        // ---- 快充温区：batt_para → (role, batteryId, tempParaName) ----
        val quickSuffix = "mca_strategy_quick_charge"
        val battPara = stringList(quickSuffix, "batt_para").orEmpty()
        val profiles = buildList {
            // batt_para 每 3 个 token 一组：role / batteryId / tempParaName。
            var i = 0
            while (i + 2 < battPara.size) {
                val role = battPara[i]
                val batteryId = battPara[i + 1]
                val paraName = battPara[i + 2]
                i += 3
                val tokens = stringList(quickSuffix, paraName) ?: continue
                val ranges = parseTempPara(tokens) { t ->
                    ChargeCurve(
                        key = curveKey(quickSuffix, t),
                        points = curve(quickSuffix, t),
                    )
                }
                if (ranges.isNotEmpty()) {
                    add(ChargeTempProfile("$role:$batteryId", paraName, ranges))
                }
            }
        }

        return ChargeThermalInfo(
            profiles = profiles,
            wiredThermal = wired,
            maxPowerMw = u32Of(quickSuffix, "max_power")?.toLong()?.and(0xFFFFFFFFL),
            dieTempMaxC = u32Of(quickSuffix, "die_temp_max"),
            adpTempMaxC = u32Of(quickSuffix, "adp_temp_max"),
            ffcTempLowC = u32Of("mca_strategy_buckchg_class", "ffc_temp_low"),
            ffcTempHighC = u32Of("mca_strategy_buckchg_class", "ffc_temp_high"),
            ovpFfcMv = u32Of("mca_vbat_ovp_mon", "vbat_ovp_threshold_ffc"),
            ovpNormalMv = u32Of("mca_vbat_ovp_mon", "vbat_ovp_threshold_normal"),
            ovpHysMv = u32Of("mca_vbat_ovp_mon", "vbat_ovp_threshold_hys"),
            minVbatMv = u32Of(quickSuffix, "min_vbat"),
            maxVbatMv = u32Of(quickSuffix, "max_vbat"),
            rechargeVbatMv = u32Of(quickSuffix, "recharge_vbat"),
            antiburnTriggerC = u32Of("connector_antiburn", "trigger_temp"),
            antiburnRechargeC = u32Of("connector_antiburn", "recharge_temp"),
            boardTempMaxC = u32Of("connector_antiburn", "max_thermal_board_temp"),
            combSensorboardTriggerC = u32Of("connector_antiburn", "comb_sensorboard_con_trigger_temp"),
            combRateTriggerC = u32Of("connector_antiburn", "comb_rate_conn_trigger_temp"),
            maxTempRatePerSec = u32Of("connector_antiburn", "max_temp_increase_rate"),
            fieldKeys = mapOf(
                "dieTempMaxC" to propKey(quickSuffix, "die_temp_max"),
                "adpTempMaxC" to propKey(quickSuffix, "adp_temp_max"),
                "ffcTempLowC" to propKey("mca_strategy_buckchg_class", "ffc_temp_low"),
                "ffcTempHighC" to propKey("mca_strategy_buckchg_class", "ffc_temp_high"),
                "ovpFfcMv" to propKey("mca_vbat_ovp_mon", "vbat_ovp_threshold_ffc"),
                "ovpNormalMv" to propKey("mca_vbat_ovp_mon", "vbat_ovp_threshold_normal"),
                "ovpHysMv" to propKey("mca_vbat_ovp_mon", "vbat_ovp_threshold_hys"),
                "minVbatMv" to propKey(quickSuffix, "min_vbat"),
                "maxVbatMv" to propKey(quickSuffix, "max_vbat"),
                "rechargeVbatMv" to propKey(quickSuffix, "recharge_vbat"),
                "antiburnTriggerC" to propKey("connector_antiburn", "trigger_temp"),
                "antiburnRechargeC" to propKey("connector_antiburn", "recharge_temp"),
                "boardTempMaxC" to propKey("connector_antiburn", "max_thermal_board_temp"),
                "combSensorboardTriggerC" to propKey("connector_antiburn", "comb_sensorboard_con_trigger_temp"),
                "combRateTriggerC" to propKey("connector_antiburn", "comb_rate_conn_trigger_temp"),
                "maxTempRatePerSec" to propKey("connector_antiburn", "max_temp_increase_rate"),
            ),
            wiredKey = anyPropKey("mca_charger_thermal", "wired_thermal"),
        )
    }

    private fun emptyChargeThermal(): ChargeThermalInfo = ChargeThermalInfo(
        profiles = emptyList(), wiredThermal = emptyList(),
        maxPowerMw = null, dieTempMaxC = null, adpTempMaxC = null,
        ffcTempLowC = null, ffcTempHighC = null,
        ovpFfcMv = null, ovpNormalMv = null, ovpHysMv = null,
        minVbatMv = null, maxVbatMv = null, rechargeVbatMv = null,
        antiburnTriggerC = null, antiburnRechargeC = null, boardTempMaxC = null,
        combSensorboardTriggerC = null, combRateTriggerC = null, maxTempRatePerSec = null,
    )

    /** 读 NUL 分隔的字符串数组属性。 */
    private fun readNulSeparated(bytes: ByteArray, offset: Int, length: Int): List<String> {
        val out = mutableListOf<String>()
        var start = offset
        val end = offset + length
        var i = offset
        while (i < end) {
            if (bytes[i] == 0.toByte()) {
                out.add(String(bytes, start, i - start, Charsets.UTF_8))
                start = i + 1
            }
            i++
        }
        if (start < end) out.add(String(bytes, start, end - start, Charsets.UTF_8))
        return out
    }

    /**
     * 定位 NUL 分隔字符串数组里每个 token 的字节区间（start, len 含结尾 NUL）。
     * 用于等长改写：len 是 token 可用的总字节数（含 NUL），新文本位数不能超过 len - 1。
     */
    private fun readTokenSpans(bytes: ByteArray, offset: Int, length: Int): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var start = offset
        val end = offset + length
        var i = offset
        while (i < end) {
            if (bytes[i] == 0.toByte()) {
                out.add(start to (i - start + 1))
                start = i + 1
            }
            i++
        }
        if (start < end) {
            // 末尾无 NUL 终止：不可安全改写，按不可写跳过。
        }
        return out
    }

    /** 把 `volt_para` 风格的三元组序列（电压/最大电流/最小电流）转成曲线。 */
    private fun parseCurve(tokens: List<String>): List<ChargeCurvePoint> {
        // 严格解析：token 数必须是 3 的倍数且每个 token 都能解析为整数，
        // 否则整条曲线视为不可用（返回空列表）。不能静默丢弃非法 token 后重新三三成组，
        // 否则电压/最大电流/最小电流会整体错位，得到「看似合法」的错误曲线。
        if (tokens.isEmpty() || tokens.size % 3 != 0) return emptyList()
        val nums = tokens.map { it.trim().toIntOrNull() ?: return emptyList() }
        return nums.chunked(3).map { ChargeCurvePoint(it[0], it[1], it[2]) }
    }

    /**
     * 解析 `temp_para*`：每 11 个字符串字段一段。
     * 字段顺序（同平台驱动 mca_quick_charge_temp_para_ele）：
     * temp_low, temp_high, low_hys, high_hys, max_current, normal_max_fv, ffc_max_fv,
     * normal_para 名, ffc_para 名, stage_para 名, ffc_stage 名。
     */
    private fun parseTempPara(
        tokens: List<String>,
        curveLookup: (String) -> ChargeCurve,
    ): List<ChargeTempRange> {
        val out = mutableListOf<ChargeTempRange>()
        var i = 0
        while (i + 10 < tokens.size) {
            val seg = tokens.subList(i, i + 11)
            i += 11
            val low = seg[0].trim().toIntOrNull()
            val high = seg[1].trim().toIntOrNull()
            val lowHys = seg[2].trim().toIntOrNull() ?: 0
            val highHys = seg[3].trim().toIntOrNull() ?: 0
            val maxCur = seg[4].trim().toIntOrNull()
            val normalFv = seg[5].trim().toIntOrNull() ?: 0
            val ffcFv = seg[6].trim().toIntOrNull() ?: 0
            val normalName = seg[7].trim()
            val ffcName = seg[8].trim()
            if (low == null || high == null || maxCur == null) continue
            val normalCurve = if (normalName == "null") ChargeCurve() else curveLookup(normalName)
            val ffcCurve = if (ffcName == "null") ChargeCurve() else curveLookup(ffcName)
            out.add(
                ChargeTempRange(
                    lowC = low,
                    highC = high,
                    lowHysteresisC = lowHys,
                    highHysteresisC = highHys,
                    maxCurrentMa = maxCur,
                    normalFvMv = normalFv,
                    ffcFvMv = ffcFv,
                    normalCurve = normalCurve.points,
                    ffcCurve = ffcCurve.points,
                    normalCurveKey = normalCurve.key,
                    ffcCurveKey = ffcCurve.key,
                    tempParaName = normalName,
                ),
            )
        }
        return out
    }

    /**
     * 把 [patch] 应用到 [source]，写出新的 dtbo 镜像到 [output]。
     *
     * 数值类属性只改字节、不改长度；DFPS 档位数量变化时会移动后续字节，
     * 位移由 dtbo 表与 vbmeta 之间的零填充吸收，镜像总长不变。若镜像的 AVB
     * 算法是 NONE（只用 hash 描述符），顺带重算摘要；有签名时保留原摘要。
     */
    fun pack(source: File, output: File, patch: PanelPatch, activePanel: String?): Result<PackResult> =
        try {
            packBytes(source.readBytes(), output, patch, activePanel)
        } catch (e: Exception) {
            Result.failure(e)
        }

    /**
     * 以运行内存中的 dtbo 字节为源打包，写出到 [output]。
     * [sourceBytes] 不会被就地修改（内部先复制一份）。
     */
    fun packBytes(
        sourceBytes: ByteArray,
        output: File,
        patch: PanelPatch,
        activePanel: String?,
    ): Result<PackResult> {
        if (patch.isEmpty) return Result.failure(IllegalArgumentException("没有任何修改"))
        val bytes = sourceBytes.copyOf()
        val table = readTable(bytes)
            ?: return Result.failure(IllegalArgumentException("不是有效的 dtbo 镜像"))
        val props = collectAllProperties(bytes, table)
        fun isMetadataPath(path: String): Boolean =
            path.startsWith("/__local_fixups__") || path.startsWith("/__symbols__")

        // 关机电压：按属性名全树就地改写定长 u32，与面板节点无关，先处理。
        var shutdownCount = 0
        patch.shutdownVoltage?.let { value ->
            if (value < 0 || value > 0xFFFFFFFFL) {
                return Result.failure(IllegalArgumentException("关机电压超出 u32 范围"))
            }
            props.forEach { (path, list) ->
                if (isMetadataPath(path)) return@forEach
                list.forEach { prop ->
                    if (prop.name in SHUTDOWN_VOLTAGE_PROPS && prop.length == 4) {
                        writeU32(bytes, prop.valueOffset, value.toInt())
                        shutdownCount++
                    }
                }
            }
            if (shutdownCount == 0) {
                return Result.failure(IllegalArgumentException("镜像里找不到关机电压节点（qcom,shutdown-voltage / vcutoff_sw / vcutoff_fw）"))
            }
        }

        // 充电功率/温控：按 key（节点路径|属性名）精确定位定长 u32 就地改写。
        var chargeCount = 0
        if (patch.chargeValues.isNotEmpty()) {
            props.forEach { (path, list) ->
                if (isMetadataPath(path)) return@forEach
                val node = path.trimEnd('/')
                list.forEach { prop ->
                    val key = "$node|${prop.name}"
                    val value = patch.chargeValues[key]
                    if (value != null && prop.length == 4) {
                        if (value < 0 || value > 0xFFFFFFFFL) {
                            return Result.failure(IllegalArgumentException("充电属性数值超出 u32 范围：$key"))
                        }
                        writeU32(bytes, prop.valueOffset, value.toInt())
                        chargeCount++
                    }
                }
            }
        }

        // 数组类充电属性（wired_thermal 温控表 / div_*_curr 电流数组）：按 key 就地改写定长 u32 数组。
        var tableCount = 0
        if (patch.chargeTables.isNotEmpty()) {
            props.forEach { (path, list) ->
                if (isMetadataPath(path)) return@forEach
                val node = path.trimEnd('/')
                list.forEach { prop ->
                    val key = "$node|${prop.name}"
                    val values = patch.chargeTables[key]
                    if (values != null) {
                        if (prop.length % 4 != 0 || values.size != prop.length / 4) {
                            return Result.failure(
                                IllegalArgumentException("温控表长度不匹配：$key，应为 ${prop.length / 4} 个值"),
                            )
                        }
                        values.forEachIndexed { i, value ->
                            if (value < 0 || value > 0xFFFFFFFFL) {
                                return Result.failure(IllegalArgumentException("温控表数值超出 u32 范围：$key[$i]"))
                            }
                            writeU32(bytes, prop.valueOffset + i * 4, value.toInt())
                        }
                        tableCount++
                    }
                }
            }
        }

        // 曲线类充电属性（temp_para 引用的 normal_para*/ffc_para* 等 NUL 分隔字符串属性）：
        // 按 key 定位，逐 token 等长改写（数值位数变短时用前导空格补齐，驱动 kstrtoint 跳过空白；
        // 变长则拒绝，避免移动后续字节破坏镜像）。
        var curveCount = 0
        if (patch.chargeCurves.isNotEmpty()) {
            props.forEach { (path, list) ->
                if (isMetadataPath(path)) return@forEach
                val node = path.trimEnd('/')
                list.forEach { prop ->
                    val key = "$node|${prop.name}"
                    val points = patch.chargeCurves[key] ?: return@forEach
                    val spans = readTokenSpans(bytes, prop.valueOffset, prop.length)
                    val oldPoints = parseCurve(readNulSeparated(bytes, prop.valueOffset, prop.length))
                    if (oldPoints.size != points.size) {
                        return Result.failure(
                            IllegalArgumentException(
                                "曲线点数不匹配：$key，应为 ${oldPoints.size} 个点（当前 ${points.size} 个）",
                            ),
                        )
                    }
                    val newValues = points.flatMap { listOf(it.voltageMv, it.currentMaxMa, it.currentMinMa) }
                    if (spans.size != newValues.size) {
                        return Result.failure(
                            IllegalArgumentException("曲线 token 数不匹配：$key（应有 ${spans.size} 个数值）"),
                        )
                    }
                    // 全量校验：所有数值（电压/最大电流/最小电流）都必须是非负 u32，
                    // 不能在写回过程中才发现后续值为负（此前只校验 idx==0 会漏掉后两个字段）。
                    if (newValues.any { it < 0 }) {
                        return Result.failure(
                            IllegalArgumentException("曲线数值非法（不能为负）：$key 含 ${newValues.filterIndexed { i, v -> v < 0 }.size} 个负值"),
                        )
                    }
                    spans.forEachIndexed { idx, (start, len) ->
                        val text = newValues[idx].toString()
                        if (text.length > len - 1) {
                            return Result.failure(
                                IllegalArgumentException(
                                    "数值位数超出原 token 长度（需等长）：$key[$idx] \"$text\" 长 ${text.length}，仅 ${len - 1} 字节可用",
                                ),
                            )
                        }
                        val padded = text.padStart(len - 1, ' ') + '\u0000'
                        System.arraycopy(padded.toByteArray(Charsets.UTF_8), 0, bytes, start, len)
                    }
                    curveCount++
                }
            }
        }

        // 面板相关改动才需要定位面板节点；只改关机电压/充电时跳过。
        val needPanel = patch.dfps != null || patch.framerate != null || patch.clockrate != null
        val wanted = normalizePanelToken(activePanel)
        val panelNode = if (needPanel) {
            locatePanel(props, wanted)
                ?: return Result.failure(IllegalArgumentException("镜像里找不到活跃面板节点：$wanted"))
        } else {
            ""
        }

        val own = props[panelNode].orEmpty()
        // 选择要改写的 timing 子节点：显式指定优先，其次选帧率最高的 timing。
        val timingNodes = props.keys
            .filter { it.startsWith("$panelNode/") && it.contains("timing@") }
            .sorted()
        val timingNode = if (patch.timingNode != null) {
            patch.timingNode.takeIf { it in timingNodes }
                ?: return Result.failure(IllegalArgumentException("找不到指定的 timing 节点：${patch.timingNode}"))
        } else {
            // 多 timing 面板按节点名排序取 timing@0（默认最高帧率档），
            // 避免把后续 DFPS 派生档当作默认档改写，导致读取时误判。
            timingNodes.firstOrNull()
        }
        val timingProps = timingNode?.let { props[it] }.orEmpty()

        // 先写定长属性：它们在 struct 块里的位置不变，改档位数量时会被整体搬走。
        patch.framerate?.let { value ->
            val prop = timingProps.firstOrNull { it.name == PROP_FRAMERATE }
                ?: own.firstOrNull { it.name == PROP_FRAMERATE }
                ?: return Result.failure(IllegalArgumentException("面板缺少 $PROP_FRAMERATE"))
            writeU32(bytes, prop.valueOffset, value)
        }
        patch.clockrate?.let { value ->
            val prop = timingProps.firstOrNull { it.name == PROP_CLOCKRATE }
                ?: own.firstOrNull { it.name == PROP_CLOCKRATE }
                ?: return Result.failure(IllegalArgumentException("面板缺少 $PROP_CLOCKRATE"))
            writeU32(bytes, prop.valueOffset, value.coerceAtMost(0xFFFFFFFFL).toInt())
        }

        // 最后处理 DFPS：数量变化会移动后面的字节，必须放在所有定位完成之后。
        var resized = false
        patch.dfps?.let { list ->
            if (list.isEmpty()) return Result.failure(IllegalArgumentException("至少要保留一个档位"))
            if (list.size > MAX_DFPS_SLOTS) {
                return Result.failure(IllegalArgumentException("档位最多 $MAX_DFPS_SLOTS 个"))
            }
            if (list.any { it < RATE_MIN || it > RATE_MAX }) {
                return Result.failure(
                    IllegalArgumentException("档位必须是 $RATE_MIN–$RATE_MAX 之间的整数"),
                )
            }
            val prop = own.firstOrNull { it.name == PROP_DFPS }
                ?: return Result.failure(IllegalArgumentException("面板缺少 $PROP_DFPS，无法增删 DFPS 档位"))
            val failure = resizeDfps(bytes, table, prop, list)
            if (failure != null) return Result.failure(IllegalArgumentException(failure))
            resized = list.size != prop.length / 4
        }

        // 档位数量变了，dtbo 表的 total_size 也跟着变，AVB 描述符里的镜像长度要同步。
        val imageSize = if (resized) readU32(bytes, 4).toLong() and 0xFFFFFFFFL else null
        val resealed = try {
            resealAvb(bytes, imageSize)
        } catch (_: Exception) {
            null
        }

        return try {
            output.parentFile?.mkdirs()
            output.writeBytes(bytes)
            val editText = buildString {
                if (shutdownCount > 0) append("已改关机电压 $shutdownCount 处")
                if (chargeCount > 0 || tableCount > 0 || curveCount > 0) {
                    if (isNotEmpty()) append("、")
                    append("已改充电功率/温控 ${chargeCount + tableCount + curveCount} 处")
                }
                if (patch.dfps != null || patch.framerate != null || patch.clockrate != null) {
                    if (isNotEmpty()) append("、")
                    append(if (resized) "面板属性并调整了档位数量" else "面板属性")
                }
                if (isEmpty()) append("已就地改写属性")
            }
            val detail = when (resealed) {
                true -> "$editText，并重算了 AVB 摘要（ALGORITHM=NONE）"
                false -> "$editText；镜像带签名，AVB 签名已对原内容生效，改动后签名失效、刷入会校验失败（需自行重签）"
                null -> "$editText；未找到 AVB 元数据"
            }
            Result.success(
                PackResult(output.absolutePath, output.length(), resealed == true, detail),
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- 解析辅助 ----

    private class EditableProp(val name: String, val valueOffset: Int, val length: Int)

    /** dtbo 表及其所有 overlay 的 FDT 范围。 */
    private class DtboTable(
        /** 每个 overlay 的 FDT blob 起始绝对偏移。 */
        val blobStarts: List<Int>,
        /** 每个 overlay 的 FDT blob 结束绝对偏移（不含）。 */
        val blobEnds: List<Int>,
        /** 表里的 overlay 条目数。 */
        val entryCount: Int,
        /** 表里的 overlay 条目数（用于跨 overlay 扩展时的安全判断）。 */
        val entryStride: Int,
        val entriesOffset: Int,
        val pageSize: Int,
    ) {
        val firstStart: Int get() = blobStarts.first()
        val firstEnd: Int get() = blobEnds.first()
    }

    /**
     * 解析 dt_table_header 与全部 entry。
     * dt_table_header: 0 magic, 4 total_size, 8 header_size, 12 entry_size,
     * 16 entry_count, 20 entries_offset, 24 page_size, 28 version.
     * dt_entry: 0 dt_size, 4 dt_offset, 8 id, 12 rev（后接 reserved，entry_size 可为 32/48）。
     */
    private fun readTable(bytes: ByteArray): DtboTable? {
        if (bytes.size < 32) return null
        if (readU32(bytes, 0) != DT_TABLE_MAGIC) return null
        val entryCount = readU32(bytes, 16)
        val entriesOffset = readU32(bytes, 20)
        val entrySize = readU32(bytes, 12)
        val pageSize = readU32(bytes, 24)
        if (entryCount <= 0 || entryCount > 4096 || entriesOffset < 0 || entriesOffset + 16 > bytes.size) return null
        val stride = if (entrySize >= 32) entrySize.coerceAtMost(256) else 32
        val starts = mutableListOf<Int>()
        val ends = mutableListOf<Int>()
        for (i in 0 until entryCount) {
            val entryAt = entriesOffset.toLong() + i.toLong() * stride
            if (entryAt < 0 || entryAt + 16 > bytes.size) return null
            val at = entryAt.toInt()
            val dtSize = readU32(bytes, at)
            val start = readU32(bytes, at + 4)
            val end = (start.toLong() + dtSize.toUInt().toLong()).coerceIn(start.toLong(), bytes.size.toLong()).toInt()
            if (end - start < 40 || start < 0 || start >= bytes.size) return null
            if (readU32(bytes, start) != FDT_MAGIC) return null
            starts.add(start)
            ends.add(end)
        }
        return DtboTable(starts, ends, entryCount, stride, entriesOffset, pageSize)
    }

    /** 汇总全部 overlay 的属性表；多 overlay 机型也能读到完整设备树。 */
    private fun collectAllProperties(bytes: ByteArray, table: DtboTable): Map<String, List<EditableProp>> {
        val result = LinkedHashMap<String, MutableList<EditableProp>>()
        table.blobStarts.indices.forEach { i ->
            collectProperties(bytes, table.blobStarts[i], table.blobEnds[i], result)
        }
        return result
    }

    private fun isMetadataPath(path: String): Boolean =
        path.startsWith("/__local_fixups__") || path.startsWith("/__symbols__")

    /**
     * 把 [prop] 的值换成 [values]，数量允许和原来不同。
     *
     * FDT 的属性长度是变长的：增删档位相当于在 struct 块里插入/删除 4 字节，
     * 后面的字节整体后移/前移。dtbo 表与 vbmeta 之间通常留有一段零填充，
     * 且分区尾部也有零填充，因此镜像总长不变、vbmeta 位置也不动。
     *
     * @return 失败原因；null 表示成功。
     */
    private fun resizeDfps(
        bytes: ByteArray,
        table: DtboTable,
        prop: EditableProp,
        values: List<Int>,
    ): String? {
        val newLength = values.size * 4
        val delta = newLength - prop.length
        if (delta == 0) {
            values.forEachIndexed { index, value ->
                writeU32(bytes, prop.valueOffset + index * 4, value)
            }
            return null
        }
        if (table.entryCount != 1) {
            return "镜像里有 ${table.entryCount} 个 overlay，暂不支持增删档位"
        }
        // 可用的上界是 vbmeta 起点；没有 AVB 时用镜像末尾。
        val limit = avbVbmetaOffset(bytes)?.takeIf { it > table.firstEnd } ?: bytes.size
        if (limit <= table.firstEnd) return "镜像里没有给新增档位留出空间"
        val oldEnd = prop.valueOffset + prop.length
        if (oldEnd > limit) return "档位属性已贴到镜像末尾，无法调整数量"

        if (delta > 0) {
            val spare = limit - delta
            if (spare < table.firstEnd) {
                val room = (limit - table.firstEnd) / 4
                return "镜像剩余空间不足，最多还能再加 $room 个档位"
            }
            // 被挤掉的 delta 字节必须是空的，否则会覆盖后面的内容。
            if ((spare until limit).any { bytes[it] != 0.toByte() }) {
                return "dtbo 表后面没有空隙，无法扩展档位"
            }
            System.arraycopy(bytes, oldEnd, bytes, oldEnd + delta, limit - delta - oldEnd)
        } else {
            val shift = -delta
            System.arraycopy(bytes, oldEnd, bytes, oldEnd - shift, limit - oldEnd)
            bytes.fill(0, limit - shift, limit)
        }

        values.forEachIndexed { index, value ->
            writeU32(bytes, prop.valueOffset + index * 4, value)
        }
        // FDT_PROP 的 token 后面紧跟长度字段。
        writeU32(bytes, prop.valueOffset - 8, newLength)

        // FDT 头：4 totalsize、12 off_dt_strings、36 size_dt_struct。
        val base = table.firstStart
        writeU32(bytes, base + 4, readU32(bytes, base + 4) + delta)
        writeU32(bytes, base + 36, readU32(bytes, base + 36) + delta)
        val offStrings = readU32(bytes, base + 12)
        if (offStrings >= prop.valueOffset - base) {
            writeU32(bytes, base + 12, offStrings + delta)
        }

        // dtbo 表头 total_size 与该 entry 的 dt_size。
        writeU32(bytes, 4, readU32(bytes, 4) + delta)
        writeU32(bytes, table.entriesOffset, readU32(bytes, table.entriesOffset) + delta)
        return null
    }

    /** 遍历 FDT，把 path -> 属性列表追加到 [result]（属性值偏移是文件中的绝对偏移）。 */
    private fun collectProperties(
        bytes: ByteArray,
        base: Int,
        end: Int,
        result: MutableMap<String, MutableList<EditableProp>>,
    ) {
        if (base < 0 || end > bytes.size || end - base < 40) return
        val offStruct = readU32(bytes, base + 8)
        val offStrings = readU32(bytes, base + 12)
        if (offStruct <= 0 || offStrings <= 0 || offStruct >= end - base || offStrings >= end - base) return
        val stringsBase = base + offStrings
        val path = ArrayDeque<String>()
        val stack = ArrayDeque<MutableList<EditableProp>>()
        var pos = base + offStruct

        while (pos + 4 <= end) {
            when (val token = readU32(bytes, pos)) {
                FDT_BEGIN_NODE -> {
                    pos += 4
                    var nameEnd = pos
                    while (nameEnd < end && bytes[nameEnd] != 0.toByte()) nameEnd++
                    if (nameEnd >= end) return
                    val name = String(bytes, pos, nameEnd - pos, Charsets.UTF_8)
                    pos = base + align4(nameEnd + 1 - base)
                    if (name.isNotEmpty()) path.addLast(name)
                    val current = if (path.isEmpty()) "/" else "/" + path.joinToString("/")
                    val list = result.getOrPut(current) { mutableListOf() }
                    stack.addLast(list)
                }

                FDT_END_NODE -> {
                    pos += 4
                    if (stack.isNotEmpty()) stack.removeLast()
                    if (path.isNotEmpty()) path.removeLast()
                }

                FDT_PROP -> {
                    pos += 4
                    if (pos + 8 > end) return
                    val length = readU32(bytes, pos)
                    val nameOff = readU32(bytes, pos + 4)
                    pos += 8
                    if (length < 0 || pos + length > end) return
                    if (nameOff < 0 || nameOff >= end - stringsBase) return
                    val name = readCString(bytes, stringsBase + nameOff, end)
                    stack.lastOrNull()?.add(EditableProp(name, pos, length))
                    pos = base + align4(pos + length - base)
                }

                FDT_NOP -> pos += 4
                FDT_END -> return
                else -> return
            }
        }
    }

    /** 找 AVB footer（magic `AVBf`），可能远在文件末尾之前（分区尾部有零填充）。 */
    private fun avbFooterOffset(bytes: ByteArray): Int? {
        if (bytes.size < 64) return null
        var i = bytes.size - 64
        while (i >= 0) {
            if (bytes[i] == 'A'.code.toByte() && bytes[i + 1] == 'V'.code.toByte() &&
                bytes[i + 2] == 'B'.code.toByte() && bytes[i + 3] == 'f'.code.toByte()
            ) {
                val vbmeta = readU64(bytes, i + 20)
                if (vbmeta > 0 && vbmeta + 256 <= bytes.size &&
                    readU32(bytes, vbmeta.toInt()) == 0x41564230
                ) {
                    return i
                }
            }
            i--
        }
        return null
    }

    /** vbmeta 头的绝对偏移；镜像里没有 AVB 元数据时返回 null。 */
    private fun avbVbmetaOffset(bytes: ByteArray): Int? {
        val footerAt = avbFooterOffset(bytes) ?: return null
        val vbmeta = readU64(bytes, footerAt + 20)
        if (vbmeta <= 0 || vbmeta + 256 > bytes.size) return null
        val vb = vbmeta.toInt()
        if (readU32(bytes, vb) != 0x41564230) return null // "AVB0"
        return vb
    }

    /**
     * 重算 AVB hash 描述符里的摘要（仅算法为 NONE、无签名时可行）。
     *
     * @param imageSize 非 null 表示镜像长度变了，同时改写描述符的 image_size
     *   与 footer 里的原始镜像长度。
     * @return true 表示已更新，false 表示镜像带签名。
     */
    private fun resealAvb(bytes: ByteArray, imageSize: Long?): Boolean? {
        val size = bytes.size
        val footerAt = avbFooterOffset(bytes) ?: return null
        val vbmeta = readU64(bytes, footerAt + 20)
        if (vbmeta <= 0 || vbmeta + 256 > size) return null
        val vb = vbmeta.toInt()
        if (readU32(bytes, vb) != 0x41564230) return null // "AVB0"

        val authBlockSize = readU64(bytes, vb + 12)
        val auxBlockSize = readU64(bytes, vb + 20)
        val algorithm = readU32(bytes, vb + 28)
        if (algorithm != 0) return false // 有签名，无法重签

        val descriptorsOffset = readU64(bytes, vb + 96)
        val descriptorsSize = readU64(bytes, vb + 104)
        val auxStart = (vb + 256 + authBlockSize + descriptorsOffset).toInt()
        val auxEnd = (auxStart + maxOf(descriptorsSize, auxBlockSize - descriptorsOffset))
            .toInt().coerceAtMost(size)
        var p = auxStart
        while (p + 16 <= auxEnd) {
            val tag = readU64(bytes, p)
            val numBytes = readU64(bytes, p + 8)
            if (tag == 0L && numBytes == 0L) break
            if (numBytes < 0 || p + 16 + numBytes > auxEnd) break
            if (tag == 2L) { // hash descriptor
                val storedSize = readU64(bytes, p + 16)
                // payload 相对：image_size(8) + alg(32) + 4×u32 + reserved(60) = 116
                val nameLen = readU32(bytes, p + 16 + 40)
                val saltLen = readU32(bytes, p + 16 + 44)
                val digestLen = readU32(bytes, p + 16 + 48)
                val nameAt = p + 16 + 116
                val saltAt = nameAt + nameLen
                val digestAt = saltAt + saltLen
                if (digestLen <= 0 || digestAt + digestLen > size) return null
                val effectiveSize = imageSize ?: storedSize
                if (imageSize != null) {
                    writeU64(bytes, p + 16, imageSize)
                    writeU64(bytes, footerAt + 12, imageSize)
                }
                val salt = bytes.copyOfRange(saltAt, saltAt + saltLen)
                val limit = effectiveSize.coerceIn(0L, size.toLong())
                val digest = MessageDigest.getInstance("SHA-256")
                if (salt.isNotEmpty()) digest.update(salt)
                digest.update(bytes, 0, limit.toInt())
                val computed = digest.digest()
                val copyLen = minOf(computed.size, digestLen)
                System.arraycopy(computed, 0, bytes, digestAt, copyLen)
                return true
            }
            p += 16 + numBytes.toInt()
        }
        return null
    }

    // ---- 基础读写 ----

    private fun readU32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)

    private fun readU64(bytes: ByteArray, offset: Int): Long {
        val high = readU32(bytes, offset).toLong() and 0xFFFFFFFFL
        val low = readU32(bytes, offset + 4).toLong() and 0xFFFFFFFFL
        return (high shl 32) or low
    }

    private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun writeU64(bytes: ByteArray, offset: Int, value: Long) {
        writeU32(bytes, offset, (value ushr 32).toInt())
        writeU32(bytes, offset + 4, value.toInt())
    }

    private fun readCString(bytes: ByteArray, offset: Int, end: Int): String {
        if (offset < 0 || offset >= end) return ""
        var cursor = offset
        while (cursor < end && bytes[cursor] != 0.toByte()) cursor++
        return String(bytes, offset, cursor - offset, Charsets.UTF_8)
    }

    private fun readString(bytes: ByteArray, offset: Int, length: Int): String {
        val safeLength = length.coerceIn(0, bytes.size - offset)
        if (safeLength <= 0) return ""
        val endIndex = (offset until offset + safeLength).firstOrNull { bytes[it] == 0.toByte() }
            ?: offset + safeLength
        return String(bytes, offset, endIndex - offset, Charsets.UTF_8)
    }

    private fun align4(value: Int): Int = (value + 3) and 3.inv()

    /**
     * 把 cmdline 里的面板标识规整成节点名：
     * `qcom,mdss_dsi_o10u_42_02_0a_dsc_vid:` -> `qcom,mdss_dsi_o10u_42_02_0a_dsc_vid`
     */
    fun normalizePanelToken(activePanel: String?): String {
        val raw = activePanel?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        // 活跃面板文本可能被人类化过，取第一段看起来像节点名的内容。
        // cmdline 片段形如 `msm_drm.dsi_display0=qcom,mdss_dsi_..._vid:`，
        // 取等号右侧、去掉结尾冒号才是节点名。
        val candidate = raw.split(' ')
            .firstOrNull { it.contains("mdss_dsi_") || it.contains("dsi_") }
            ?: raw.substringBefore(' ')
        val token = candidate.substringAfterLast('=').trim()
        // cmdline 里面板名后可能紧跟 `:120hz` 等参数，节点名只到第一个冒号为止。
        return token.substringBefore(':').trim()
    }

    /** 刷新率/帧率允许的取值范围（Hz）。 */
    const val RATE_MIN = 1
    const val RATE_MAX = 1000

    /** DFPS 档位数量上限，够用且不会把 struct 块撑爆。 */
    const val MAX_DFPS_SLOTS = 16

    fun clockrateLabel(hz: Long): String =
        if (hz <= 0) "未知" else String.format(Locale.US, "%.1f MHz", hz / 1_000_000.0)
}
