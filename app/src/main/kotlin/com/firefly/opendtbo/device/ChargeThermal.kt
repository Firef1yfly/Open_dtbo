package com.firefly.opendtbo.device

/**
 * onyx（Redmi Turbo 4 Pro）电源/温控配置的静态模型，全部来自原版 DTBO 反编译后的属性。
 *
 * 语义依据同平台 MCA 驱动（mca_charger_thermal.h / mca_quick_charger.h）：
 * - wired_thermal 是 15 档 × 10 列的电流表（不是温度→电流的直接映射，档位由运行时
 *   thermal framework / HAL 通过 wired_ctrl_limit 写入）；
 * - 快充温区表 temp_para* 每段 11 个字段：起止温度、迟滞、满速电流、normal/ffc 浮充电压
 *   以及两条电压-电流曲线名称。
 */

/** 有线充电温控表的一行（10 列均为 mA，档位 1..15 对应行 0..14）。 */
data class WiredThermalRow(
    val level: Int,
    val buck5vIn: Int,
    val buck9vIn: Int,
    val buck5vIch: Int,
    val buck9vIch: Int,
    val div1Single: Int,
    val div1Multi: Int,
    val div2Single: Int,
    val div2Multi: Int,
    val div4Single: Int,
    val div4Multi: Int,
) {
    /** 本档 CP 路径的最大电流（取 DIV 六列最大值）。 */
    val maxDivCurrent: Int
        get() = maxOf(
            div1Single, div1Multi, div2Single, div2Multi, div4Single, div4Multi,
        )
}

/** 快充曲线上的一个点：电压(mV)、最大电流(mA)、最小电流(mA)。 */
data class ChargeCurvePoint(
    val voltageMv: Int,
    val currentMaxMa: Int,
    val currentMinMa: Int,
)

/**
 * 曲线来源：属性 key（"节点路径|属性名"）与曲线点。
 * [key] 非空时可在打包时按该属性改写（长度不变的等长改写）；
 * 空串表示该曲线不可定位/不可改（例如 derivative name 节点缺失）。
 */
data class ChargeCurve(
    val key: String = "",
    val points: List<ChargeCurvePoint> = emptyList(),
) {
    val editable: Boolean get() = key.isNotEmpty() && points.isNotEmpty()
}

/** 一个电池温度段：温度范围、满速电流上限与 normal/FFC 电压-电流曲线。 */
data class ChargeTempRange(
    val lowC: Int,
    val highC: Int,
    val lowHysteresisC: Int,
    val highHysteresisC: Int,
    val maxCurrentMa: Int,
    val normalFvMv: Int,
    val ffcFvMv: Int,
    val normalCurve: List<ChargeCurvePoint>,
    val ffcCurve: List<ChargeCurvePoint>,
    /** 曲线属性定位（属性名 key），可改写时非空。 */
    val normalCurveKey: String = "",
    val ffcCurveKey: String = "",
    /** 该温区在 temp_para 字符串中的字段位置（用于高亮/定位，不作改写）。 */
    val tempParaName: String = "",
) {
    /** 该段是否禁充（max_current == 0）。 */
    val blocked: Boolean get() = maxCurrentMa <= 0

    /** 该温区电流上限对应的快充功率档（据同平台驱动 sic_init_list 换算）。 */
    val powerTierLabel: String get() = ChargePowerTiers.label(maxCurrentMa)
}

/** 一个电池型号（atl / lwn）对应的完整快充温控配置。 */
data class ChargeTempProfile(
    val batteryId: String,
    val tempParaName: String,
    val ranges: List<ChargeTempRange>,
) {
    /** 各温区最大电流的最大值（本机为 15600 mA）。 */
    val peakCurrentMa: Int get() = ranges.maxOfOrNull { it.maxCurrentMa } ?: 0

    /** 满速温区：达到峰值电流的温区（不含禁充区）。 */
    val fullSpeedRanges: List<ChargeTempRange>
        get() = ranges.filter { it.maxCurrentMa > 0 && it.maxCurrentMa == peakCurrentMa }
}

/**
 * 适配器功率档 → 初始充电电流上限（来自同平台驱动 mca_charger_thermal.h 的
 * `sic_init_list`：{33W,6600mA} {67W,12400mA} {90W,15600mA} {120W,22000mA}）。
 * 用于把 wired_thermal 每档的 CP 电流上限换算成「可支撑的快充功率档」。
 */
data class PowerTier(val watt: Int, val initFccMa: Int)

object ChargePowerTiers {
    val LIST: List<PowerTier> = listOf(
        PowerTier(33, 6600),
        PowerTier(67, 12400),
        PowerTier(90, 15600),
        PowerTier(120, 22000),
    )

    /** 电流上限可支撑的最高功率档；低于最低档时返回 null（低于 33W 档）。 */
    fun forCurrent(currentMa: Int): PowerTier? =
        LIST.lastOrNull { currentMa >= it.initFccMa }

    /** 标注文案，如「67W 档（≥12400mA）」；低于最低档返回「低于 33W 档」。 */
    fun label(currentMa: Int): String {
        val tier = forCurrent(currentMa) ?: return "低于 33W 档"
        return "${tier.watt}W 档（≥${tier.initFccMa}mA）"
    }
}

/**
 * 电池/充电温控墙、温控曲线与满速范围的完整静态视图。
 *
 * 数据全部来自 DTBO；运行时实际生效档位（wired_ctrl_limit）与温度读数由
 * BatteryCollector 从 sysfs 读取，两者在界面里对照展示。
 */
data class ChargeThermalInfo(
    val profiles: List<ChargeTempProfile>,
    val wiredThermal: List<WiredThermalRow>,
    val maxPowerMw: Long?,
    val dieTempMaxC: Int?,
    val adpTempMaxC: Int?,
    val ffcTempLowC: Int?,
    val ffcTempHighC: Int?,
    val ovpFfcMv: Int?,
    val ovpNormalMv: Int?,
    val ovpHysMv: Int?,
    val minVbatMv: Int?,
    val maxVbatMv: Int?,
    val rechargeVbatMv: Int?,
    val antiburnTriggerC: Int?,
    val antiburnRechargeC: Int?,
    val boardTempMaxC: Int?,
    val combSensorboardTriggerC: Int?,
    val combRateTriggerC: Int?,
    val maxTempRatePerSec: Int?,
    /**
     * 各阈值字段对应的 DTBO 属性定位 key（"节点路径|属性名"）。
     * 非空 = 该字段可在本页改写并打包刷入（改动后重启生效）；缺失 = 只读展示。
     */
    val fieldKeys: Map<String, String> = emptyMap(),
    /** wired_thermal 属性的定位 key（"节点路径|属性名"）；为空表示只读。 */
    val wiredKey: String = "",
    /** temp_para 字符串属性的定位 key（"节点路径|属性名"）；仅整段改写时才用。 */
    val tempParaKey: String = "",
) {
    val found: Boolean get() = profiles.isNotEmpty() || wiredThermal.isNotEmpty()

    /** 主电池型号配置（目录里的第一个，通常为 atl）。 */
    val primary: ChargeTempProfile? get() = profiles.firstOrNull()

    /** 满速范围：所有接近峰值的温区。 */
    val fullSpeedRanges: List<ChargeTempRange>
        get() = primary?.fullSpeedRanges.orEmpty()

    /** 某阈值字段的 DTBO 属性 key；不存在返回 null（只读）。 */
    fun keyOf(field: String): String? = fieldKeys[field]?.takeIf { it.isNotEmpty() }
}
