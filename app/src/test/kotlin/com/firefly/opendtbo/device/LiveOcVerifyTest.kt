package com.firefly.opendtbo.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveOcVerifyTest {
    private val V = LiveOcVerifyEvaluator

    @Test
    fun moduleLoadedChecksFirstFieldExactly() {
        val proc = """
            oc136b 16384 0 - Live 0x0000000000000000 (O)
            other 1234 0 - Live 0x0000000000000000 (O)
        """.trimIndent()
        assertTrue(V.moduleLoaded(proc, "oc136b").passed)
        assertFalse(V.moduleLoaded(proc, "oc136").passed)
        assertFalse(V.moduleLoaded("", "oc136b").passed)
        assertTrue(V.moduleLoaded("  oc136b  1 0 - Live", "oc136b").passed)
    }

    @Test
    fun dmesgAndDisplayContainsSupportPatterns() {
        val dmesg = "[  12.3] OC136 IN-PLACE REWRITE done\n[  12.4] other"
        assertTrue(V.dmesgContains(dmesg, "OC136 IN-PLACE REWRITE").passed)
        assertFalse(V.dmesgContains(dmesg, "NOT THERE").passed)
        assertTrue(V.dmesgContains(dmesg, "OC[0-9]+ IN-PLACE").passed)

        val display = "DisplayModeRecord{id=1, fps=135.0}\n"
        assertTrue(V.dumpsysDisplayContains(display, "DisplayModeRecord").passed)
        assertFalse(V.dumpsysDisplayContains(display, "MissingRecord").passed)
    }

    @Test
    fun drmModesContainChecksExpect() {
        val modes = "1280x2772x60vid\n1280x2772x120vid\n1280x2772x135vid\n"
        assertTrue(V.drmModesContain(modes, "135vid").passed)
        assertFalse(V.drmModesContain(modes, "144vid").passed)
    }

    @Test
    fun activeModeFpsParsesVsyncRate() {
        val dump = "DisplayDevice: activeMode={id=1, width=1280, height=2772, refreshRate=135.0, vsyncRate=135.00}\n"
        assertTrue(V.activeModeFps(dump, 135.0).passed)
        assertFalse(V.activeModeFps(dump, 120.0).passed)
        assertTrue(V.activeModeFps(dump, 133.0, listOf(131, 137)).passed)
        assertFalse(V.activeModeFps("no active mode", 135.0).passed)
    }

    @Test
    fun baseModeRenderFpsParsesRenderUpperBound() {
        val dump = "mDisplayModeSpecs={id=1 render:(0.0 120.0) physicalDisplayMode=...}\n" +
            "mDisplayModeSpecs={id=2 render:(0.0 60.0) physicalDisplayMode=...}\n"
        val pass = V.baseModeRenderFps(dump, 120.0)
        assertTrue(pass.passed)
        assertEquals("120", pass.actual)
        assertFalse(V.baseModeRenderFps(dump, 135.0).passed)
        assertFalse(V.baseModeRenderFps("nothing", 120.0).passed)
    }

    @Test
    fun surfaceflingerFpsCurParsesFpsLine() {
        val dump = "FPS min: 0 max: 135 cur: 135.00\n"
        assertTrue(V.surfaceflingerFpsCur(dump, 135.0).passed)
        assertFalse(V.surfaceflingerFpsCur(dump, 120.0).passed)
        assertTrue(V.surfaceflingerFpsCur("FPS min:0 max:120 cur:60", 60.0).passed)
        assertFalse(V.surfaceflingerFpsCur("no fps", 135.0).passed)
    }

    @Test
    fun appTextParsesNumberFromPatternAndTolerance() {
        val xml = """
            <hierarchy>
              <node index="0" text="当前刷新率 135Hz" resource-id="com.hm.fps:id/fps" />
              <node index="1" text="其他 60Hz" />
            </hierarchy>
        """.trimIndent()
        assertTrue(V.appText(xml, "当前刷新率 [0-9]+", 135.0, listOf(120, 135)).passed)
        assertTrue(V.appText(xml, "当前刷新率 [0-9]+", 133.0, listOf(133, 137)).passed)
        assertFalse(V.appText(xml, "当前刷新率 [0-9]+", 120.0, listOf(118, 122)).passed)
        assertFalse(V.appText(xml, "不存在 [0-9]+", 135.0, listOf(133, 137)).passed)
        // pattern 只匹配文字标签时，退化为取命中行首个数字
        assertTrue(V.appText("""<node text="FPS 135" />""", "FPS", 135.0).passed)
        assertFalse(V.appText(xml, "[", 135.0, listOf(133, 137)).passed)
    }

    @Test
    fun fpsToleranceListSemanticsInclusiveInterval() {
        // [120, 135] 为闭区间：端点 120 与 135 都通过，110 不通过
        assertTrue(V.fpsWithin(135.0, 135.0, listOf(120, 135)))
        assertTrue(V.fpsWithin(120.0, 135.0, listOf(120, 135)))
        assertFalse(V.fpsWithin(110.0, 135.0, listOf(120, 135)))
        // 单元素保留对称容差语义，空数组要求精确匹配
        assertTrue(V.fpsWithin(133.0, 135.0, listOf(2)))
        assertFalse(V.fpsWithin(132.0, 135.0, listOf(2)))
        assertTrue(V.fpsWithin(135.0, 135.0, emptyList()))
        assertFalse(V.fpsWithin(134.0, 135.0, emptyList()))
    }

    @Test
    fun commandTransferFailedCountAndBaseline() {
        val clean = "kernel: normal line\n"
        assertEquals(0, V.commandTransferFailedCount(clean))
        assertTrue(V.noCommandTransferFailed(clean, 0).passed)

        val bad = "Command transfer failed\nCommand transfer failed\n"
        assertEquals(2, V.commandTransferFailedCount(bad))
        assertFalse(V.noCommandTransferFailed(bad, 0).passed)
        assertTrue(V.noCommandTransferFailed(bad, 2).passed)
        // 计数为 0 时即使基线非 0 也通过
        assertTrue(V.noCommandTransferFailed(clean, 5).passed)
    }

    @Test
    fun failedModeCountNotGrowingAgainstBaseline() {
        val clean = "ok\n"
        assertEquals(0, V.failedModeCount(clean))
        assertTrue(V.failedModeCountNotGrowing(clean, 0).passed)

        val bad = "dsi_display_find_mode failed to find mode\nfailed to find mode\nfailed to find mode\n"
        assertEquals(3, V.failedModeCount(bad))
        assertFalse(V.failedModeCountNotGrowing(bad, 2).passed)
        assertTrue(V.failedModeCountNotGrowing(bad, 3).passed)
    }

    @Test
    fun fpsFormattingMatchesScriptLiteral() {
        assertEquals("135", V.formatFps(135.0))
        assertEquals("135.5", V.formatFps(135.5))
        assertEquals("1", LiveOcFlowScript.msToSeconds(1000))
        assertEquals("0.5", LiveOcFlowScript.msToSeconds(500))
        assertEquals("0", LiveOcFlowScript.msToSeconds(0))
    }
}
