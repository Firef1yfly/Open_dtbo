package com.firefly.opendtbo

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.core.view.WindowCompat
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Data
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.ScreenSize
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

private enum class Page(val label: String, val icon: ImageVector) {
    Device("设备信息", MiuixIcons.Symbol.HomeScreen.toImageVector()),
    Screen("屏幕", MiuixIcons.Symbol.ScreenSize.toImageVector()),
    Dtbo("DTBO 分区", MiuixIcons.Symbol.Data.toImageVector()),
    Settings("设置", MiuixIcons.Symbol.Settings.toImageVector()),
}

/**
 * Second-level screens pushed on top of a tab. They hide the tab bar and get a
 * back arrow in the top bar, so every sub page behaves the same way.
 */
private enum class SubPage(val title: String) {
    About("关于"),
    RefreshRate("刷新率管理"),
    DtboUnpack("dtbo 解包"),
}

@Composable
fun MiuixDemoApp() {
    var currentPage by rememberSaveable { mutableStateOf(Page.Device) }

    val context = LocalContext.current
    // Seeded synchronously from SharedPreferences so the first frame already
    // uses the saved appearance (no light/dark flash on launch).
    var themeMode by remember { mutableStateOf(AppThemeMode.load(context)) }
    // ThemeController exposes colorSchemeMode as read-only, so a mode change
    // recreates the controller; MiuixTheme then recomposes with the new scheme.
    val themeController = remember(themeMode) {
        ThemeController(colorSchemeMode = themeMode.colorSchemeMode)
    }

    // Any non-null value means a sub page is open: tab bar hidden, back pops it.
    var subPage by rememberSaveable { mutableStateOf<SubPage?>(null) }

    // Screen tab: confirm dialog before reading the dtbo partition.
    var showDtboDialog by remember { mutableStateOf(false) }
    var dumping by remember { mutableStateOf(false) }
    var dumpError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Ask once per app launch, right after the UI appears: the partition is
    // sensitive, so the user consents before anything is read.
    LaunchedEffect(Unit) {
        if (!AppState.dtboPromptAnswered) showDtboDialog = true
    }

    var blurBars by remember { mutableStateOf(AppSettings.loadBarBlur(context)) }
    var predictiveBackEnabled by remember {
        mutableStateOf(AppSettings.loadPredictiveBack(context))
    }

    val isDark = themeMode.resolveDark(isSystemInDarkTheme())

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }

    MiuixTheme(controller = themeController) {
        // Predictive back: on the settings tab, the system hands us the gesture
        // progress; we track it live and commit the navigation when the user
        // completes the swipe (cancelling springs the content back).
        var backProgress by remember { mutableFloatStateOf(0f) }
        var gestureActive by remember { mutableStateOf(false) }
        val appliedProgress by animateFloatAsState(
            targetValue = if (gestureActive) backProgress else 0f,
            animationSpec = if (gestureActive) snap() else spring(dampingRatio = 0.8f, stiffness = 400f),
            label = "predictiveBackProgress",
        )

        val canGoBack = subPage != null || currentPage != Page.Device
        fun goBack() {
            if (subPage != null) subPage = null else currentPage = Page.Device
        }

        if (predictiveBackEnabled) {
            PredictiveBackHandler(enabled = canGoBack) { events ->
                gestureActive = true
                try {
                    events.collect { backProgress = it.progress }
                    goBack()
                } finally {
                    gestureActive = false
                    backProgress = 0f
                }
            }
        } else {
            BackHandler(enabled = canGoBack) {
                backProgress = 0f
                gestureActive = false
                goBack()
            }
        }

        // Backdrop capture for the frosted top/bottom bars.
        val backdrop = rememberLayerBackdrop()
        val blurRadiusPx = 24f * LocalDensity.current.density
        val barColor = if (blurBars) {
            MiuixTheme.colorScheme.surface.copy(alpha = 0.72f)
        } else {
            MiuixTheme.colorScheme.surface
        }
        val barBlurModifier = if (blurBars) {
            Modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { RectangleShape },
                effects = { blur(blurRadiusPx) },
            )
        } else {
            Modifier
        }

        // A fresh scroll behavior per page: each tab starts with an expanded
        // large title, matching the content's own scroll position.
        val scrollBehavior = key(currentPage, subPage) { MiuixScrollBehavior() }

        Scaffold(
            topBar = {
                if (subPage != null) {
                    SmallTopAppBar(
                        title = subPage!!.title,
                        color = barColor,
                        modifier = barBlurModifier,
                        navigationIcon = {
                            IconButton(onClick = { subPage = null }) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                    contentDescription = "返回",
                                )
                            }
                        },
                    )
                } else {
                    // Miuix 大标题：标题左对齐、随内容滚动折叠成小标题。
                    TopAppBar(
                        title = if (currentPage == Page.Device) "Open DTBO" else currentPage.label,
                        largeTitle = if (currentPage == Page.Device) "Open DTBO" else currentPage.label,
                        color = barColor,
                        modifier = barBlurModifier,
                        scrollBehavior = scrollBehavior,
                    )
                }
            },
            bottomBar = {
                // The About page is a sub page: hide the tab bar so it reads as a
                // deeper level rather than a sibling tab.
                if (subPage == null) {
                    // The blur + translucent background lives on the outer Box so the
                    // gesture-inset strip is covered by the same layer as the icon row.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(barBlurModifier)
                            .background(barColor),
                    ) {
                        NavigationBar(
                            color = Color.Transparent,
                        ) {
                            Page.entries.forEach { page ->
                                NavigationBarItem(
                                    selected = currentPage == page,
                                    onClick = { currentPage = page },
                                    icon = page.icon,
                                    label = page.label,
                                )
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            // 大标题只在根页面存在：二级页用小顶栏，若仍挂着 scrollBehavior，
            // 它的 heightOffsetLimit 从未被测量（停留在 -Float.MAX_VALUE），
            // onPreScroll 会吞掉整段滑动手势，导致二级页无法滚动。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop)
                    .then(
                        if (subPage == null) {
                            Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = appliedProgress
                            translationX = size.width * 0.16f * p
                            val scale = 1f - 0.04f * p
                            scaleX = scale
                            scaleY = scale
                            alpha = 1f - 0.3f * p
                        },
                ) {
                    when {
                        // key() keeps each sub page's scroll state separate from the
                        // tab content that shares this composition slot.
                        subPage != null -> key(subPage) {
                            when (subPage) {
                                SubPage.About -> AboutPage(innerPadding = innerPadding)
                                SubPage.RefreshRate -> RefreshRatePage(innerPadding = innerPadding)
                                SubPage.DtboUnpack -> DtboUnpackPage(innerPadding = innerPadding)
                                null -> Unit
                            }
                        }
                        currentPage == Page.Device -> DeviceInfoPage(innerPadding = innerPadding, isDark = isDark)
                        currentPage == Page.Screen -> ScreenPage(
                            innerPadding = innerPadding,
                            onOpenRefreshRate = { subPage = SubPage.RefreshRate },
                        )
                        currentPage == Page.Dtbo -> DtboPage(
                            innerPadding = innerPadding,
                            onOpenUnpack = { subPage = SubPage.DtboUnpack },
                            panelToken = AppState.deviceInfo?.panelToken,
                        )
                        else -> SettingsPage(
                            innerPadding = innerPadding,
                            themeMode = themeMode,
                            onThemeModeChange = { newMode ->
                                themeMode = newMode
                                AppThemeMode.save(context, newMode)
                            },
                            blurBars = blurBars,
                            onBlurBarsChange = { enabled ->
                                blurBars = enabled
                                AppSettings.saveBarBlur(context, enabled)
                            },
                            predictiveBackEnabled = predictiveBackEnabled,
                            onPredictiveBackChange = { enabled ->
                                predictiveBackEnabled = enabled
                                AppSettings.savePredictiveBack(context, enabled)
                            },
                            onShowAbout = { subPage = SubPage.About },
                        )
                    }
                }
            }
        }

        // 首次启动弹一次：读取 dtbo 需要 Root 权限，先征得同意。
        // 之后的重新读取在「DTBO 分区」页内手动触发。
        WindowDialog(
            show = showDtboDialog,
            title = "读取 dtbo 分区",
            summary = "将使用 Root 权限把 dtbo 分区读取到应用缓存目录（tmp）并解析。之后可在「DTBO 分区」页手动重新读取。",
            onDismissRequest = {
                if (!dumping) {
                    showDtboDialog = false
                    AppState.dtboPromptAnswered = true
                }
            },
        ) {
            if (dumpError != null) {
                Text(
                    text = dumpError!!,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                )
            }
            // Miuix 对话框动作区：两枚等宽 TextButton，确定键用主色。
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    text = "取消",
                    onClick = {
                        if (!dumping) {
                            showDtboDialog = false
                            AppState.dtboPromptAnswered = true
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !dumping,
                )
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = if (dumping) "读取中…" else "确认读取",
                    onClick = {
                        if (dumping) return@TextButton
                        dumping = true
                        dumpError = null
                        scope.launch {
                            AppState.readDtbo(context).fold(
                                onSuccess = {
                                    dumping = false
                                    AppState.dtboPromptAnswered = true
                                    showDtboDialog = false
                                    currentPage = Page.Dtbo
                                },
                                onFailure = { e ->
                                    dumping = false
                                    AppState.dtboPromptAnswered = true
                                    dumpError = "读取失败：${e.message ?: "未知错误"}（需要 Root 权限）"
                                },
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !dumping,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
