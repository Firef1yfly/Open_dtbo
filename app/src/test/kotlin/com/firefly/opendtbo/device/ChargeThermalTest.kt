package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 真机 onyx DTBO 镜像上验证充电温控墙 / 温控曲线 / 满速范围的静态解析。
 * 断言语义来自同平台驱动 mca_charger_thermal.h / mca_quick_charger.h。
 */
class ChargeThermalTest {

    private fun source(): ByteArray {
        val url = javaClass.classLoader!!.getResource("onyx_dtbo.img")
            ?: error("missing fixture: onyx_dtbo.img")
        return File(url.toURI()).readBytes()
    }

    @Test
    fun readsWiredThermalTableAs15LevelsBy10Columns() {
        val thermal = DtboEditor.readChargeThermalBytes(source())
        assertTrue(thermal.found)
        assertEquals(15, thermal.wiredThermal.size, "wired_thermal 应为 15 档 × 10 列")
        val first = thermal.wiredThermal.first()
        assertEquals(1, first.level)
        assertEquals(1900, first.buck5vIn)
        assertEquals(1500, first.buck9vIn)
        assertEquals(1900, first.buck5vIch)
        assertEquals(3000, first.buck9vIch)
        assertEquals(13500, first.div1Single)
        assertEquals(13500, first.div4Multi)
        assertEquals(13500, first.maxDivCurrent)
        val last = thermal.wiredThermal.last()
        assertEquals(15, last.level)
        assertEquals(1000, last.buck5vIn)
        assertEquals(500, last.buck9vIn)
        assertEquals(1000, last.buck5vIch)
        assertEquals(1000, last.buck9vIch)
        assertEquals(500, last.maxDivCurrent)
    }

    @Test
    fun readsHardWallsFromDtbo() {
        val t = DtboEditor.readChargeThermalBytes(source())
        assertEquals(90_000L, t.maxPowerMw)
        assertEquals(125, t.dieTempMaxC)
        assertEquals(125, t.adpTempMaxC)
        assertEquals(4570, t.ovpFfcMv)
        assertEquals(4520, t.ovpNormalMv)
        assertEquals(15, t.ovpHysMv)
        assertEquals(15, t.ffcTempLowC)
        assertEquals(48, t.ffcTempHighC)
        assertEquals(65, t.antiburnTriggerC)
        assertEquals(55, t.antiburnRechargeC)
        assertEquals(50, t.boardTempMaxC)
    }

    @Test
    fun readsTempProfilesAndFullSpeedRanges() {
        val t = DtboEditor.readChargeThermalBytes(source())
        assertTrue(t.profiles.isNotEmpty(), "应解析出至少一个电池型号的 temp_para")
        val primary = t.primary
        assertNotNull(primary)
        // 峰值电流 15600 mA，满速温区 20~35 / 35~40 / 40~48。
        assertEquals(15600, primary.peakCurrentMa)
        val ranges = primary.fullSpeedRanges.map { it.lowC to it.highC }
        assertTrue(ranges.contains(20 to 35), "满速温区应包含 20~35°C，实际 $ranges")
        assertTrue(ranges.contains(35 to 40), "满速温区应包含 35~40°C，实际 $ranges")
        assertTrue(ranges.contains(40 to 48), "满速温区应包含 40~48°C，实际 $ranges")

        // 20~35°C 段有 FFC 曲线，首个点电压 4123mV、最大电流 15600mA。
        val range = primary.ranges.first { it.lowC == 20 && it.highC == 35 }
        assertTrue(range.ffcCurve.isNotEmpty(), "20~35°C 段应有 FFC 电压-电流曲线")
        assertEquals(4123, range.ffcCurve.first().voltageMv)
        assertEquals(15600, range.ffcCurve.first().currentMaxMa)
        assertEquals(0, range.lowHysteresisC)
        assertEquals(0, range.highHysteresisC)
    }

    @Test
    fun exposesCurveKeysAndPowerTiers() {
        val t = DtboEditor.readChargeThermalBytes(source())
        val range = t.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        assertTrue(range.ffcCurveKey.isNotEmpty(), "FFC 曲线应带可定位的属性 key")
        assertTrue(range.ffcCurveKey.contains("ffc_para1_20_35"), "实际 key=${range.ffcCurveKey}")
        assertTrue(range.normalCurveKey.isNotEmpty(), "普通曲线应带可定位的属性 key")
        // 功率档标注：15600 mA → 90W 档；13500 mA → 67W 档。
        assertEquals("90W 档（≥15600mA）", ChargePowerTiers.label(15600))
        assertEquals("67W 档（≥12400mA）", ChargePowerTiers.label(13500))
        assertEquals("低于 33W 档", ChargePowerTiers.label(500))
        // 温控表 key 与字段 key 可定位。
        assertTrue(t.wiredKey.isNotEmpty(), "wired_thermal 应带可定位 key")
        assertTrue(t.keyOf("dieTempMaxC")?.isNotEmpty() == true, "dieTempMaxC 应可定位")
        assertTrue(t.keyOf("ovpFfcMv")?.isNotEmpty() == true, "ovpFfcMv 应可定位")
    }

    @Test
    fun patchesCurvePropertyWithSameLength() {
        val src = source()
        val t = DtboEditor.readChargeThermalBytes(src)
        val range = t.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        val key = range.ffcCurveKey
        assertTrue(key.isNotEmpty(), "缺 FFC 曲线 key")

        // 把首个点的最大电流从 15600 降到 1200（位数变少，用空格补足等长）。
        val modified = range.ffcCurve.mapIndexed { i, p ->
            if (i == 0) p.copy(currentMaxMa = 1200) else p
        }
        val out = File.createTempFile("curve", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = src,
            output = out,
            patch = PanelPatch(chargeCurves = mapOf(key to modified)),
            activePanel = null,
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readChargeThermalBytes(out.readBytes())
        val afterRange = after.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        assertEquals(1200, afterRange.ffcCurve.first().currentMaxMa)
        // 其余点不变
        assertEquals(range.ffcCurve[1].currentMaxMa, afterRange.ffcCurve[1].currentMaxMa)
        out.delete()
    }

    @Test
    fun rejectsCurvePatchWhenNewValueNeedsMoreBytesThanTokenAllows() {
        val src = source()
        val t = DtboEditor.readChargeThermalBytes(src)
        val range = t.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        val key = range.ffcCurveKey
        // 首个 token 原本 4 字节（"4123"），改成 12345（5 字节）必须被拒绝。
        val modified = range.ffcCurve.mapIndexed { i, p ->
            if (i == 0) p.copy(voltageMv = 12345) else p
        }
        val out = File.createTempFile("curvebad", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = src,
            output = out,
            patch = PanelPatch(chargeCurves = mapOf(key to modified)),
            activePanel = null,
        )
        assertTrue(result.isFailure, "超长数值应被拒绝（等长改写约束）")
        out.delete()
    }


    @Test
    fun rejectsCurvePatchWithNegativeValueAnywhere() {
        // 校验必须覆盖全部字段（此前只检查首值 idx==0，后两个字段为负会被写进镜像）。
        val src = source()
        val t = DtboEditor.readChargeThermalBytes(src)
        val range = t.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        val key = range.ffcCurveKey
        // 首点 currentMinMa 置负 → 应拒绝。
        val negMin = range.ffcCurve.mapIndexed { i, p -> if (i == 0) p.copy(currentMinMa = -1) else p }
        val out1 = File.createTempFile("curve_negmin", ".dtbo")
        val r1 = DtboEditor.packBytes(src, out1, PanelPatch(chargeCurves = mapOf(key to negMin)), null)
        assertTrue(r1.isFailure, "首点最小电流为负应被拒绝")
        out1.delete()

        // 第二个点 voltage 置负 → 应拒绝（避免字段错位写入）。
        val negVolt = range.ffcCurve.mapIndexed { i, p -> if (i == 1) p.copy(voltageMv = -1) else p }
        val out2 = File.createTempFile("curve_negvolt", ".dtbo")
        val r2 = DtboEditor.packBytes(src, out2, PanelPatch(chargeCurves = mapOf(key to negVolt)), null)
        assertTrue(r2.isFailure, "后续点电压为负应被拒绝")
        out2.delete()
    }

    @Test
    fun curvePatchKeepsAvbVerificationWhenUnsigned() {
        // 曲线等长改写不改长度，但仍应触发 AVB hash descriptor 重算（AVB 形式未签名时）。
        val src = source()
        val t = DtboEditor.readChargeThermalBytes(src)
        val range = t.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        val key = range.ffcCurveKey
        val modified = range.ffcCurve.mapIndexed { i, p ->
            if (i == 0) p.copy(currentMaxMa = 1200) else p
        }
        val out = File.createTempFile("curve_avb", ".dtbo")
        val result = DtboEditor.packBytes(src, out, PanelPatch(chargeCurves = mapOf(key to modified)), null)
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val info = AvbParser.parseBytes(out.readBytes())
        // 重读镜像后 AVB 校验应仍然通过（内容变化后 hash descriptor 已重算）。
        // verified 为 null 表示镜像无 AVB 元数据，此时该断言不适用。
        val verified = info.verified
        assertTrue(verified == null || verified, "曲线改写后 AVB 校验应通过，实际 verified=$verified")
        out.delete()
    }

    @Test
    fun curvePatchWorksTogetherWithValueAndTablePatches() {
        val src = source()
        val t = DtboEditor.readChargeThermalBytes(src)
        val range = t.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }
        val curveKey = range.ffcCurveKey
        val valueKey = t.keyOf("dieTempMaxC")!!
        val tableKey = t.wiredKey
        assertTrue(curveKey.isNotEmpty() && tableKey.isNotEmpty())

        val modifiedCurve = range.ffcCurve.mapIndexed { i, p ->
            if (i == 0) p.copy(currentMaxMa = 1200) else p
        }
        val modifiedWired = t.wiredThermal.flatMap { r ->
            listOf(
                r.buck5vIn, r.buck9vIn, r.buck5vIch, r.buck9vIch,
                r.div1Single, r.div1Multi, r.div2Single, r.div2Multi,
                r.div4Single, r.div4Multi,
            ).map { it.toLong() }
        }
        val out = File.createTempFile("curve_mixed", ".dtbo")
        val result = DtboEditor.packBytes(
            src, out,
            PanelPatch(
                chargeCurves = mapOf(curveKey to modifiedCurve),
                chargeValues = mapOf(valueKey to 100L),
                chargeTables = mapOf(tableKey to modifiedWired),
            ),
            null,
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readChargeThermalBytes(out.readBytes())
        assertEquals(1200, after.primary!!.ranges.first { it.lowC == 20 && it.highC == 35 }.ffcCurve.first().currentMaxMa)
        assertEquals(100, after.dieTempMaxC)
        assertEquals(15, after.wiredThermal.size)
        out.delete()
    }


}
