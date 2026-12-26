package com.firefly.opendtbo.device

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 跨机型适配回归测试：多 overlay、多 timing、无 DFPS、无 AVB footer、
 * 分区尾部零填充、面板标识变体（模拟小米 13 Ultra / Xiaomi 17 等非 onyx 设备）。
 */
class CrossDeviceTest {

    private fun resource(name: String): File {
        val url = javaClass.classLoader!!.getResource(name) ?: error("missing fixture: $name")
        return File(url.toURI())
    }

    /** 构造一个 FDT blob（大端），节点路径与属性列表由调用方给定。 */
    private class FdtBuilder {
        private val strings = mutableListOf<String>()
        private val offsets = mutableMapOf<String, Int>()
        private val text = StringBuilder()
        private val struct = java.io.ByteArrayOutputStream()
        private val headerSize = 40

        private fun u32(v: Int) {
            struct.write((v ushr 24) and 0xff)
            struct.write((v ushr 16) and 0xff)
            struct.write((v ushr 8) and 0xff)
            struct.write(v and 0xff)
        }

        /** FDT token 都相对 FDT 头起始 4 字节对齐。 */
        private fun alignToken() {
            while ((headerSize + struct.size()) % 4 != 0) struct.write(0)
        }

        private fun nameOff(name: String): Int {
            val existing = offsets[name]
            if (existing != null) return existing
            val off = text.length
            offsets[name] = off
            strings.add(name)
            text.append(name).append('\u0000')
            return off
        }

        fun beginNode(name: String) {
            u32(1)
            struct.write(name.toByteArray(Charsets.UTF_8))
            struct.write(0)
            alignToken()
        }

        fun endNode() = u32(2)

        fun prop(name: String, value: ByteArray) {
            u32(3)
            u32(value.size)
            val off = nameOff(name)
            u32(off)
            struct.write(value)
            alignToken()
        }

        fun propU32(name: String, vararg values: Int) {
            val b = ByteBuffer.allocate(values.size * 4).order(ByteOrder.BIG_ENDIAN)
            values.forEach { b.putInt(it) }
            prop(name, b.array())
        }

        fun propStr(name: String, value: String) = prop(name, value.toByteArray(Charsets.UTF_8) + byteArrayOf(0))

        fun build(): ByteArray {
            u32(9)
            alignToken()
            val structBytes = struct.toByteArray()
            val strBytes = text.toString().toByteArray(Charsets.UTF_8)
            val offStruct = headerSize
            val offStrings = align(headerSize + structBytes.size)
            val total = offStrings + strBytes.size
            val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
            buf.putInt(0xd00dfeed.toInt())
            buf.putInt(total)
            buf.putInt(offStruct)
            buf.putInt(offStrings)
            buf.putInt(0) // off_mem_rsvmap
            buf.putInt(0x11)
            buf.putInt(0x10)
            buf.putInt(0)
            buf.putInt(structBytes.size)
            buf.putInt(strBytes.size)
            buf.position(offStruct)
            buf.put(structBytes)
            buf.position(offStrings)
            buf.put(strBytes)
            return buf.array()
        }

        private fun align(v: Int) = (v + 3) and 3.inv()
    }

    private fun buildDtbo(
        overlays: List<ByteArray>,
        withAvb: Boolean = false,
        partitionSize: Int = 0,
    ): ByteArray {
        val headerSize = 32
        val entrySize = 32
        val entriesOffset = headerSize
        val bodyStart = entriesOffset + overlays.size * entrySize
        var cursor = bodyStart
        val entries = overlays.map { fdt ->
            val padded = (cursor + 4095) / 4096 * 4096
            val start = padded
            val entry = ByteBuffer.allocate(entrySize).order(ByteOrder.BIG_ENDIAN)
                .putInt(fdt.size).putInt(start).putInt(0).putInt(0)
                .putInt(0).putInt(0).putInt(0).putInt(0).array()
            cursor = start + fdt.size
            entry to (start to fdt)
        }
        val dataEnd = cursor
        val vbmetaOff = (dataEnd + 4095) / 4096 * 4096
        val footerOff = vbmetaOff + 4096
        val size = if (partitionSize > 0) partitionSize else footerOff + 64
        require(size >= footerOff + 64)
        val out = ByteArray(size)
        fun putU32(off: Int, v: Int) {
            out[off] = (v ushr 24).toByte(); out[off + 1] = (v ushr 16).toByte()
            out[off + 2] = (v ushr 8).toByte(); out[off + 3] = v.toByte()
        }
        fun putU64(off: Int, v: Long) {
            putU32(off, (v ushr 32).toInt()); putU32(off + 4, v.toInt())
        }
        val totalSize = if (withAvb) footerOff + 64 else dataEnd
        putU32(0, 0xd7b7ab1e.toInt())
        putU32(4, totalSize)
        putU32(8, headerSize)
        putU32(12, entrySize)
        putU32(16, overlays.size)
        putU32(20, entriesOffset)
        putU32(24, 4096)
        putU32(28, 0)
        entries.forEachIndexed { i, (entry, pair) ->
            System.arraycopy(entry, 0, out, entriesOffset + i * entrySize, entrySize)
            System.arraycopy(pair.second, 0, out, pair.first, pair.second.size)
        }
        if (withAvb) {
            val h = ByteBuffer.allocate(256).order(ByteOrder.BIG_ENDIAN)
            h.put("AVB0".toByteArray(Charsets.US_ASCII))
            h.putInt(1); h.putInt(0) // required version
            h.putLong(0) // auth block size
            h.putLong(0) // aux block size
            h.putInt(0) // algorithm NONE
            h.position(96); h.putLong(0) // descriptors offset
            h.position(104); h.putLong(0) // descriptors size
            h.position(128); h.put("avbtool 1.4.0".toByteArray(Charsets.UTF_8))
            System.arraycopy(h.array(), 0, out, vbmetaOff, 256)
            // footer at footerOff: magic, ver_major, ver_minor, original_image_size,
            // vbmeta_offset, vbmeta_size, rollback_index, flags, rollback_index_location, release_string, reserved
            System.arraycopy("AVBf".toByteArray(Charsets.US_ASCII), 0, out, footerOff, 4)
            putU32(footerOff + 4, 1); putU32(footerOff + 8, 0)
            putU64(footerOff + 12, totalSize.toLong())
            putU64(footerOff + 20, vbmetaOff.toLong())
            putU64(footerOff + 28, 256L)
            System.arraycopy("avbtool 1.4.0".toByteArray(Charsets.UTF_8), 0, out, footerOff + 40, 13)
        }
        return out
    }

    private fun panelFdt(
        nodeName: String,
        dfps: List<Int>? = listOf(120, 90, 60, 30),
        timings: List<Pair<String, Pair<Int, Long>>> = listOf("timing@0" to (120 to 1_110_990_000L)),
        withPanelName: Boolean = true,
        withWidthHeight: Boolean = true,
    ): ByteArray = FdtBuilder().apply {
        beginNode("")
        beginNode("fragment@0")
        beginNode("__overlay__")
        beginNode(nodeName)
        if (withPanelName) propStr("qcom,mdss-dsi-panel-name", "test $nodeName panel")
        if (dfps != null) propU32("qcom,dsi-supported-dfps-list", *dfps.map { it shl 0 }.toIntArray())
        beginNode("qcom,mdss-dsi-display-timings")
        timings.forEach { (name, pair) ->
            beginNode(name)
            if (withWidthHeight) {
                propU32("qcom,mdss-dsi-panel-width", 1440)
                propU32("qcom,mdss-dsi-panel-height", 3200)
            }
            propU32("qcom,mdss-dsi-panel-framerate", pair.first)
            propU32("qcom,mdss-dsi-panel-clockrate", pair.second.toInt())
            endNode()
        }
        endNode()
        endNode()
        endNode()
        endNode()
    }.build()

    @Test
    fun readsPanelFromSecondOverlay() {
        val dummy = panelFdt("qcom,mdss_dsi_unrelated_panel", dfps = null, timings = emptyList())
        val real = panelFdt("qcom,mdss_dsi_nt37801_wqhd_plus_vid")
        val img = buildDtbo(listOf(dummy, real), withAvb = true)
        val table = DtboParser.parseBytes(img)
        assertEquals(2, table.entryCount)
        assertTrue(table.nodeCount > 0)

        val tuning = DtboEditor.readBytes(img, "qcom,mdss_dsi_nt37801_wqhd_plus_vid")
        assertNotNull(tuning)
        assertEquals(120, tuning.framerate)
        assertEquals(1_110_990_000L, tuning.clockrate)
        assertEquals(listOf(120, 90, 60, 30), tuning.dfps)
        assertEquals(1440, tuning.width)
        assertEquals(3200, tuning.height)
    }

    @Test
    fun readsPanelWithoutDfpsAndSelectsHighestTiming() {
        val fdt = panelFdt(
            "qcom,mdss_dsi_nt37801_wqhd_plus_cmd",
            dfps = null,
            timings = listOf(
                "timing@0" to (120 to 1_110_990_000L),
                "timing@1" to (90 to 800_000_000L),
                "timing@2" to (60 to 555_495_000L),
            ),
        )
        val img = buildDtbo(listOf(fdt))
        val tuning = DtboEditor.readBytes(img, "qcom,mdss_dsi_nt37801_wqhd_plus_cmd")
        assertNotNull(tuning)
        assertEquals(3, tuning.timingRates.size)
        assertEquals(120, tuning.timingRates.first { it.node.contains("timing@0") }.framerate)
        assertEquals(120, tuning.framerate)
        assertTrue(!tuning.hasDfpsProp)
        assertTrue(tuning.dfps.isEmpty())

        val out = File.createTempFile("nodfps", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = img,
            output = out,
            patch = PanelPatch(framerate = 144, clockrate = 1_250_000_000L),
            activePanel = "qcom,mdss_dsi_nt37801_wqhd_plus_cmd",
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readBytes(out.readBytes(), "qcom,mdss_dsi_nt37801_wqhd_plus_cmd")
        assertNotNull(after)
        assertEquals(144, after.framerate)
        assertEquals(1_250_000_000L, after.clockrate)
        // 默认主时序 timing@0 被改写，其余 DFPS 派生档保持不变。
        assertEquals(144, after.timingRates.first { it.node.contains("timing@0") }.framerate)
        assertEquals(90, after.timingRates.first { it.node.contains("timing@1") }.framerate)
        out.delete()
    }

    @Test
    fun selectsExplicitTimingNode() {
        val fdt = panelFdt(
            "qcom,mdss_dsi_multi_timing",
            timings = listOf("timing@0" to (120 to 1_110_990_000L), "timing@1" to (144 to 1_250_000_000L)),
        )
        val img = buildDtbo(listOf(fdt))
        val tuning = DtboEditor.readBytes(img, "qcom,mdss_dsi_multi_timing")
        assertNotNull(tuning)
        val target = tuning.timingRates.first { it.framerate == 120 }.node
        val out = File.createTempFile("timing", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = img,
            output = out,
            patch = PanelPatch(timingNode = target, framerate = 135, clockrate = 1_250_000_000L),
            activePanel = "qcom,mdss_dsi_multi_timing",
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        val after = DtboEditor.readBytes(out.readBytes(), "qcom,mdss_dsi_multi_timing")
        assertNotNull(after)
        assertEquals(135, after.timingRates.first { it.node == target }.framerate)
        assertEquals(144, after.timingRates.first { it.framerate == 144 }.framerate)
        out.delete()
    }

    @Test
    fun avbFooterInPartitionTailPaddingIsDetected() {
        val fdt = panelFdt("qcom,mdss_dsi_tail_panel")
        // 模拟 32MB 分区：AVB footer 在 ~18MB 处，后面是大段零填充。
        val img = buildDtbo(listOf(fdt), withAvb = true, partitionSize = 32 * 1024 * 1024)
        val avb = AvbParser.parseBytes(img)
        assertTrue(avb.present, "应能识别分区尾部的 AVB footer：${avb.error}")
        assertTrue(avb.vbmetaOffset > 0)
        assertTrue(avb.requiredVersion.startsWith("1."), "requiredVersion=${avb.requiredVersion}")
    }

    @Test
    fun growsDfpsInsidePartitionWithoutMovingAvb() {
        val fdt = panelFdt("qcom,mdss_dsi_grow_panel")
        val img = buildDtbo(listOf(fdt), withAvb = true, partitionSize = 32 * 1024 * 1024)
        val avbBefore = AvbParser.parseBytes(img)
        assertTrue(avbBefore.present)
        val out = File.createTempFile("grow", ".dtbo")
        val result = DtboEditor.packBytes(
            sourceBytes = img,
            output = out,
            patch = PanelPatch(dfps = listOf(120, 90, 60, 30, 144)),
            activePanel = "qcom,mdss_dsi_grow_panel",
        )
        assertTrue(result.isSuccess, "pack failed: ${result.exceptionOrNull()}")
        assertEquals(img.size.toLong(), out.length())
        val after = DtboEditor.readBytes(out.readBytes(), "qcom,mdss_dsi_grow_panel")
        assertNotNull(after)
        assertEquals(listOf(120, 90, 60, 30, 144), after.dfps)
        assertEquals(avbBefore.vbmetaOffset, AvbParser.parseBytes(out.readBytes()).vbmetaOffset)
        out.delete()
    }

    @Test
    fun normalizesCmdlineTokenVariants() {
        assertEquals(
            "qcom,mdss_dsi_nt37801_wqhd_plus_vid",
            DtboEditor.normalizePanelToken("msm_drm.dsi_display0=qcom,mdss_dsi_nt37801_wqhd_plus_vid: qcom,mdss_dsi_other"),
        )
        assertEquals(
            "qcom,mdss_dsi_nt37801_wqhd_plus_vid",
            DtboEditor.normalizePanelToken("msm_drm.dsi_display0=qcom,mdss_dsi_nt37801_wqhd_plus_vid:120hz"),
        )
    }

    @Test
    fun readsRealOnyxMultiTimingPanel() {
        val bytes = resource("onyx_dtbo.img").readBytes()
        val tuning = DtboEditor.readBytes(bytes, "qcom,mdss_dsi_nt37801_wqhd_plus_cmd")
        assertNotNull(tuning)
        assertEquals(5, tuning.timingRates.size)
        assertEquals(120, tuning.framerate)
        assertTrue(tuning.dfps.isEmpty())
        val avb = AvbParser.parseBytes(bytes)
        assertTrue(avb.present, "onyx 真机镜像应能检测到 AVB footer")
        assertNull(avb.error)
    }
}
