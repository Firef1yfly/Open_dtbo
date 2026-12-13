package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Unit tests for [AvbParser], driven by the synthetic fixture in `src/test/resources`. */
class AvbParserTest {

    private fun resource(name: String): File {
        val url = javaClass.classLoader!!.getResource(name) ?: error("missing fixture: $name")
        return File(url.toURI())
    }

    @Test
    fun readsFooterAndVbmetaHeader() {
        val info = AvbParser.parse(resource("avb_test.img"))
        assertTrue(info.present, "AVB footer not found: ${info.error}")
        assertEquals("1.0", info.footerVersion)
        assertEquals("1.0", info.requiredVersion)
        assertEquals(1300L, info.originalImageSize)
        assertTrue(info.vbmetaOffset > 0)
        assertTrue(info.vbmetaSize > 0)
        assertTrue(info.releaseString.startsWith("avbtool"), info.releaseString)
    }

    @Test
    fun verifiesHashDescriptor() {
        val info = AvbParser.parse(resource("avb_test.img"))
        assertEquals("sha256", info.hashAlgorithm)
        assertEquals("dtbo", info.partitionName)
        assertTrue(info.storedDigest.isNotEmpty())
        assertNotNull(info.verified, "digest should be comparable")
        assertTrue(info.verified == true, "digest mismatch: ${info.storedDigest} vs ${info.computedDigest}")
    }

    @Test
    fun readsPropertyDescriptor() {
        val info = AvbParser.parse(resource("avb_test.img"))
        val fingerprint = info.fingerprint
        assertNotNull(fingerprint, "fingerprint property missing: ${info.properties}")
        assertTrue(fingerprint.startsWith("Redmi/onyx/onyx:15/"), fingerprint)
    }

    @Test
    fun reportsMissingFooterAsAbsent() {
        val info = AvbParser.parse(resource("test.dtbo"))
        assertFalse(info.present)
        assertNotNull(info.error)
    }

    @Test
    fun reportsTamperedDigestAsMismatch() {
        // Flip one byte inside the signed area, leaving AVB metadata intact.
        val dir = File.createTempFile("avbtamper", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        val tampered = File(dir, "tampered.img")
        val bytes = resource("avb_test.img").readBytes()
        bytes[10] = (bytes[10] + 1).toByte()
        tampered.writeBytes(bytes)

        val info = AvbParser.parse(tampered)
        assertTrue(info.present)
        assertEquals(false, info.verified)
        dir.deleteRecursively()
    }
}
