package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Unit tests for [DtboParser], driven by the synthetic fixtures in `src/test/resources`. */
class DtboParserTest {

    private fun resource(name: String): File {
        val url = javaClass.classLoader!!.getResource(name)
            ?: error("missing fixture: $name")
        return File(url.toURI())
    }

    @Test
    fun parsesTableHeader() {
        val table = DtboParser.parse(resource("test.dtbo"))
        assertEquals("0xd7b7ab1e", table.magicText)
        assertEquals(2, table.entryCount)
        assertEquals(32, table.entrySize)
        assertEquals(32, table.headerSize)
    }

    @Test
    fun parsesEveryOverlay() {
        val table = DtboParser.parse(resource("test.dtbo"))
        assertEquals(2, table.overlays.size)
        assertEquals("0xdeadbeef", table.overlays[0].idText)
        assertEquals("0xcafebabe", table.overlays[1].idText)
        assertEquals(1, table.overlays[0].rev)
        assertEquals(2, table.overlays[1].rev)
        assertTrue(table.overlays.all { it.nodes.isNotEmpty() })
    }

    @Test
    fun resolvesNestedNodePaths() {
        val table = DtboParser.parse(resource("test.dtbo"))
        val paths = table.overlays[0].nodes.map { it.path }
        assertTrue(paths.contains("/"), "root node missing: $paths")
        assertTrue(paths.contains("/fragment@0"), "fragment node missing: $paths")
        assertTrue(paths.contains("/fragment@0/__overlay__"), "overlay node missing: $paths")
    }

    @Test
    fun decodesStringAndCellValues() {
        val root = DtboParser.parse(resource("test.dtbo")).overlays[0].nodes.first { it.path == "/" }
        val compatible = root.properties.first { it.name == "compatible" }
        assertEquals("xiaomi,onyx", compatible.value)

        val overlay = DtboParser.parse(resource("test.dtbo")).overlays[0]
            .nodes.first { it.path == "/fragment@0/__overlay__" }
        val reg = overlay.properties.first { it.name == "mi,reg" }
        assertEquals("0x00001234 0x00000056", reg.value)
    }

    @Test
    fun writesOverlayFilesWhenExtractDirGiven() {
        val dir = File.createTempFile("dtbo", "").let {
            it.delete()
            it
        }
        val table = DtboParser.parse(resource("test.dtbo"), dir)
        val extracted = table.overlays.mapNotNull { it.extractedFile }
        assertEquals(2, extracted.size)
        extracted.forEach { path ->
            val f = File(path)
            assertTrue(f.isFile && f.length() > 0, "missing extraction: $path")
        }
        dir.deleteRecursively()
    }

    @Test
    fun rejectsNonDtboMagic() {
        assertFailsWith<IllegalArgumentException> {
            DtboParser.parse(resource("bad_magic.dtbo"))
        }
    }

    @Test
    fun rejectsTruncatedTable() {
        assertFailsWith<IllegalArgumentException> {
            DtboParser.parse(resource("truncated.dtbo"))
        }
    }
}
