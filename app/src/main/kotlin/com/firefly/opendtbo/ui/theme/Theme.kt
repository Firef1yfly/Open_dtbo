package com.firefly.opendtbo.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.firefly.opendtbo.AppThemeMode
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 判断当前是否渲染深色。项目主题状态由 [AppThemeMode] 驱动，
 * 与 MiuixDemoApp 的 isDark 解析逻辑保持一致。
 */
@Composable
fun isInDarkTheme(themeMode: AppThemeMode): Boolean = themeMode.resolveDark(isSystemInDarkTheme())

/**
 * 全局弹窗玻璃 backdrop：由 MiuixDemoApp 在页面内容层挂 layerBackdrop 后
 * provide，各页面弹窗（GlassDialog）统一从这里取采样源，与顶/底栏同源。
 */
val LocalDialogBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * 全局「模糊」开关状态：由 MiuixDemoApp provide，页面级弹窗组件
 * 通过它决定走玻璃弹窗还是原版弹窗，无需逐层传参。
 */
val LocalBlurEnabled = staticCompositionLocalOf { false }

/**
 * 液态玻璃总开关：由 MiuixDemoApp 提供，值为
 * `glassEffect && blurBars && isRuntimeShaderSupported()`。
 * 与 [LocalBlurEnabled] 分离，避免关闭「液态玻璃」后文字卡片仍呈玻璃态。
 */
val LocalGlassEffectEnabled = staticCompositionLocalOf { false }
