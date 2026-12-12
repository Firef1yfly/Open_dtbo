package top.yukonga.miuix.demo

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

private enum class Page(val label: String, val icon: ImageVector) {
    Device("设备信息", MiuixIcons.Symbol.HomeScreen.toImageVector()),
    Settings("设置", MiuixIcons.Symbol.Settings.toImageVector()),
}

/**
 * Second-level screens pushed on top of a tab. They hide the tab bar and get a
 * back arrow in the top bar, so every sub page behaves the same way.
 */
private enum class SubPage(val title: String) {
    About("关于"),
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

        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = subPage?.title ?: currentPage.label,
                    color = barColor,
                    modifier = barBlurModifier,
                    navigationIcon = {
                        if (subPage != null) {
                            IconButton(onClick = { subPage = null }) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                    contentDescription = "返回",
                                )
                            }
                        }
                    },
                )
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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop),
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
                                null -> Unit
                            }
                        }
                        currentPage == Page.Device -> DeviceInfoPage(innerPadding = innerPadding, isDark = isDark)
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
    }
}
