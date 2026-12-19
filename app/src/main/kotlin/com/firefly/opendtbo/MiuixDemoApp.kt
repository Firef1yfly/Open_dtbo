package com.firefly.opendtbo

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.launch
import androidx.core.view.WindowCompat
import kotlinx.serialization.Serializable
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
import top.yukonga.miuix.kmp.icon.symbol.Battery
import top.yukonga.miuix.kmp.icon.symbol.Data
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.ScreenSize
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.nav.core.NavController
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.nav.transition.NavTransitions

private enum class Page(val label: String, val icon: ImageVector) {
    Device("设备信息", MiuixIcons.Symbol.HomeScreen.toImageVector()),
    Screen("屏幕", MiuixIcons.Symbol.ScreenSize.toImageVector()),
    Battery("电池和充电（实验性功能）", MiuixIcons.Symbol.Battery.toImageVector()),
    Dtbo("DTBO 分区", MiuixIcons.Symbol.Data.toImageVector()),
    Settings("设置", MiuixIcons.Symbol.Settings.toImageVector()),
}

/**
 * Navigation routes rendered by the official Miuix [NavDisplay]. [Main] is the tab host; every
 * other route is a second-level page pushed on top of it. Because each route owns a full screen
 * (top bar + content + bottom bar), a push/pop slides the whole screen together and predictive
 * back follows the finger 1:1 — both driven by the nav runtime, no manual animation glue.
 */
@Serializable
private sealed interface Route : NavKey {
    @Serializable data object Main : Route
    @Serializable data object About : Route
    @Serializable data object RefreshRate : Route
    @Serializable data object DtboUnpack : Route
}

@Composable
fun MiuixDemoApp() {
    var currentPage by remember { mutableStateOf(Page.Device) }

    val context = LocalContext.current
    // Seeded synchronously from SharedPreferences so the first frame already
    // uses the saved appearance (no light/dark flash on launch).
    var themeMode by remember { mutableStateOf(AppThemeMode.load(context)) }
    // ThemeController exposes colorSchemeMode as read-only, so a mode change
    // recreates the controller; MiuixTheme then recomposes with the new scheme.
    val themeController = remember(themeMode) {
        ThemeController(colorSchemeMode = themeMode.colorSchemeMode)
    }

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

    // Update check: fetch the latest GitHub release, prompt only when it is newer
    // than the running version and the user has not ignored that version.
    var updateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var ignoredVersion by remember { mutableStateOf(UpdateChecker.loadIgnoredVersion(context)) }
    // 首页绿色卡片下的小字：检查更新状态。
    var updateStatus by remember { mutableStateOf("点击检查更新") }

    // 电池页首次点击警告：每次启动 App 第一次进电池页时弹一次。
    var showBatteryWarning by remember { mutableStateOf(false) }

    // 检查更新：启动时静默检查，点击卡片时带状态提示。发现新版本且未被忽略则弹窗。
    suspend fun doCheckUpdate(silent: Boolean) {
        if (!silent) updateStatus = "正在检查更新…"
        UpdateChecker.check().fold(
            onSuccess = { info ->
                when {
                    info == null -> {
                        if (!silent) updateStatus = "已是最新版本"
                    }
                    info.version == ignoredVersion -> {
                        if (!silent) updateStatus = "已忽略该版本（${info.version}）"
                    }
                    else -> {
                        updateInfo = info
                        updateStatus = "发现新版本 ${info.version}"
                        showUpdateDialog = true
                    }
                }
            },
            onFailure = {
                if (!silent) updateStatus = "检查失败，请检查网络"
            },
        )
    }

    // 启动时静默检查一次（失败不打扰用户）。
    LaunchedEffect(Unit) {
        doCheckUpdate(silent = true)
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
        // The nav back stack: one base tab-host entry + pushed second-level pages.
        // Persisted across configuration changes / process death by NavDisplay's key type.
        val backStack = rememberNavBackStack<Route>(Route.Main)
        val navController = remember(backStack) { NavController(backStack) }

        // Predictive-back toggle: NavDisplay drives the preview through the dispatcher in
        // LocalNavigationEventDispatcherOwner. When the toggle is off we give it a disabled
        // child dispatcher (back falls through to the plain BackHandler below).
        val parentOwner = LocalNavigationEventDispatcherOwner.current
        val scopedOwner = remember(parentOwner) {
            val parent = parentOwner?.navigationEventDispatcher
            if (parent != null) {
                val dispatcher = NavigationEventDispatcher(parent)
                object : NavigationEventDispatcherOwner {
                    override val navigationEventDispatcher: NavigationEventDispatcher = dispatcher
                }
            } else null
        }
        if (scopedOwner != null) {
            SideEffect {
                scopedOwner.navigationEventDispatcher.isEnabled = predictiveBackEnabled
            }
            DisposableEffect(scopedOwner) {
                onDispose { scopedOwner.navigationEventDispatcher.dispose() }
            }
        }
        val navBackOwner = if (predictiveBackEnabled) scopedOwner ?: parentOwner else scopedOwner
        val navContent: @Composable () -> Unit = {
            NavDisplay(
                backStack = backStack,
                modifier = Modifier.fillMaxSize(),
                onBack = { navController.pop() },
                transition = NavTransitions.MiuixDefault,
                effects = NavDisplayEffects(
                    cornerClipRadius = rememberNavSystemCornerRadius(),
                    dimAmount = 0f,
                    backdropColor = MiuixTheme.colorScheme.surface,
                ),
            ) {
                entry<Route.Main> {
                    MainScreen(
                        currentPage = currentPage,
                        onPageChange = { currentPage = it },
                        onOpenRefreshRate = { navController.push(Route.RefreshRate) },
                        onOpenUnpack = { navController.push(Route.DtboUnpack) },
                        onShowAbout = { navController.push(Route.About) },
                        isDark = isDark,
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
                        updateInfo = updateInfo,
                        ignoredVersion = ignoredVersion,
                        onUpdateClick = { info ->
                            updateInfo = info
                            showUpdateDialog = true
                        },
                        updateStatus = updateStatus,
                        onCheckUpdate = { scope.launch { doCheckUpdate(silent = false) } },
                        onBatteryTabClick = {
                            if (!AppState.batteryWarningShown) {
                                AppState.batteryWarningShown = true
                                showBatteryWarning = true
                            }
                        },
                    )
                }
                entry<Route.RefreshRate> {
                    SubScreen(
                        title = "刷新率管理",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding -> RefreshRatePage(innerPadding = padding) }
                }
                entry<Route.About> {
                    AboutPage(onBack = { navController.pop() })
                }
                entry<Route.DtboUnpack> {
                    SubScreen(
                        title = "dtbo 解包",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding -> DtboUnpackPage(innerPadding = padding) }
                }
            }
        }
        if (navBackOwner != null) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalNavigationEventDispatcherOwner provides navBackOwner,
                content = navContent,
            )
        } else {
            navContent()
        }

        // When predictive preview is off, NavDisplay's handler is disabled; a plain
        // BackHandler keeps返回 working (without the finger-follow preview).
        if (!predictiveBackEnabled) {
            BackHandler(enabled = backStack.size > 1) { navController.pop() }
        }
        // Back on the tab host returns to the first tab instead of exiting.
        BackHandler(enabled = backStack.size == 1 && currentPage != Page.Device) {
            currentPage = Page.Device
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

        // 电池页首次进入警告：修改充电/电池节点有风险，先让用户确认。
        WindowDialog(
            show = showBatteryWarning,
            title = "电池与充电（实验性功能）风险警告",
            summary = "这是实验性功能，尚不充分验证。本页直接修改电池与充电的底层节点（关机电压、充电电流、温控等）及 dtbo 设备树，属于系统级写操作。错误的数值可能导致续航异常、充电停止、黑屏或无法开机，且可能失去保修。请务必确认：已了解风险、已备份原厂镜像、已备好救砖手段（fastboot / 9008）。",
            onDismissRequest = { showBatteryWarning = false },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    text = "我知道了",
                    onClick = { showBatteryWarning = false },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }

        // Update prompt: shows the release notes with 忽略 / 更新 actions.
        // 忽略 persists the version so it won't be shown again until the next release.
        updateInfo?.let { info ->
            WindowDialog(
                show = showUpdateDialog,
                title = "发现新版本 ${info.version}",
                summary = "当前版本 ${BuildConfig.VERSION_NAME} · 是否更新到 ${info.version}？",
                onDismissRequest = { showUpdateDialog = false },
            ) {
                Text(
                    text = "更新内容",
                    style = MiuixTheme.textStyles.title3,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                Text(
                    text = info.notes,
                    style = MiuixTheme.textStyles.body2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 12.dp),
                )
                Row(horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(
                        text = "忽略",
                        onClick = {
                            ignoredVersion = info.version
                            UpdateChecker.saveIgnoredVersion(context, info.version)
                            showUpdateDialog = false
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(20.dp))
                    TextButton(
                        text = "更新",
                        onClick = {
                            UpdateChecker.openUpdate(context, info)
                            showUpdateDialog = false
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }
}

/** Theme/translucent styling shared by the frosted top and bottom bars. */
@Composable
private fun rememberBarStyle(blurBars: Boolean): BarStyle {
    val backdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val color = if (blurBars) {
        MiuixTheme.colorScheme.surface.copy(alpha = 0.72f)
    } else {
        MiuixTheme.colorScheme.surface
    }
    val modifier = if (blurBars) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },
            effects = { blur(24f * density.density) },
        )
    } else {
        Modifier
    }
    return BarStyle(color, modifier, backdrop)
}

private class BarStyle(
    val color: Color,
    val blurModifier: Modifier,
    val backdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
)

/** The tab host: large title + bottom navigation + the four tab pages. */
@Composable
private fun MainScreen(
    currentPage: Page,
    onPageChange: (Page) -> Unit,
    onOpenRefreshRate: () -> Unit,
    onOpenUnpack: () -> Unit,
    onShowAbout: () -> Unit,
    isDark: Boolean,
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    blurBars: Boolean,
    onBlurBarsChange: (Boolean) -> Unit,
    predictiveBackEnabled: Boolean,
    onPredictiveBackChange: (Boolean) -> Unit,
    updateInfo: UpdateChecker.UpdateInfo?,
    ignoredVersion: String?,
    onUpdateClick: (UpdateChecker.UpdateInfo) -> Unit,
    updateStatus: String,
    onCheckUpdate: () -> Unit,
    onBatteryTabClick: () -> Unit,
) {
    val bar = rememberBarStyle(blurBars)
    val scrollBehavior = key(currentPage) { MiuixScrollBehavior() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = if (currentPage == Page.Device) "Open DTBO" else currentPage.label,
                largeTitle = if (currentPage == Page.Device) "Open DTBO" else currentPage.label,
                color = bar.color,
                modifier = bar.blurModifier,
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(bar.blurModifier)
                    .background(bar.color),
            ) {
                NavigationBar(color = Color.Transparent) {
                    Page.entries.forEach { page ->
                        NavigationBarItem(
                            selected = currentPage == page,
                            onClick = {
                                onPageChange(page)
                                if (page == Page.Battery) onBatteryTabClick()
                            },
                            icon = page.icon,
                            label = page.label,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(bar.backdrop)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .background(MiuixTheme.colorScheme.surface),
        ) {
            AnimatedContent(
                targetState = currentPage,
                transitionSpec = PageTransitions.spec { initial, target ->
                    if (target.ordinal >= initial.ordinal) {
                        PageTransitions.Kind.PagerForward
                    } else {
                        PageTransitions.Kind.PagerBackward
                    }
                },
                label = "tabTransition",
            ) { targetPage ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MiuixTheme.colorScheme.surface),
                ) {
                    when (targetPage) {
                        Page.Device -> DeviceInfoPage(
                            innerPadding = innerPadding,
                            isDark = isDark,
                            updateInfo = updateInfo,
                            ignoredVersion = ignoredVersion,
                            onUpdateClick = onUpdateClick,
                            updateStatus = updateStatus,
                            onCheckUpdate = onCheckUpdate,
                        )
                        Page.Screen -> ScreenPage(
                            innerPadding = innerPadding,
                            onOpenRefreshRate = onOpenRefreshRate,
                        )
                        Page.Battery -> BatteryPage(innerPadding = innerPadding)
                        Page.Dtbo -> DtboPage(
                            innerPadding = innerPadding,
                            onOpenUnpack = onOpenUnpack,
                            panelToken = AppState.deviceInfo?.panelToken,
                        )
                        Page.Settings -> SettingsPage(
                            innerPadding = innerPadding,
                            themeMode = themeMode,
                            onThemeModeChange = onThemeModeChange,
                            blurBars = blurBars,
                            onBlurBarsChange = onBlurBarsChange,
                            predictiveBackEnabled = predictiveBackEnabled,
                            onPredictiveBackChange = onPredictiveBackChange,
                            onShowAbout = onShowAbout,
                        )
                    }
                }
            }
        }
    }
}

/**
 * A second-level page: small top bar with a back arrow, no bottom navigation bar.
 * Rendered as a full NavDisplay entry so it slides in as a whole screen.
 */
@Composable
private fun SubScreen(
    title: String,
    onBack: () -> Unit,
    blurBars: Boolean,
    content: @Composable (PaddingValues) -> Unit,
) {
    val bar = rememberBarStyle(blurBars)
    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = title,
                color = bar.color,
                modifier = bar.blurModifier,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                            contentDescription = "返回",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(bar.backdrop)
                .background(MiuixTheme.colorScheme.surface),
        ) {
            content(innerPadding)
        }
    }
}
