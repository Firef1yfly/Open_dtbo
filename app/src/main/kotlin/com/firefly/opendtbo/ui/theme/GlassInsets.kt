package com.firefly.opendtbo.ui.theme

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.overScrollVertical

/** 玻璃顶栏按钮的统一尺寸（miuix GlassTopAppBarDefaults.ButtonSize 对齐）。 */
internal val GLASS_BUTTON_SIZE = 40.dp

/**
 * 页面横向安全边距（系统栏 + 刘海 + Rail 展开占位），玻璃顶栏的 contentModifier 用，
 * 与 KSU 的 miuixPageHorizontalInsets 同构但 Rail 宽度由 [railStart] 动态提供。
 */
@Composable
internal fun glassPageHorizontalInsets(railStart: () -> Dp = { 0.dp }): WindowInsets {
    val systemBars = WindowInsets.systemBars
    val captionBar = WindowInsets.captionBar
    val displayCutout = WindowInsets.displayCutout
    return remember(systemBars, captionBar, displayCutout, railStart) {
        val safe = systemBars.union(captionBar).union(displayCutout).only(WindowInsetsSides.Horizontal)
        val rail = object : WindowInsets {
            override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int =
                if (layoutDirection == LayoutDirection.Ltr) with(density) { railStart().roundToPx() } else 0

            override fun getRight(density: Density, layoutDirection: LayoutDirection): Int =
                if (layoutDirection == LayoutDirection.Rtl) with(density) { railStart().roundToPx() } else 0

            override fun getTop(density: Density) = 0
            override fun getBottom(density: Density) = 0
        }
        safe.add(rail)
    }
}

/** 玻璃顶栏内容 Modifier：横向安全边距 + 顶部安全边距。 */
@Composable
internal fun glassPageHorizontalInsets(): WindowInsets =
    glassPageHorizontalInsets { 0.dp }

@Composable
internal fun Modifier.glassPageTopBarInsets(railStart: () -> Dp = { 0.dp }): Modifier =
    windowInsetsPadding(glassPageHorizontalInsets(railStart))
        .windowInsetsPadding(glassSafeTopInsets())

@Composable
internal fun glassSafeTopInsets(): WindowInsets {
    val systemBars = WindowInsets.systemBars
    val captionBar = WindowInsets.captionBar
    val displayCutout = WindowInsets.displayCutout
    return remember(systemBars, captionBar, displayCutout) {
        systemBars.union(captionBar).union(displayCutout)
            .only(WindowInsetsSides.Top)
            .union(WindowInsets(top = top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults.MinTopInset))
    }
}

/** Rail 内容开始位置：与 KSU RailInsets 同构，按展开进度线性插值。 */
@Composable
internal fun railContentStart(railProgress: () -> Float): WindowInsets {
    val systemBars = WindowInsets.systemBars
    val captionBar = WindowInsets.captionBar
    val displayCutout = WindowInsets.displayCutout
    return remember(systemBars, captionBar, displayCutout, railProgress) {
        val safe = systemBars.union(captionBar).union(displayCutout).only(WindowInsetsSides.Horizontal)
        val rail = object : WindowInsets {
            override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int =
                if (layoutDirection == LayoutDirection.Ltr) {
                    with(density) {
                        ((top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults.Margin +
                            top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults.ExpandedWidth) * railProgress()).roundToPx()
                    }
                } else 0

            override fun getRight(density: Density, layoutDirection: LayoutDirection): Int =
                if (layoutDirection == LayoutDirection.Rtl) {
                    with(density) {
                        ((top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults.Margin +
                            top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults.ExpandedWidth) * railProgress()).roundToPx()
                    }
                } else 0

            override fun getTop(density: Density) = 0
            override fun getBottom(density: Density) = 0
        }
        safe.add(rail)
    }
}

/** 与 KSU shouldShowSplitPane 一致：可用宽度 >= 840dp 时显示大屏 Rail。 */
@Composable
internal fun shouldShowSplitPane(): Boolean {
    val density = Density(LocalResources.current.displayMetrics.density)
    val direction = LocalLayoutDirection.current
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.captionBar).union(WindowInsets.displayCutout)
    val availableWidth = LocalWindowInfo.current.containerSize.width -
        safeInsets.getLeft(density, direction) - safeInsets.getRight(density, direction)
    return availableWidth >= 840f * density.density
}

/** 与 KSU TopAppBarScroll.kt 同构：把页面纵向越界量传给顶栏滚动状态。 */
internal fun Modifier.overScrollTopAppBar(scrollBehavior: ScrollBehavior): Modifier {
    val onOffsetChanged: (Float) -> Unit = { scrollBehavior.state.overscrollOffset = it }
    return overScrollVertical(onOffsetChanged = onOffsetChanged)
}

/** KSU 同构列表滚动修饰：焦点恢复、末端触感、顶栏越界联动与 nestedScroll。 */
@Composable
internal fun pageScrollModifier(scrollBehavior: ScrollBehavior?): Modifier {
    val nested = if (scrollBehavior != null) {
        Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
    } else {
        Modifier
    }
    return remember(scrollBehavior, nested) {
        if (scrollBehavior == null) {
            Modifier
        } else {
            Modifier
                .focusRestorer()
                .scrollEndHaptic()
                .overScrollTopAppBar(scrollBehavior)
                .then(nested)
        }
    }
}

/** KSU TopAppBarScroll 同款：列表可回滚或顶栏越界时判定内容已滚入顶栏下。 */
@Composable
internal fun rememberTopBarOverlap(
    listState: LazyListState,
    scrollBehavior: ScrollBehavior,
    hasList: Boolean = true,
): Boolean = remember(listState, scrollBehavior, hasList) {
    derivedStateOf {
        (hasList && listState.canScrollBackward) || scrollBehavior.state.overscrollOffset < -1f
    }
}.value
