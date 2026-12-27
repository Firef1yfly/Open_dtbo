package com.firefly.opendtbo.device

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveOcProfileTest {

    private val sampleProfile = """
        {
          "schemaVersion": 1,
          "id": "onyx-135hz-v3.0",
          "title": "Redmi Turbo 4 Pro 135Hz 档位",
          "status": "verified",
          "vendor": "MIUI",
          "targetFps": 135,
          "targetClockHz": 1250000000,
          "moduleName": "oc136b",
          "insmodParams": "inject=1",
          "unknownTopLevel": "ignored",
          "requirements": {
            "needsUnlock": true,
            "needsForegroundApp": true,
            "needsUserSpaceRestartWait": true,
            "unknownReq": 1
          },
          "settings": [
            { "namespace": "system", "key": "peak_refresh_rate", "value": "135", "phase": "pre" },
            { "namespace": "system", "key": "min_refresh_rate", "value": "120", "phase": "post", "extra": true }
          ],
          "steps": [
            { "op": "requireAwakeUnlocked", "promptUnlock": true },
            { "op": "keepAwake", "enable": true },
            { "op": "applySettings", "phase": "pre" },
            { "op": "launchApp", "package": "com.hm.fps", "activity": ".MainActivity" },
            { "op": "insmod" },
            { "op": "surfaceflingerModeTrigger", "code": 1035, "args": [2, 0], "delaysMs": [1000, 0], "repeat": 1 },
            { "op": "killProcess", "process": "vendor.qti.hardware.display.composer-service", "signal": "TERM", "immediately": true },
            { "op": "waitUserSpaceRestart", "minSec": 2, "maxSec": 60, "watch": ["zygote64", "surfaceflinger"] },
            { "op": "applySettings", "phase": "post", "requireAwakeUnlockedForeground": true },
            { "op": "screenOff", "keyevent": 26, "waitAodOff": true, "expectBacklight": 0, "timeoutSec": 10 },
            { "op": "screenOn", "keyevent": 26 },
            { "op": "verify", "ignoredField": "x" },
            { "op": "keepAwake", "enable": false }
          ],
          "verify": {
            "checks": [
              { "type": "moduleLoaded", "module": "oc136b" },
              { "type": "dmesgContains", "pattern": "OC136 IN-PLACE REWRITE" },
              { "type": "drmModesContain", "expect": "135vid" },
              { "type": "dumpsysDisplayContains", "expect": "DisplayModeRecord" },
              { "type": "activeModeFps", "expectFps": 135, "toleranceFps": [120, 135] },
              { "type": "baseModeRenderFps", "expectFps": 120 },
              { "type": "surfaceflingerFpsCur", "expectFps": 135 },
              { "type": "appText", "pattern": "当前刷新率 [0-9]+", "expectFps": 135, "toleranceFps": [120, 135], "package": "com.hm.fps", "activity": ".MainActivity", "name": "fps" },
              { "type": "noCommandTransferFailed" },
              { "type": "failedModeCountNotGrowing" }
            ]
          },
          "restore": { "rmmod": true, "restoreSettings": true, "rebootRequired": true }
        }
    """.trimIndent()

    @Test
    fun parsesFullProfileAndIgnoresUnknownFields() {
        val profile = LiveOcProfile.parse(sampleProfile)
        assertEquals(1, profile.schemaVersion)
        assertEquals("onyx-135hz-v3.0", profile.id)
        assertEquals("Redmi Turbo 4 Pro 135Hz 档位", profile.title)
        assertEquals("verified", profile.status)
        assertEquals("MIUI", profile.vendor)
        assertEquals(135, profile.targetFps)
        assertEquals(1250000000L, profile.targetClockHz)
        assertEquals("oc136b", profile.moduleName)
        assertEquals("inject=1", profile.insmodParams)
        assertTrue(profile.requirements.needsUnlock)
        assertTrue(profile.requirements.needsForegroundApp)
        assertTrue(profile.requirements.needsUserSpaceRestartWait)
        assertEquals(2, profile.settings.size)
        assertEquals("pre", profile.settings[0].phase)
        assertEquals("post", profile.settings[1].phase)
        assertEquals(13, profile.steps.size)
        assertEquals(26, profile.steps[0].keyevent)
        assertEquals("com.hm.fps", profile.steps[3].packageName)
        assertEquals(".MainActivity", profile.steps[3].activity)
        assertEquals(listOf(2, 0), profile.steps[5].args)
        assertEquals(listOf(1000L, 0L), profile.steps[5].delaysMs)
        assertEquals(1, profile.steps[5].repeat)
        assertTrue(profile.steps[6].immediately)
        assertEquals(2, profile.steps[7].minSec)
        assertEquals(60, profile.steps[7].maxSec)
        assertEquals(listOf("zygote64", "surfaceflinger"), profile.steps[7].watch)
        assertTrue(profile.steps[8].requireAwakeUnlockedForeground)
        assertEquals(0, profile.steps[9].expectBacklight)
        assertTrue(profile.steps[9].waitAodOff)
        assertFalse(profile.steps[12].enable)
        assertEquals(10, profile.verify.checks.size)
        assertEquals("appText", profile.verify.checks[7].type)
        assertEquals("com.hm.fps", profile.verify.checks[7].packageName)
        assertEquals(".MainActivity", profile.verify.checks[7].activity)
        assertEquals(listOf(120, 135), profile.verify.checks[7].toleranceFps)
        assertTrue(profile.restore.rmmod)
        assertTrue(profile.restore.restoreSettings)
        assertTrue(profile.restore.rebootRequired)
    }

    @Test
    fun missingFieldsUseDefaults() {
        val profile = LiveOcProfile.parse("{}")
        assertEquals(1, profile.schemaVersion)
        assertEquals("", profile.id)
        assertEquals("", profile.title)
        assertNull(profile.status)
        assertNull(profile.moduleName)
        assertNull(profile.insmodParams)
        assertTrue(profile.settings.isEmpty())
        assertTrue(profile.steps.isEmpty())
        assertTrue(profile.verify.checks.isEmpty())
        assertTrue(profile.restore.rmmod)
        assertTrue(profile.restore.restoreSettings)
        assertTrue(profile.restore.rebootRequired)

        val step = LiveOcProfile.parse("""{"steps":[{"op":"keepAwake"}]}""").steps.single()
        assertEquals("keepAwake", step.op)
        assertTrue(step.enable)
        assertTrue(step.promptUnlock)
        assertEquals("pre", step.phase)
        assertEquals(1, step.repeat)
        assertEquals("TERM", step.signal)
        assertEquals(26, step.keyevent)
        assertEquals(0, step.expectBacklight)
        assertEquals(5, step.timeoutSec)
        assertTrue(step.args.isEmpty())
        assertTrue(step.watch.isEmpty())
    }

    @Test
    fun parsesRealAppTextCheckWithToleranceFpsArray() {
        // 取自 KO 仓库已发布 profile（profiles/onyx-135hz-v3.0.json）中触发解析报错的 appText check 片段。
        val raw = """
            {
              "schemaVersion": 1,
              "id": "onyx-135hz-v3.0",
              "verify": {
                "checks": [
                  { "type": "appText", "pattern": "当前刷新率[:：]? *[0-9]+", "expectFps": 135, "toleranceFps": [120, 135], "package": "com.hm.fps", "activity": ".MainActivity", "name": "fps" }
                ]
              }
            }
        """.trimIndent()
        val check = LiveOcProfile.parse(raw).verify.checks.single()
        assertEquals("appText", check.type)
        assertEquals(135.0, check.expectFps)
        assertEquals(listOf(120, 135), check.toleranceFps)

        val xml125 = """<node text="当前刷新率: 125" />"""
        val xml135 = """<node text="当前刷新率: 135" />"""
        val xml120 = """<node text="当前刷新率: 120" />"""
        val xml110 = """<node text="当前刷新率: 110" />"""
        val pattern = check.pattern!!
        assertTrue(LiveOcVerifyEvaluator.appText(xml135, pattern, 135.0, check.toleranceFps).passed)
        assertTrue(LiveOcVerifyEvaluator.appText(xml120, pattern, 135.0, check.toleranceFps).passed)
        assertTrue(LiveOcVerifyEvaluator.appText(xml125, pattern, 135.0, check.toleranceFps).passed)
        assertFalse(LiveOcVerifyEvaluator.appText(xml110, pattern, 135.0, check.toleranceFps).passed)
    }

    @Test
    fun rejectsInvalidJsonAndUnsupportedSchemaVersion() {
        assertFailsWith<IllegalArgumentException> { LiveOcProfile.parse("not json") }
        assertFailsWith<IllegalArgumentException> {
            LiveOcProfile.parse("""{"schemaVersion": 2}""")
        }
        assertNull(LiveOcProfile.parseOrNull("""{"schemaVersion": 2}"""))
    }

    @Test
    fun catalogEntryParsesOptionalProfileRef() {
        val catalog = LiveOcCatalog.parseCatalog(
            """
            {
              "schemaVersion": 1,
              "entries": [
                {
                  "id": "onyx-135hz",
                  "name": "test",
                  "device": "onyx",
                  "kernelRelease": "6.6.118",
                  "moduleName": "oc136b",
                  "koPath": "ko/onyx/oc136b.ko",
                  "sha256": "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b",
                  "profile": {
                    "path": "profiles/onyx-135hz-v3.0.json",
                    "sha256": "ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef0123456789",
                    "size": 1234,
                    "unknown": 1
                  }
                },
                {
                  "id": "legacy",
                  "name": "legacy",
                  "device": "onyx",
                  "kernelRelease": "6.6.119",
                  "moduleName": "oc136b",
                  "koPath": "ko/onyx/oc136b.ko",
                  "sha256": "1702244363ee1ea852e2482fb51e0ec9debe2006b648538d3041caaf273a995b"
                }
              ]
            }
            """.trimIndent(),
        )
        assertNotNull(catalog)
        val withProfile = catalog.entries.first()
        assertEquals("profiles/onyx-135hz-v3.0.json", withProfile.profile?.path)
        assertEquals(1234L, withProfile.profile?.size)
        assertNull(catalog.entries.last().profile)
    }

    @Test
    fun profileSettingsAndModuleFallbackToEntry() {
        val entry = LiveOcCatalog.Entry(
            id = "e",
            name = "n",
            device = "onyx",
            kernelRelease = "6.6",
            moduleName = "entrymod",
            koPath = "ko/onyx/entrymod.ko",
            sha256 = "00",
            insmodParams = "entry=1",
            settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        )
        val empty = LiveOcProfile.parse("{}")
        assertEquals("entrymod", empty.effectiveModuleName(entry))
        assertEquals("entry=1", empty.effectiveInsmodParams(entry))
        assertEquals(entry.settings, empty.allSettings(entry))

        val custom = LiveOcProfile.parse(
            """{"moduleName":"profilemod","insmodParams":"p=2","settings":[{"namespace":"system","key":"peak_refresh_rate","value":"135","phase":"pre"}]}""",
        )
        assertEquals("profilemod", custom.effectiveModuleName(entry))
        assertEquals("p=2", custom.effectiveInsmodParams(entry))
        assertEquals(
            listOf(LiveOcCatalog.Setting("system", "peak_refresh_rate", "135")),
            custom.allSettings(entry),
        )
    }

    @Test
    fun prePostSettingsSplitAndPostWinsOnDuplicateKey() {
        val profile = LiveOcProfile.parse(
            """{"settings":[
                {"namespace":"system","key":"peak_refresh_rate","value":"135","phase":"pre"},
                {"namespace":"system","key":"min_refresh_rate","value":"135","phase":"pre"},
                {"namespace":"global","key":"user_preferred_refresh_rate","value":"135","phase":"pre"},
                {"namespace":"secure","key":"user_refresh_rate","value":"120","phase":"pre"},
                {"namespace":"secure","key":"miui_refresh_rate","value":"135","phase":"post"},
                {"namespace":"secure","key":"user_refresh_rate","value":"135","phase":"post"},
                {"namespace":"system","key":"is_smart_fps","value":"0","phase":"post"}
            ]}""",
        )
        assertEquals(
            listOf("peak_refresh_rate", "min_refresh_rate", "user_preferred_refresh_rate", "user_refresh_rate"),
            profile.preSettings().map { it.key },
        )
        assertEquals("120", profile.preSettings().first { it.key == "user_refresh_rate" }.value)
        assertEquals(
            listOf("miui_refresh_rate", "user_refresh_rate", "is_smart_fps"),
            profile.postSettings().map { it.key },
        )
        assertEquals("135", profile.postSettings().first { it.key == "user_refresh_rate" }.value)
        val entry = LiveOcCatalog.Entry(
            id = "e", name = "n", device = "onyx", kernelRelease = "6.6",
            moduleName = "oc136b", koPath = "ko/onyx/oc136b.ko", sha256 = "00",
            settings = listOf(LiveOcCatalog.Setting("secure", "miui_refresh_rate", "135")),
        )
        // allSettings 取 post 值（135），不能把 pre 的 120 当最终目标。
        assertEquals("135", profile.allSettings(entry).first { it.key == "user_refresh_rate" }.value)
    }

    @Test
    fun verifyProfileBytesChecksShaCaseInsensitivelyAndSize() {
        val bytes = "hello profile".toByteArray()
        val sha = LiveOcCatalog.sha256Hex(bytes)
        assertNull(LiveOcProfile.verifyProfileBytes(bytes, sha, bytes.size.toLong()))
        assertNull(LiveOcProfile.verifyProfileBytes(bytes, sha.uppercase(), bytes.size.toLong()))

        val wrongSha = LiveOcProfile.verifyProfileBytes(bytes, "0".repeat(64), bytes.size.toLong())
        assertNotNull(wrongSha)
        assertTrue(wrongSha.contains("档位描述文件校验失败"), wrongSha)

        val wrongSize = LiveOcProfile.verifyProfileBytes(bytes, sha, bytes.size + 1L)
        assertNotNull(wrongSize)
        assertTrue(wrongSize.contains("档位描述文件校验失败"), wrongSize)

        val missingSize = LiveOcProfile.verifyProfileBytes(bytes, sha, null)
        assertNotNull(missingSize)
        assertTrue(missingSize.contains("档位描述文件校验失败"), missingSize)

        val badShaFormat = LiveOcProfile.verifyProfileBytes(bytes, "xyz", bytes.size.toLong())
        assertNotNull(badShaFormat)
        assertTrue(badShaFormat.contains("档位描述文件校验失败"), badShaFormat)
    }

    @Test
    fun profileCacheFileUsesBasenameAndRejectsTraversal() {
        val cacheDir = File("/tmp/cache")
        val file = LiveOcProfile.profileCacheFile(cacheDir, "profiles/onyx/onyx-135hz.json")
        assertEquals(File(cacheDir, "ko_catalog/onyx-135hz.json"), file)
        assertFailsWith<IllegalArgumentException> {
            LiveOcProfile.profileCacheFile(cacheDir, "../evil.json")
        }
        assertFailsWith<IllegalArgumentException> {
            LiveOcProfile.profileCacheFile(cacheDir, "profiles/readme.txt")
        }
    }

    @Test
    fun loadCachedRejectsTamperedProfileFile() {
        val cacheDir = File("/tmp/opendtbo-profile-test-${System.nanoTime()}")
        try {
            val good = "{\"id\":\"p1\"}".toByteArray()
            val sha = LiveOcCatalog.sha256Hex(good)
            val ref = LiveOcCatalog.ProfileRef(
                path = "profiles/p1.json",
                sha256 = sha,
                size = good.size.toLong(),
            )
            val target = LiveOcProfile.profileCacheFile(cacheDir, ref.path)
            target.parentFile?.mkdirs()
            target.writeBytes(good)
            assertEquals("p1", LiveOcProfile.loadCached(cacheDir, ref)?.id)

            // 内容被篡改：校验失败必须返回 null，不得使用。
            target.writeBytes("{\"id\":\"p2\"}".toByteArray())
            assertNull(LiveOcProfile.loadCached(cacheDir, ref))
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
