package com.firefly.opendtbo.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveOcCatalogTest {
    private val realCatalog = """
        {
          "schemaVersion": 1,
          "updatedAt": "2026-12-26",
          "entries": [
            {
              "id": "onyx-135hz-oc136b",
              "name": "Redmi Turbo 4 Pro (onyx) 135Hz 临时屏幕超频",
              "device": "onyx",
              "kernelRelease": "6.6.118-android15-8-g0908354dac1b-ab16143355-4k",
              "moduleName": "oc136b",
              "koPath": "ko/onyx/oc136b.ko",
              "sha256": "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
              "size": 33152,
              "insmodParams": "inject=1",
              "targetFps": 135,
              "targetClockHz": 1250000000,
              "vendor": "MIUI",
              "settings": [
                { "namespace": "secure", "key": "miui_refresh_rate", "value": "135" }
              ],
              "restartHwc": "vendor.qti.hardware.display.composer-service",
              "verifyLog": "OC136 IN-PLACE REWRITE"
            }
          ]
        }
    """.trimIndent()

    private val kernel = "6.6.118-android15-8-g0908354dac1b-ab16143355-4k"

    @Test
    fun parsesRealCatalogAndMatchesOnyx() {
        val catalog = LiveOcCatalog.parseCatalog(realCatalog)
        assertNotNull(catalog)
        assertEquals(1, catalog.entries.size)
        val match = LiveOcCatalog.match(catalog, "onyx", kernel)
        assertTrue(match.supported)
        assertEquals("oc136b", match.entry?.moduleName)
        assertEquals("inject=1", match.entry?.insmodParams)
        assertEquals(135, match.entry?.targetFps)
        assertEquals(1250000000L, match.entry?.targetClockHz)
    }

    @Test
    fun rejectsWrongDeviceOrKernel() {
        val catalog = LiveOcCatalog.parseCatalog(realCatalog)!!
        val wrongDevice = LiveOcCatalog.match(catalog, "ishtar", kernel)
        assertFalse(wrongDevice.supported)
        assertTrue(wrongDevice.reason.contains("ishtar"))

        val wrongKernel = LiveOcCatalog.match(catalog, "onyx", "6.6.57-android15-8-4k")
        assertFalse(wrongKernel.supported)
        assertTrue(wrongKernel.reason.contains("内核版本不匹配"))
        assertTrue(wrongKernel.reason.contains(kernel))

        assertFalse(LiveOcCatalog.match(catalog, "", kernel).supported)
    }

    @Test
    fun rejectsInvalidSchema() {
        assertNull(LiveOcCatalog.parseCatalog("""{"schemaVersion": 99, "entries": []}"""))
        assertNull(LiveOcCatalog.parseCatalog("not json"))
    }

    @Test
    fun computesSha256() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            LiveOcCatalog.sha256Hex(ByteArray(0)),
        )
    }

    @Test
    fun residualValueMatchesOnlyTargetEnableValues() {
        assertTrue(LiveOcController.isResidualValue("135", "135"))
        assertTrue(LiveOcController.isResidualValue("0", "0"))
        assertFalse(LiveOcController.isResidualValue("120", "135"))
        assertFalse(LiveOcController.isResidualValue("1", "0"))
        assertFalse(LiveOcController.isResidualValue("null", "135"))
        assertFalse(LiveOcController.isResidualValue("", "135"))
    }
}
