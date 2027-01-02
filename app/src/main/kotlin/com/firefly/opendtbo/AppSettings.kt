package com.firefly.opendtbo

import android.content.Context

/**
 * App-level settings that are separate from the appearance mode, stored in the
 * same preferences file as [AppThemeMode].
 */
object AppSettings {
    private const val PREF_NAME = "miuix_demo_prefs"
    private const val KEY_PREDICTIVE_BACK = "predictive_back_enabled"
    private const val KEY_BAR_BLUR = "bar_blur_enabled"
    private const val KEY_FLOATING_BOTTOM_BAR = "floating_bottom_bar_enabled"
    private const val KEY_GLASS_EFFECT = "glass_effect_enabled"
    private const val KEY_WELCOME_VERSION = "welcome_done_version"
    private const val KEY_READONLY_ACK_VERSION = "readonly_ack_version"
    private const val KEY_UPDATE_CHANNEL = "update_channel"
    private const val KEY_LIVE_OC_SUPPORT_CHECKED = "live_oc_support_checked"
    private const val KEY_LAST_ACCESS_LEVEL = "last_access_level"
    private const val KEY_LIVE_OC_ALLOW_KERNEL_MISMATCH = "live_oc_allow_kernel_mismatch"
    private const val KEY_LIVE_OC_SHOW_EXPERIMENTAL = "live_oc_show_experimental"

    /** 版本更新渠道：稳定版仅接收稳定版更新，开发版接收开发版与稳定版更新。 */
    enum class UpdateChannel(val label: String, val tagSuffix: String) {
        STABLE("稳定版", ""),
        DEV("开发版", "-dev"),
        ;

        companion object {
            fun fromStored(value: String?): UpdateChannel =
                entries.firstOrNull { it.name == value } ?: STABLE

            fun load(context: Context): UpdateChannel = fromStored(
                context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_UPDATE_CHANNEL, null),
            )
        }
    }

    fun saveUpdateChannel(context: Context, channel: UpdateChannel) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UPDATE_CHANNEL, channel.name)
            .apply()
    }

    fun loadLiveOcSupportChecked(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIVE_OC_SUPPORT_CHECKED, false)

    fun saveLiveOcSupportChecked(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_OC_SUPPORT_CHECKED, true)
            .apply()
    }

    /**
     * 是否允许加载 kernelRelease 与本机不一致的 KO。默认关闭（实验性）。
     */
    fun loadLiveOcAllowKernelMismatch(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIVE_OC_ALLOW_KERNEL_MISMATCH, false)

    fun saveLiveOcAllowKernelMismatch(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_OC_ALLOW_KERNEL_MISMATCH, enabled)
            .apply()
    }

    /**
     * 是否在 KO 选择菜单显示状态为 experimental 的同机型条目。默认关闭。
     */
    fun loadLiveOcShowExperimental(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIVE_OC_SHOW_EXPERIMENTAL, false)

    fun saveLiveOcShowExperimental(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_OC_SHOW_EXPERIMENTAL, enabled)
            .apply()
    }

    /** 上次已确认的权限模式，用于常规启动跳过 su 探测；仅欢迎流程或手动重检时刷新。 */
    fun loadLastAccessLevel(context: Context): String? =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_ACCESS_LEVEL, null)

    fun saveLastAccessLevel(context: Context, level: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_ACCESS_LEVEL, level)
            .apply()
    }

    /**
     * Whether the in-app predictive back gesture (progress-tracking return from
     * the settings tab) is enabled. Defaults to on.
     */
    fun loadPredictiveBack(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PREDICTIVE_BACK, true)

    fun savePredictiveBack(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PREDICTIVE_BACK, enabled)
            .apply()
    }

    /**
     * Whether the top bar and bottom navigation bar blur the content behind them
     * (frosted glass). Defaults to on.
     */
    fun loadBarBlur(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BAR_BLUR, false)

    fun saveBarBlur(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BAR_BLUR, enabled)
            .apply()
    }

    /**
     * 是否使用悬浮液态玻璃胶囊底栏（KSU 同款）。默认关：使用原版
     * 通栏 NavigationBar；开启后主页底栏变为悬浮玻璃胶囊。
     */
    fun loadFloatingBottomBar(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FLOATING_BOTTOM_BAR, false)

    fun saveFloatingBottomBar(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FLOATING_BOTTOM_BAR, enabled)
            .apply()
    }

    /**
     * 是否启用液态玻璃顶栏与玻璃按钮（依赖「模糊」，仅模糊开启时有意义）。
     */
    fun loadGlassEffect(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_GLASS_EFFECT, false)

    fun saveGlassEffect(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_GLASS_EFFECT, enabled)
            .apply()
    }

    /** 上次完成欢迎流程时所处的版本号；空表示从未完成。 */
    fun loadWelcomeVersion(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_WELCOME_VERSION, "") ?: ""

    fun saveWelcomeVersion(context: Context, version: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_WELCOME_VERSION, version)
            .apply()
    }

    /** 已确认以只读模式跳过欢迎流程的版本号（root 失效时）。 */
    fun loadReadonlyAckVersion(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_READONLY_ACK_VERSION, "") ?: ""

    fun saveReadonlyAckVersion(context: Context, version: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_READONLY_ACK_VERSION, version)
            .apply()
    }

    /** 清除只读确认标记：root 恢复、重新获得写权限时调用。 */
    fun clearReadonlyAckVersion(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_READONLY_ACK_VERSION)
            .apply()
    }
}
