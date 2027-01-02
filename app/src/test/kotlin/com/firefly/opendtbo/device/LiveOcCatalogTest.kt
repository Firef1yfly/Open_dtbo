package com.firefly.opendtbo.device

import com.firefly.opendtbo.AppSettings
import com.firefly.opendtbo.UpdateChecker
import com.firefly.opendtbo.UpdateDownloadSession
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
    fun listsSameDeviceEntriesSortedByTimeAndExposesCardMetadata() {
        val catalog = LiveOcCatalog.parseCatalog(
            """
            {
              "schemaVersion": 1,
              "updatedAt": "2026-12-26",
              "entries": [
                {
                  "id": "onyx-135hz-oc136b-old",
                  "name": "旧版",
                  "device": "onyx",
                  "kernelRelease": "$kernel",
                  "moduleName": "oc136b",
                  "koPath": "ko/onyx/oc136b_old.ko",
                  "sha256": "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
                  "size": 33152,
                  "verifiedOn": "2026-12-20"
                },
                {
                  "id": "onyx-135hz-oc136b-new",
                  "name": "新版",
                  "device": "onyx",
                  "kernelRelease": "6.6.118-other",
                  "moduleName": "oc136b",
                  "koPath": "ko/onyx/oc136b.ko",
                  "sha256": "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
                  "size": 33536,
                  "moduleVersion": "3.1",
                  "status": "verified",
                  "builtAt": { "date": "2026-12-26", "commit": "d71d9d3" }
                },
                {
                  "id": "ishtar-120hz",
                  "name": "其他机型",
                  "device": "ishtar",
                  "kernelRelease": "$kernel",
                  "moduleName": "oc136b",
                  "koPath": "ko/ishtar/oc136b.ko",
                  "sha256": "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
                  "size": 33536
                }
              ]
            }
            """.trimIndent(),
        )
        assertNotNull(catalog)
        val candidates = LiveOcCatalog.forDevice(catalog, "onyx")
        assertEquals(2, candidates.size)
        assertEquals("onyx-135hz-oc136b-new", candidates.first().id)
        assertEquals("2026-12-26", candidates.first().displayTime)
        assertEquals("oc136b.ko", candidates.first().koFileName)
        assertTrue(candidates.first().cardSummary.contains("oc136b.ko"))
        assertTrue(candidates.first().cardSummary.contains("2026-12-26"))
        assertTrue(candidates.first().versionLabel.contains("3.1"))

        val exact = LiveOcCatalog.match(catalog, "onyx", kernel)
        assertEquals("onyx-135hz-oc136b-old", exact.entry?.id)
        assertEquals(2, exact.candidates.size)

        val mismatch = LiveOcCatalog.match(catalog, "onyx", "6.6.99")
        assertFalse(mismatch.supported)
        assertEquals(2, mismatch.candidates.size)
        assertTrue(LiveOcCatalog.forDevice(catalog, "ishtar").size == 1)
    }

    @Test
    fun sameKernelMultipleVersionsPreferNonDeprecated() {
        val kernel = "6.6.118-android15-8-g0908354dac1b-ab16143355-4k"
        val catalog = LiveOcCatalog.parseCatalog(
            """
            {
              "schemaVersion": 1,
              "entries": [
                {
                  "id": "onyx-135hz-oc136b-v3.0",
                  "name": "v3.0 对照",
                  "device": "onyx",
                  "kernelRelease": "$kernel",
                  "moduleName": "oc136b",
                  "koPath": "ko/onyx/oc136b-v3.0.ko",
                  "sha256": "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
                  "size": 33152,
                  "moduleVersion": "3.0",
                  "status": "deprecated",
                  "builtAt": { "date": "2026-12-26", "commit": "d71d9d3" }
                },
                {
                  "id": "onyx-135hz-oc136b",
                  "name": "v3.1 推荐",
                  "device": "onyx",
                  "kernelRelease": "$kernel",
                  "moduleName": "oc136b",
                  "koPath": "ko/onyx/oc136b.ko",
                  "sha256": "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
                  "size": 33536,
                  "moduleVersion": "3.1",
                  "status": "verified",
                  "builtAt": { "date": "2026-12-26", "commit": "846daba" }
                }
              ]
            }
            """.trimIndent(),
        )
        assertNotNull(catalog)
        val match = LiveOcCatalog.match(catalog, "onyx", kernel)
        assertTrue(match.supported)
        assertEquals("onyx-135hz-oc136b", match.entry?.id)
        assertEquals(2, match.candidates.size)
        assertEquals("onyx-135hz-oc136b", match.candidates.first().id)
    }

    @Test
    fun updateChannelParsingAndVersionComparison() {
        assertEquals("2.19" to AppSettings.UpdateChannel.DEV, UpdateChecker.parseTag("v2.19-dev"))
        assertEquals("2.19" to AppSettings.UpdateChannel.DEV, UpdateChecker.parseTag("v2.19-dev1"))
        assertEquals("2.19" to AppSettings.UpdateChannel.STABLE, UpdateChecker.parseTag("v2.19"))
        assertNull(UpdateChecker.parseTag("vFOO"))
        assertEquals(AppSettings.UpdateChannel.STABLE, AppSettings.UpdateChannel.fromStored(null))
        assertEquals(AppSettings.UpdateChannel.DEV, AppSettings.UpdateChannel.fromStored("DEV"))
        assertEquals(0, UpdateChecker.devBuildNumber("2.19-dev"))
        assertEquals(1, UpdateChecker.devBuildNumber("2.19-dev1"))
        assertEquals("2.19-dev1", UpdateChecker.displayVersion("v2.19-dev1"))
        assertEquals("2.19-dev", UpdateChecker.displayVersion("v2.19-dev"))

        assertTrue(UpdateChecker.isNewer("2.19-dev", "2.19", AppSettings.UpdateChannel.DEV))
        assertFalse(UpdateChecker.isNewer("2.19-dev", "2.19", AppSettings.UpdateChannel.STABLE))
        assertTrue(UpdateChecker.isNewer("2.19-dev1", "2.19-dev", AppSettings.UpdateChannel.DEV))
        assertFalse(UpdateChecker.isNewer("2.19-dev", "2.19-dev1", AppSettings.UpdateChannel.DEV))
        assertTrue(UpdateChecker.isNewer("2.20-dev", "2.19-dev1", AppSettings.UpdateChannel.DEV))
        // 开发版渠道同时接受稳定版与开发版候选。
        assertTrue(UpdateChecker.isNewer("2.21", "2.20-dev9", AppSettings.UpdateChannel.DEV))
        assertFalse(UpdateChecker.isNewer("2.20", "2.20-dev1", AppSettings.UpdateChannel.DEV))
        assertTrue(UpdateChecker.matchesChannel("2.19", AppSettings.UpdateChannel.DEV))
        assertTrue(UpdateChecker.matchesChannel("2.19-dev1", AppSettings.UpdateChannel.DEV))
        assertFalse(UpdateChecker.matchesChannel("2.19-dev1", AppSettings.UpdateChannel.STABLE))
        assertTrue(UpdateChecker.matchesChannel("2.19", AppSettings.UpdateChannel.STABLE))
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

    @Test
    fun screenOnSelfHealDetectsStaleDisplayModeCache() {
        val stale = """
            DisplayModeRecord{mMode={id=1, fps=120.00001, vsync=120.00001}}
            DisplayModeRecord{mMode={id=2, fps=90.0, vsync=90.0}}
            DisplayModeRecord{mMode={id=3, fps=60.000004, vsync=60.000004}}
        """.trimIndent()
        val healed = """
            DisplayModeRecord{mMode={id=1, fps=135.0, vsync=135.0}}
            DisplayModeRecord{mMode={id=2, fps=120.00001, vsync=120.00001}}
        """.trimIndent()
        assertFalse(LiveOcController.hasTargetDisplayModeInDump(stale, 135))
        assertTrue(LiveOcController.hasTargetDisplayModeInDump(healed, 135))
        assertTrue(LiveOcController.hasTargetDisplayModeInDump(stale, 120))
        assertFalse(LiveOcController.isInSelfHealCooldown(100_000L))
        assertTrue(LiveOcController.isInSelfHealCooldownInWindow(1_000L, 16_000L))
        assertFalse(LiveOcController.isInSelfHealCooldownInWindow(1_000L, 36_000L))
    }

    @Test
    fun selfHealScriptEscapesShellVariablesAndAppliesSettings() {
        val entry = LiveOcCatalog.Entry(
            id = "onyx-135hz-oc136b",
            name = "test",
            device = "onyx",
            kernelRelease = "6.6.118",
            moduleName = "oc136b",
            koPath = "ko/onyx/oc136b.ko",
            sha256 = "810b90147d05fa8d28a55429e7517090b244c1341edcefbfa61a495dc0ac9f8e",
            settings = listOf(
                LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135"),
            ),
            restartHwc = "vendor.qti.hardware.display.composer-service",
        )
        val script = LiveOcController.buildSelfHealScript(entry)
        assertTrue(script.startsWith("for p in \$(pidof vendor.qti.hardware.display.composer-service); do kill \$p; done"))
        assertTrue(script.contains("sleep 8;"))
        // 默认 repeats=1：杀 HWC 后 sleep 8s 已覆盖用户态重启窗口，单次补写即可 stick，
        // 晚到的设置重置由 refreshStatus 残留检测兜底。
        assertEquals(1, script.split("settings put secure miui_refresh_rate '135'").size - 1)
        assertTrue(script.contains(" kill \$p;")) // 脚本中必须保留字面变量，交给 root shell 展开
        // 自触发亮屏广播会在服务重建后循环杀 HWC，已移除
        assertFalse(script.contains("am broadcast -a android.intent.action.SCREEN_ON"))
    }

    @Test
    fun renderRateAtTargetDetectsFallbackEvenWhenModeRecordStillHasTarget() {
        val spec135 = "mDisplayModeSpecs={baseModeId=1 render:  (0.0 135.0) appRequest=physical: render:  (0.0 135.0)}"
        val spec120 = "mDisplayModeSpecs={baseModeId=2 render:  (0.0 120.0) appRequest=physical: render:  (0.0 120.0)}"
        assertTrue(LiveOcController.isRenderRateAtTargetInDump(spec135, 135))
        assertFalse(LiveOcController.isRenderRateAtTargetInDump(spec120, 135))
        assertTrue(LiveOcController.isRenderRateAtTargetInDump(spec120, 120))
        assertFalse(LiveOcController.isRenderRateAtTargetInDump("", 135))
    }

    @Test
    fun forDeviceSortsVerifiedBeforeExperimentalBeforeDeprecated() {
        val sha = "a".repeat(64)
        val json = """
            {
              "schemaVersion": 1,
              "entries": [
                {"id": "exp", "name": "exp", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/m.ko", "sha256": "$sha", "status": "experimental", "builtAt": {"date": "2026-12-27"}},
                {"id": "dep", "name": "dep", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/m.ko", "sha256": "$sha", "status": "deprecated", "builtAt": {"date": "2026-12-28"}},
                {"id": "ver", "name": "ver", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/m.ko", "sha256": "$sha", "status": "verified", "builtAt": {"date": "2026-01-01"}}
              ]
            }
        """.trimIndent()
        val catalog = LiveOcCatalog.parseCatalog(json)!!
        val sorted = LiveOcCatalog.forDevice(catalog, "onyx")
        assertEquals(listOf("ver", "exp", "dep"), sorted.map { it.id }, "verified 应首选，其后 experimental，最后 deprecated")
        val match = LiveOcCatalog.match(catalog, "onyx", "k1")
        assertEquals("ver", match.entry?.id, "内核精确匹配时应默认选中 verified 条目")
    }

    @Test
    fun contentRangeTotalParsing() {
        assertEquals(12345L, UpdateDownloadSession.parseTotalFromContentRange("bytes 0-0/12345"))
        assertEquals(7L, UpdateDownloadSession.parseTotalFromContentRange("bytes 100-200/7"))
        assertEquals(-1L, UpdateDownloadSession.parseTotalFromContentRange(null))
        assertEquals(-1L, UpdateDownloadSession.parseTotalFromContentRange("garbage"))
        assertEquals(-1L, UpdateDownloadSession.parseTotalFromContentRange("bytes 0-0/*"))
        assertTrue(UpdateDownloadSession.isContentRangeMatching("bytes 0-1023/4096", 0, 1023, 4096))
        assertFalse(UpdateDownloadSession.isContentRangeMatching("bytes 0-1023/4096", 0, 1023, 8192))
        assertFalse(UpdateDownloadSession.isContentRangeMatching("bytes 0-1023/*", 0, 1023, 4096))
        assertFalse(UpdateDownloadSession.isContentRangeMatching("bytes 0-1022/4096", 0, 1023, 4096))
    }

    @Test
    fun adaptiveThreadCountRespectsLimits() {
        assertEquals(0, UpdateDownloadSession.threadCountFor(128 * 1024L))
        assertEquals(4, UpdateDownloadSession.threadCountFor(1024 * 1024L))
        assertEquals(16, UpdateDownloadSession.threadCountFor(4 * 1024 * 1024L))
        // 常见 33MB APK 达到 64 线程上限，每段约 512KB。
        assertEquals(64, UpdateDownloadSession.threadCountFor(33 * 1024 * 1024L))
        assertEquals(64, UpdateDownloadSession.threadCountFor(200 * 1024 * 1024L))
        // 超长文件（Long）不因 toInt 截断而得到错误线程数。
        assertEquals(64, UpdateDownloadSession.threadCountFor(Long.MAX_VALUE / 4))
    }

    @Test
    fun updateInfoExposesApkUrlFromTag() {
        val info = UpdateChecker.UpdateInfo(
            version = "2.21",
            notes = "",
            releaseUrl = "",
            tag = "v2.21",
            downloadUrl = null,
        )
        assertEquals(
            "https://github.com/Firef1yfly/Open_dtbo/releases/download/v2.21/app-debug.apk",
            info.apkUrl,
        )
        assertNull(info.copy(tag = null).apkUrl)
    }

    @Test
    fun decodeContentsBase64HandlesApiResponse() {
        val payload = "line1\nline2\nbinary".toByteArray() +
            byteArrayOf(0, 1, -1, 127) + "end".toByteArray()
        val b64 = java.util.Base64.getMimeEncoder(60, byteArrayOf('\n'.code.toByte()))
            .encodeToString(payload)
        val apiJson = """{"name":"catalog.json","encoding":"base64","content":"${b64.replace("\n", "\\n")}"}"""
            .toByteArray()
        val decoded = LiveOcCatalog.decodeContentsBase64(apiJson)
        assertNotNull(decoded)
        assertTrue(decoded.contentEquals(payload))
    }

    @Test
    fun decodeContentsBase64RejectsInvalidBodies() {
        assertNull(LiveOcCatalog.decodeContentsBase64("not json".toByteArray()))
        assertNull(LiveOcCatalog.decodeContentsBase64("""{"encoding":"base64"}""".toByteArray()))
        assertNull(LiveOcCatalog.decodeContentsBase64("""{"content":123}""".toByteArray()))
    }

    @Test
    fun fetchFileSourceUrlsAreWellFormed() {
        val urls = LiveOcCatalog.SOURCES.map { (_, mk) -> mk("catalog.json") }
        assertEquals(3, urls.size)
        assertTrue(urls.all { it.startsWith("https://") })
        assertTrue(urls.any { "raw.githubusercontent.com" in it })
        assertTrue(urls.any { "cdn.jsdelivr.net/gh/Firef1yfly/OpenDtbo-KO@main/" in it })
        assertTrue(urls.any { "api.github.com/repos/Firef1yfly/OpenDtbo-KO/contents/catalog.json?ref=main" in it })
        assertFalse(urls.any { "statically" in it })
    }

    @Test
    fun experimentalSwitchFiltersSelectorCandidates() {
        val sha = "a".repeat(64)
        val json = """
            {
              "schemaVersion": 1,
              "entries": [
                {"id": "ver", "name": "ver", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/ver.ko", "sha256": "$sha", "status": "verified", "builtAt": {"date": "2026-01-01"}},
                {"id": "exp", "name": "exp", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/exp.ko", "sha256": "$sha", "status": "experimental", "builtAt": {"date": "2026-01-02"}},
                {"id": "dep", "name": "dep", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/dep.ko", "sha256": "$sha", "status": "deprecated", "builtAt": {"date": "2026-01-03"}}
              ]
            }
        """.trimIndent()
        val catalog = LiveOcCatalog.parseCatalog(json)!!
        val match = LiveOcCatalog.match(catalog, "onyx", "k1")
        assertEquals(
            listOf("ver", "dep"),
            LiveOcCatalog.visibleCandidates(match, showExperimental = false).map { it.id },
            "关闭「显示实验性模块」时应隐藏 experimental 条目",
        )
        assertEquals(
            listOf("ver", "exp", "dep"),
            LiveOcCatalog.visibleCandidates(match, showExperimental = true).map { it.id },
            "开启后应恢复原有排序（verified → experimental → deprecated）",
        )
        assertEquals(
            "ver",
            LiveOcCatalog.resolveSelection(match, null, showExperimental = false, allowKernelMismatch = false)?.id,
        )
        assertEquals(
            "ver",
            LiveOcCatalog.resolveSelection(match, "exp", showExperimental = false, allowKernelMismatch = false)?.id,
            "被隐藏的实验性条目不应保持选中，应回退到精确内核的可见条目",
        )
        assertEquals(
            "exp",
            LiveOcCatalog.resolveSelection(match, "exp", showExperimental = true, allowKernelMismatch = false)?.id,
        )
    }

    @Test
    fun mismatchedKernelEntryRequiresExperimentalSwitches() {
        val sha = "a".repeat(64)
        val json = """
            {
              "schemaVersion": 1,
              "entries": [
                {"id": "old-kernel-exp", "name": "old", "device": "onyx", "kernelRelease": "old-k", "moduleName": "m", "koPath": "ko/onyx/old.ko", "sha256": "$sha", "status": "experimental", "builtAt": {"date": "2026-01-02"}},
                {"id": "new-kernel-ver", "name": "new", "device": "onyx", "kernelRelease": "new-k", "moduleName": "m", "koPath": "ko/onyx/new.ko", "sha256": "$sha", "status": "verified", "builtAt": {"date": "2026-01-01"}}
              ]
            }
        """.trimIndent()
        val catalog = LiveOcCatalog.parseCatalog(json)!!
        // 旧内核：精确条目存在但为实验性，默认隐藏且不因异内核候选而误选。
        val oldMatch = LiveOcCatalog.match(catalog, "onyx", "old-k")
        assertEquals("old-kernel-exp", oldMatch.entry?.id)
        assertNull(LiveOcCatalog.resolveSelection(oldMatch, null, showExperimental = false, allowKernelMismatch = false))
        assertEquals(
            "old-kernel-exp",
            LiveOcCatalog.resolveSelection(oldMatch, null, showExperimental = true, allowKernelMismatch = false)?.id,
        )
        assertEquals(
            "new-kernel-ver",
            LiveOcCatalog.resolveSelection(oldMatch, null, showExperimental = false, allowKernelMismatch = true)?.id,
            "开启异内核放行后可退回首个可见候选",
        )
        // 未知内核：两种开关组合都不影响候选列表解析。
        val unknown = LiveOcCatalog.match(catalog, "onyx", "unknown-k")
        assertNull(unknown.entry)
        assertEquals(
            "new-kernel-ver",
            LiveOcCatalog.resolveSelection(unknown, null, showExperimental = false, allowKernelMismatch = false)?.id,
        )
        assertEquals(
            "new-kernel-ver",
            LiveOcCatalog.resolveSelection(unknown, null, showExperimental = true, allowKernelMismatch = true)?.id,
        )
        assertTrue(LiveOcCatalog.kernelsMatch(catalog.entries.first { it.id == "new-kernel-ver" }, " new-k "))
        assertFalse(LiveOcCatalog.kernelsMatch(catalog.entries.first { it.id == "new-kernel-ver" }, null))
        assertFalse(LiveOcCatalog.kernelsMatch(catalog.entries.first { it.id == "new-kernel-ver" }, "old-k"))
    }

    @Test
    fun selectorCardMetadataUsesStandardTitleAndTags() {
        val sha = "b".repeat(64)
        val json = """
            {
              "schemaVersion": 1,
              "entries": [
                {"id": "v", "name": "Redmi Turbo 4 Pro (onyx) 135Hz 临时屏幕超频（首选）", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/onyx135.ko", "sha256": "$sha", "status": "verified", "targetFps": 135, "targetClockHz": 1250000000, "builtAt": {"date": "2026-12-26"}},
                {"id": "e", "name": "旧名称（实验性）", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/onyx137.ko", "sha256": "$sha", "status": "experimental", "targetFps": 137, "builtAt": {"date": "2027-01-02"}},
                {"id": "d", "name": "dep", "device": "onyx", "kernelRelease": "k1", "moduleName": "m", "koPath": "ko/onyx/onyx144.ko", "sha256": "$sha", "status": "deprecated", "targetFps": 144}
              ]
            }
        """.trimIndent()
        val entries = LiveOcCatalog.parseCatalog(json)!!.entries
        val verified = entries[0]
        assertEquals("135Hz 临时屏幕超频", verified.displayTitle)
        assertEquals("135 Hz", verified.refreshRateLabel)
        assertEquals("已验证", verified.statusLabel)
        assertEquals("2026-12-26", verified.displayTime)
        assertEquals("onyx135.ko", verified.koFileName)
        val experimental = entries[1]
        assertEquals("137Hz 临时屏幕超频", experimental.displayTitle)
        assertEquals("实验性", experimental.statusLabel)
        val deprecated = entries[2]
        assertEquals("已弃用", deprecated.statusLabel)
        assertEquals("144 Hz", deprecated.refreshRateLabel)
        assertEquals("144Hz 临时屏幕超频", deprecated.displayTitle)
    }
}
