package top.yukonga.miuix.demo

import android.content.Context
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/**
 * User-selectable appearance. Persisted so the choice survives process death.
 */
enum class AppThemeMode(val label: String, val colorSchemeMode: ColorSchemeMode) {
    System("跟随系统", ColorSchemeMode.System),
    Light("浅色", ColorSchemeMode.Light),
    Dark("深色", ColorSchemeMode.Dark);

    /** Whether this mode renders dark, given the current system state. */
    fun resolveDark(systemInDark: Boolean): Boolean = when (this) {
        System -> systemInDark
        Light -> false
        Dark -> true
    }

    companion object {
        private const val PREF_NAME = "miuix_demo_prefs"
        private const val KEY_THEME_MODE = "theme_mode"

        val labels: List<String> = entries.map { it.label }

        fun load(context: Context): AppThemeMode {
            val index = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_THEME_MODE, System.ordinal)
            return entries.getOrElse(index) { System }
        }

        fun save(context: Context, mode: AppThemeMode) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_THEME_MODE, mode.ordinal)
                .apply()
        }
    }
}
