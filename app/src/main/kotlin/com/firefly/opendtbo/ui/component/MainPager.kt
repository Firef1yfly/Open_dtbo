package com.firefly.opendtbo.ui.component

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerDefaults.flingBehavior
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassNavigationRail
import top.yukonga.miuix.kmp.glass.GlassNavigationRailState
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerInterceptionMode
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import top.yukonga.miuix.kmp.utils.springAnimateToPage

val LocalRailTitleAlpha = staticCompositionLocalOf<() -> Float> { { 1f } }
val LocalRailCenterObstructionStart = staticCompositionLocalOf<() -> Dp> { { Dp.Unspecified } }
val LocalRailStart = staticCompositionLocalOf<() -> Dp> { { 0.dp } }

/** 与 KSU MainPagerState 同构：tab 点击立刻更新选中态，动画结束后与 pager 对齐。 */
@androidx.compose.runtime.Stable
class MainPagerState(
    val pagerState: PagerState,
    private val coroutineScope: CoroutineScope,
    private val animatePageChanges: () -> Boolean,
) {
    var selectedPage by mutableIntStateOf(pagerState.currentPage)
        private set

    var isNavigating by mutableStateOf(false)
        private set

    private var navJob: Job? = null

    fun animateToPage(targetIndex: Int) {
        if (targetIndex == selectedPage) return
        navJob?.cancel()
        selectedPage = targetIndex
        isNavigating = true
        navJob = coroutineScope.launch {
            val myJob = coroutineContext.job
            try {
                if (animatePageChanges()) {
                    pagerState.springAnimateToPage(targetIndex)
                } else {
                    pagerState.scrollToPage(targetIndex)
                }
            } finally {
                if (navJob == myJob) {
                    isNavigating = false
                    if (pagerState.currentPage != targetIndex) {
                        selectedPage = pagerState.currentPage
                    }
                }
            }
        }
    }

    fun syncPage() {
        if (!isNavigating && selectedPage != pagerState.currentPage) {
            selectedPage = pagerState.currentPage
        }
    }
}

@Composable
fun rememberMainPagerState(
    pagerState: PagerState,
    coroutineScope: CoroutineScope = rememberCoroutineScope(),
    animatePageChanges: () -> Boolean = { true },
): MainPagerState {
    val latest = rememberUpdatedState(animatePageChanges)
    return remember(pagerState, coroutineScope) {
        MainPagerState(pagerState, coroutineScope) { latest.value() }
    }
}

data class NavTab(val label: String, val icon: ImageVector)

/** KSU 同构主导航：HorizontalPager 跟手横滑 + GlassNavigationBar；大屏使用 GlassNavigationRail。 */
@Composable
fun MainPager(
    tabs: List<NavTab>,
    pagerState: PagerState,
    mainState: MainPagerState,
    blurBackdrop: LayerBackdrop?,
    floatingBackdrop: LayerBackdrop,
    floatingBottomBar: Boolean,
    floatingGlassEnabled: Boolean,
    barColor: Color,
    barBlurModifier: Modifier,
    useRail: Boolean,
    railState: GlassNavigationRailState?,
    batteryTabIndex: Int = -1,
    onBatteryTabClick: () -> Unit,
    floatingBarContent: @Composable (activateTab: (Int) -> Unit) -> Unit,
    content: @Composable (page: Int, bottomPadding: Dp) -> Unit,
) {
    val pagerMode = PagerInterceptionMode.CrossAxis
    val interceptPagerGestures = pagerMode == PagerInterceptionMode.CrossAxis
    val fling = flingBehavior(state = pagerState, snapAnimationSpec = PagerNavigationSpringSpec)
    val navItems = remember(tabs) {
        tabs.map { tab -> GlassNavigationItem(icon = tab.icon, label = tab.label) }
    }
    val pagerContent: @Composable (Dp) -> Unit = { bottomInnerPadding ->
        // 录制层只包页面内容，绝不包含底栏本身；否则底栏 drawBackdrop 会采样到自身而非页面，
        // 表现为「底栏没有接入模糊」。这与 KSU MainActivity 的 pagerContent 结构一致。
        Box(
            modifier = if (!floatingBottomBar && blurBackdrop != null && isRuntimeShaderSupported()) {
                Modifier.layerBackdrop(blurBackdrop)
            } else {
                Modifier
            },
        ) {
            HorizontalPager(
                modifier = Modifier
                    .pagerGestureOverride(
                        pagerState = pagerState,
                        flingBehavior = fling,
                        mode = pagerMode,
                        enabled = true,
                    )
                    .then(
                        if (floatingBottomBar && !useRail && floatingGlassEnabled && isRuntimeShaderSupported()) {
                            Modifier.layerBackdrop(floatingBackdrop)
                        } else {
                            Modifier
                        },
                    ),
                state = pagerState,
                beyondViewportPageCount = 1,
                overscrollEffect = null,
                userScrollEnabled = true,
                pageNestedScrollConnection = if (interceptPagerGestures) {
                    PagerGestureNestedScrollConnection
                } else {
                    PagerDefaults.pageNestedScrollConnection(
                        state = pagerState,
                        orientation = Orientation.Horizontal,
                    )
                },
                flingBehavior = fling,
            ) { page ->
                Box(Modifier.fillMaxSize()) { content(page, bottomInnerPadding) }
            }
        }
    }
    LaunchedEffect(pagerState.currentPage) { mainState.syncPage() }

    if (useRail && railState != null) {
        val navBarBottomPadding = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                pagerContent(navBarBottomPadding)
            }
            GlassNavigationRail(
                items = navItems,
                selectedIndex = mainState.selectedPage,
                onSelect = { index ->
                    mainState.animateToPage(index)
                    if (index == batteryTabIndex) onBatteryTabClick()
                },
                backdrop = blurBackdrop,
                state = railState,
            )
        }
    } else {
        val guardedModifier = Modifier.pointerInput(Unit) { detectTapGestures { } }
        val barHeight = 64.dp
        val bottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // 每个需要采样的 backdrop 恰好一个录制点：悬浮胶囊录制在 HorizontalPager，通栏玻璃录制在 Pager 外层。
        Box(Modifier.fillMaxSize()) {
            pagerContent(
                if (floatingBottomBar) {
                    // 胶囊 64dp + 顶部安全间隙 32dp（原 28dp 净增 4dp，让长说明/灰色小字
                    // 停留在 lens 折射采样带之外，避免细字被玻璃糊化）+ 底部 inset。
                    32.dp + barHeight + maxOf(bottomPadding, 28.dp)
                } else {
                    barHeight + bottomPadding
                },
            )
            Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                if (floatingBottomBar) {
                    floatingBarContent { index ->
                        mainState.animateToPage(index)
                        if (index == batteryTabIndex) onBatteryTabClick()
                    }
                } else {
                    // 关闭「悬浮底栏」时回退原版全宽贴底毛玻璃 NavigationBar，
                    // 不是 GlassNavigationBar 的居中胶囊形态。
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(barBlurModifier)
                            .background(barColor),
                    ) {
                        NavigationBar(color = Color.Transparent) {
                            tabs.forEachIndexed { index, tab ->
                                NavigationBarItem(
                                    selected = mainState.selectedPage == index,
                                    onClick = {
                                        mainState.animateToPage(index)
                                        if (index == batteryTabIndex) onBatteryTabClick()
                                    },
                                    icon = tab.icon,
                                    label = tab.label,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
