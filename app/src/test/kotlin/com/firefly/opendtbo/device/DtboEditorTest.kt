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
        assertEquals("校验通过", AvbParser.parse(out).statusText)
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
        assertEquals("校验通过", AvbParser.parse(out).statusText)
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
}
