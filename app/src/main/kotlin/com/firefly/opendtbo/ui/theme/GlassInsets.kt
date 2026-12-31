package com.firefly.opendtbo.ui.theme

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.windowInsetsPadding

/** 玻璃顶栏按钮的统一尺寸（miuix GlassTopAppBarDefaults.ButtonSize 对齐）。 */
import androidx.compose.ui.unit.dp

internal val GLASS_BUTTON_SIZE = 40.dp

/**
 * 页面横向安全边距（系统栏 + 刘海），玻璃顶栏的 contentModifier 用，
 * 与 KSU 的 miuixPageHorizontalInsets 同构但不含 Rail 逻辑（本项目无 Rail）。
 */
@Composable
internal fun glassPageHorizontalInsets(): WindowInsets {
    val systemBars = WindowInsets.systemBars
    val captionBar = WindowInsets.captionBar
    val displayCutout = WindowInsets.displayCutout
    return remember(systemBars, captionBar, displayCutout) {
        systemBars.union(captionBar).union(displayCutout)
            .only(WindowInsetsSides.Horizontal)
    }
}

/** 玻璃顶栏内容 Modifier：横向安全边距 + 顶部安全边距。 */
@Composable
internal fun Modifier.glassPageTopBarInsets(): Modifier =
    windowInsetsPadding(glassPageHorizontalInsets())
        .windowInsetsPadding(glassSafeTopInsets())

@Composable
private fun glassSafeTopInsets(): WindowInsets {
    val systemBars = WindowInsets.systemBars
    val captionBar = WindowInsets.captionBar
    val displayCutout = WindowInsets.displayCutout
    return remember(systemBars, captionBar, displayCutout) {
        systemBars.union(captionBar).union(displayCutout)
            .only(WindowInsetsSides.Top)
    }
}
