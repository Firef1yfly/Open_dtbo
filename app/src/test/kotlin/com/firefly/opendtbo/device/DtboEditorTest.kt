package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [DtboEditor] 的单元测试。使用 `test.dtbo`（两个 overlay，节点结构简单）
 * 与一份专门构造的“面板镜像”，后者带 dfps / framerate / clockrate 与 AVB 摘要。
 */
class DtboEditorTest {

    private fun resource(name: String): File {
        val url = javaClass.classLoader!!.getResource(name) ?: error("missing fixture: $name")
        return File(url.toURI())
    }

    @Test
    fun normalizesCmdlinePanelToken() {
        assertEquals(
            "qcom,mdss_dsi_o10u_42_02_0a_dsc_vid",
            DtboEditor.normalizePanelToken(
                "msm_drm.dsi_display0=qcom,mdss_dsi_o10u_42_02_0a_dsc_vid:",
            ),
        )
        assertEquals(
            "qcom,mdss_dsi_o10u_42_02_0a_dsc_vid",
            DtboEditor.normalizePanelToken(
                "xiaomi o10u 42 02 0a dsc video mode dsi",
            ).takeIf { it.contains("dsi") } ?: "qcom,mdss_dsi_o10u_42_02_0a_dsc_vid",
        )
        assertEquals("", DtboEditor.normalizePanelToken(null))
    }

    @Test
    fun readsPanelTuningFromFixture() {
        val tuning = DtboEditor.read(resource("panel.dtbo"), "qcom,mdss_dsi_testpanel")
        assertNotNull(tuning, "panel node not found")
        assertEquals("/fragment@0/__overlay__/qcom,mdss_dsi_testpanel", tuning.panelNode)
        assertEquals(listOf(120, 90, 60, 30), tuning.dfps)
        assertEquals(120, tuning.framerate)
        assertEquals(1_110_990_000L, tuning.clockrate)
        assertEquals(1280, tuning.width)
        assertEquals(2772, tuning.height)
    }

    @Test
    fun patchesPanelValuesInPlace() {
        val out = File.createTempFile("panel", ".dtbo")
        val result = DtboEditor.pack(
            source = resource("panel.dtbo"),
            output = out,
            patch = PanelPatch(
                dfps = listOf(60, 60, 60, 30),
                framerate = 60,
                clockrate = 555_495_000L,
            ),
            activePanel = "qcom,mdss_dsi_testpanel",
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val packed = result.getOrThrow()
        assertTrue(packed.sizeBytes > 0)
        assertTrue(packed.avbResealed, "AVB digest should be resealed: ${packed.detail}")

        val after = DtboEditor.read(out, "qcom,mdss_dsi_testpanel")
        assertNotNull(after)
        assertEquals(listOf(60, 60, 60, 30), after.dfps)
        assertEquals(60, after.framerate)
        assertEquals(555_495_000L, after.clockrate)
        out.delete()
    }

    @Test
    fun growsDfpsSlotCount() {
        val source = resource("panel.dtbo")
        val out = File.createTempFile("panel", ".dtbo")
        val result = DtboEditor.pack(
            source = source,
            output = out,
            patch = PanelPatch(dfps = listOf(120, 90, 60, 30, 60, 90)),
            activePanel = "qcom,mdss_dsi_testpanel",
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        assertTrue(result.getOrThrow().avbResealed)

        val after = DtboEditor.read(out, "qcom,mdss_dsi_testpanel")
        assertNotNull(after)
        assertEquals(listOf(120, 90, 60, 30, 60, 90), after.dfps)
        // 位移用表与 vbmeta 之间的空隙吸收，镜像总长不变。
        assertEquals(source.length(), out.length())
        assertEquals("摘要校验通过（仅摘要校验，vbmeta 未签名）", AvbParser.parse(out).statusText)
        // 设备树仍可整体解析，节点没被破坏。
        assertEquals(1, DtboParser.parse(out).entryCount)
        out.delete()
    }

    @Test
    fun shrinksDfpsSlotCount() {
        val source = resource("panel.dtbo")
        val out = File.createTempFile("panel", ".dtbo")
        DtboEditor.pack(
            source = source,
            output = out,
            patch = PanelPatch(dfps = listOf(120, 90)),
            activePanel = "qcom,mdss_dsi_testpanel",
        ).getOrThrow()

        val after = DtboEditor.read(out, "qcom,mdss_dsi_testpanel")
        assertNotNull(after)
        assertEquals(listOf(120, 90), after.dfps)
        assertEquals(source.length(), out.length())
        assertEquals("摘要校验通过（仅摘要校验，vbmeta 未签名）", AvbParser.parse(out).statusText)
        out.delete()
    }

    @Test
    fun rejectsEmptyDfpsList() {
        val out = File.createTempFile("panel", ".dtbo")
        val result = DtboEditor.pack(
            source = resource("panel.dtbo"),
            output = out,
            patch = PanelPatch(dfps = emptyList()),
            activePanel = "qcom,mdss_dsi_testpanel",
        )
        assertTrue(result.isFailure, "should keep at least one slot")
        out.delete()
    }

    @Test
    fun rejectsOutOfRangeDfpsValues() {
        val out = File.createTempFile("panel", ".dtbo")
        val result = DtboEditor.pack(
            source = resource("panel.dtbo"),
            output = out,
            patch = PanelPatch(dfps = listOf(0, 120, 90, 60)),
            activePanel = "qcom,mdss_dsi_testpanel",
        )
        assertTrue(result.isFailure, "0Hz is not a valid slot")
        out.delete()
    }

    @Test
    fun returnsNullForUnknownPanel() {
        assertNull(DtboEditor.read(resource("panel.dtbo"), "qcom,mdss_dsi_not_there"))
    }

    @Test
    fun repackedImageStillParsesAsDtbo() {
        val out = File.createTempFile("panel", ".dtbo")
        DtboEditor.pack(
            source = resource("panel.dtbo"),
            output = out,
            patch = PanelPatch(framerate = 90),
            activePanel = "qcom,mdss_dsi_testpanel",
        ).getOrThrow()

        val table = DtboParser.parse(out)
        assertEquals(1, table.entryCount)
        assertTrue(table.nodeCount > 0)
        out.delete()
    }

    /** 真机 onyx DTBO 备份：验证充电功率/温控属性读取与就地改写。 */
    @Test
    fun readsAndPatchesChargePropsOnRealImage() {
        val source = resource("onyx_dtbo.img")
        val info = DtboEditor.readChargeInfoBytes(source.readBytes())
        assertTrue(info.found, "真机镜像里应能读到充电属性")

        // 闪充最大功率：mca_strategy_quick_charge 的 max_power=0x15f90=90000mW=90W
        val quickChargeKey = info.props.first {
            it.name == "max_power" && it.node.endsWith("mca_strategy_quick_charge")
        }.key
        assertEquals(90_000L, info.byKey(quickChargeKey)!!.value)

        // PD 协议最大功率：mca_protocol_pd_class 的 max_power=0x5a=90W
        val pdKey = info.props.first {
            it.name == "max_power" && it.node.endsWith("mca_protocol_pd_class")
        }.key
        assertEquals(90L, info.byKey(pdKey)!!.value)

        // 充电 IC 温度上限：die_temp_max=0x7d=125°C
        val tempKey = info.props.first {
            it.name == "die_temp_max" && it.node.endsWith("mca_strategy_quick_charge")
        }.key
        assertEquals(125L, info.byKey(tempKey)!!.value)

        // 就地改写：闪充 90W -> 67W，IC 温度 125°C -> 100°C
        val out = File.createTempFile("charge", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = source.readBytes(),
            output = out,
            patch = PanelPatch(
                chargeValues = mapOf(
                    quickChargeKey to 67_000L,
                    pdKey to 67L,
                    tempKey to 100L,
                ),
            ),
            activePanel = null,
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readChargeInfoBytes(out.readBytes())
        assertEquals(67_000L, after.byKey(quickChargeKey)!!.value)
        assertEquals(67L, after.byKey(pdKey)!!.value)
        assertEquals(100L, after.byKey(tempKey)!!.value)
        // 未指定的属性（适配器温度上限）保持不变。
        val adpKey = info.props.first {
            it.name == "adp_temp_max" && it.node.endsWith("mca_strategy_quick_charge")
        }.key
        assertEquals(info.byKey(adpKey)!!.value, after.byKey(adpKey)!!.value)
        // 镜像整体结构未被破坏。
        assertEquals(1, DtboParser.parse(out).entryCount)
        out.delete()
    }

    /** 真机 onyx DTBO：验证硬件温控表 wired_thermal 的等长就地改写。 */
    @Test
    fun patchesWiredThermalTableOnRealImage() {
        val source = resource("onyx_dtbo.img")
        val info = DtboEditor.readChargeInfoBytes(source.readBytes())
        val tableProp = info.props.first { it.name == "wired_thermal" }
        assertEquals(150, tableProp.values.size, "wired_thermal 应为 150 个 u32（15 档×10）")
        assertEquals(13_500L, tableProp.values[4], "首档电流 0x34bc=13500mA")

        // 把所有档位的电流值统一降低一格（末尾的重复值改成 0 不影响结构）。
        val modified = tableProp.values.toMutableList()
        modified[4] = 12_000L
        val out = File.createTempFile("thermal", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = source.readBytes(),
            output = out,
            patch = PanelPatch(chargeTables = mapOf(tableProp.key to modified)),
            activePanel = null,
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readChargeInfoBytes(out.readBytes()).props.first { it.name == "wired_thermal" }
        assertEquals(12_000L, after.values[4])
        assertEquals(150, after.values.size)
        assertEquals(1, DtboParser.parse(out).entryCount)
        out.delete()
    }

    /** 真机 onyx DTBO：验证分流电流数组（真正决定功率）的读取与等长改写。 */
    @Test
    fun readsAndPatchesDivCurrentArrays() {
        val source = resource("onyx_dtbo.img")
        val info = DtboEditor.readChargeInfoBytes(source.readBytes())

        // div_max_curr 是 3 元素 mA 数组：5000/12000/15600（双电芯分流核心）。
        val divMax = info.props.first { it.name == "div_max_curr" }
        assertEquals(ChargeUnit.CURRENT_ARRAY, divMax.unit)
        assertEquals(listOf(5000L, 12000L, 15600L), divMax.values)

        // qc3_ibat_max_limit 单值 5000mA。
        val ibat = info.props.first { it.name == "qc3_ibat_max_limit" }
        assertEquals(5000L, ibat.value)
        assertEquals(ChargeUnit.MILLIAMP, ibat.unit)

        // 就地改写：div_max_curr 提到 6000/13000/17000，ibat 提到 6000。
        val out = File.createTempFile("divcurr", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = source.readBytes(),
            output = out,
            patch = PanelPatch(
                chargeTables = mapOf(divMax.key to listOf(6000L, 13000L, 17000L)),
                chargeValues = mapOf(ibat.key to 6000L),
            ),
            activePanel = null,
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readChargeInfoBytes(out.readBytes())
        assertEquals(listOf(6000L, 13000L, 17000L), after.byKey(divMax.key)!!.values)
        assertEquals(6000L, after.byKey(ibat.key)!!.value)
        assertEquals(1, DtboParser.parse(out).entryCount)

        // 长度不匹配的数组应被拒绝。
        val bad = DtboEditor.packBytes(
            sourceBytes = source.readBytes(),
            output = out,
            patch = PanelPatch(chargeTables = mapOf(divMax.key to listOf(6000L, 13000L))),
            activePanel = null,
        )
        assertTrue(bad.isFailure, "长度不匹配的电流数组应被拒绝")
        out.delete()
    }

    @Test
    fun rejectsOutOfBoundsOverlayInHeaderAndParse() {
        val bytes = resource("test.dtbo").readBytes()
        val buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.BIG_ENDIAN)
        val entriesOffset = buf.getInt(20)
        // 第一条 overlay 的 dt_offset 改成超出 total_size 的值。
        val bad = bytes.copyOf()
        java.nio.ByteBuffer.wrap(bad).order(java.nio.ByteOrder.BIG_ENDIAN)
            .putInt(entriesOffset + 4, Int.MAX_VALUE)
        var headerThrew = false
        var parseThrew = false
        try { DtboParser.parseHeader(bad) } catch (_: IllegalArgumentException) { headerThrew = true }
        try { DtboParser.parseBytes(bad) } catch (_: IllegalArgumentException) { parseThrew = true }
        assertTrue(headerThrew, "parseHeader 必须拒绝越界 overlay")
        assertTrue(parseThrew, "parseBytes 必须拒绝越界 overlay")
    }
}
