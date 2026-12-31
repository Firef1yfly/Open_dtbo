package com.firefly.opendtbo.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import com.firefly.opendtbo.AppThemeMode

/**
 * 判断当前是否渲染深色。项目主题状态由 [AppThemeMode] 驱动，
 * 与 MiuixDemoApp 的 isDark 解析逻辑保持一致。
 */
@Composable
fun isInDarkTheme(themeMode: AppThemeMode): Boolean = themeMode.resolveDark(isSystemInDarkTheme())
