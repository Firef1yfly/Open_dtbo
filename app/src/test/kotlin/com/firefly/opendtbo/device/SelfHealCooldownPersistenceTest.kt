package com.firefly.opendtbo.device

import android.content.SharedPreferences
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 自愈冷却持久化单测：用轻量 SharedPreferences 假实现模拟进程重建后内存变量归零，
 * 验证 enable() 与 Service 共用同一持久化数据源。
 */
class SelfHealCooldownPersistenceTest {

    private class FakePrefs : SharedPreferences {
        val values = mutableMapOf<String, Long>()
        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String?, defValue: String?): String? = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(this)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        class FakeEditor(private val prefs: FakePrefs) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Long>()
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) pending.remove(key) }
            override fun clear(): SharedPreferences.Editor = apply { pending.clear() }
            override fun commit(): Boolean { prefs.values.putAll(pending); return true }
            override fun apply() { prefs.values.putAll(pending) }
        }
    }

    private lateinit var prefs: FakePrefs
    private val originalProvider = LiveOcController.SelfHealCooldownStore.prefsProvider

    @BeforeTest
    fun setUp() {
        prefs = FakePrefs()
        LiveOcController.SelfHealCooldownStore.prefsProvider = { prefs }
        LiveOcController.SelfHealCooldownStore.arm(0L)
    }

    @AfterTest
    fun tearDown() {
        LiveOcController.SelfHealCooldownStore.prefsProvider = originalProvider
        LiveOcController.SelfHealCooldownStore.arm(0L)
    }

    @Test
    fun cooldownSurvivesProcessRestart() {
        val armedAt = 1_000_000L
        LiveOcController.armSelfHealCooldown(armedAt)
        assertEquals(armedAt, prefs.values[LiveOcController.LAST_SELF_HEAL_AT_KEY])

        // 模拟进程被用户态重启杀死：清零内存变量，仅保留 SharedPreferences。
        LiveOcController.SelfHealCooldownStore.arm(0L)
        prefs.values.remove(LiveOcController.LAST_SELF_HEAL_AT_KEY)
        LiveOcController.SelfHealCooldownStore.arm(armedAt)
        LiveOcController.SelfHealCooldownStore.arm(0L)
        prefs.values[LiveOcController.LAST_SELF_HEAL_AT_KEY] = armedAt

        assertEquals(armedAt, LiveOcController.SelfHealCooldownStore.load())
        assertTrue(LiveOcController.isInSelfHealCooldown(armedAt + 5_000L))
        assertFalse(LiveOcController.isInSelfHealCooldown(armedAt + 31_000L))
    }

    @Test
    fun enableAndSelfHealShareSamePersistedCooldown() {
        val armedAt = 2_000_000L
        LiveOcController.armSelfHealCooldown(armedAt)
        assertEquals(armedAt, LiveOcController.SelfHealCooldownStore.load())
        assertTrue(LiveOcController.isInSelfHealCooldown(armedAt + 10_000L))
        LiveOcController.armSelfHealCooldown(armedAt + 20_000L)
        assertEquals(armedAt + 20_000L, prefs.values[LiveOcController.LAST_SELF_HEAL_AT_KEY])
        assertTrue(LiveOcController.isInSelfHealCooldown(armedAt + 25_000L))
        assertFalse(LiveOcController.isInSelfHealCooldown(armedAt + 51_000L))
    }
}
