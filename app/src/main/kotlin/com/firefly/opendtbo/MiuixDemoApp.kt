package com.firefly.opendtbo

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.firefly.opendtbo.device.DeviceInfoCollector
import androidx.core.view.WindowCompat
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.rememberGlassNavigationRailState
import com.firefly.opendtbo.ui.bottombar.FloatingBottomBar
import com.firefly.opendtbo.ui.bottombar.FloatingBottomBarItem
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import com.firefly.opendtbo.ui.component.LocalRailCenterObstructionStart
import com.firefly.opendtbo.ui.component.LocalRailStart
import com.firefly.opendtbo.ui.component.LocalRailTitleAlpha
import com.firefly.opendtbo.ui.component.MainPager
import com.firefly.opendtbo.ui.component.NavTab
import com.firefly.opendtbo.ui.component.rememberMainPagerState
import com.firefly.opendtbo.ui.theme.glassPageHorizontalInsets
import com.firefly.opendtbo.ui.theme.glassPageTopBarInsets
import com.firefly.opendtbo.ui.theme.railContentStart
import com.firefly.opendtbo.ui.theme.shouldShowSplitPane
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import com.firefly.opendtbo.ui.theme.LocalDialogBackdrop
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Battery
import top.yukonga.miuix.kmp.icon.symbol.Home
import top.yukonga.miuix.kmp.icon.symbol.HomeFill
import top.yukonga.miuix.kmp.icon.symbol.Rocket
import top.yukonga.miuix.kmp.icon.symbol.ScreenSize
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.SettingsFill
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

private enum class Page(val label: String, val icon: ImageVector, val filledIcon: ImageVector) {
    Device("设备信息", MiuixIcons.Symbol.Home.toImageVector(), MiuixIcons.Symbol.HomeFill.toImageVector()),
    Screen("屏幕", MiuixIcons.Symbol.ScreenSize.toImageVector(), MiuixIcons.Symbol.ScreenSize.toImageVector()),
    LiveOc("临时屏幕超频", MiuixIcons.Symbol.Rocket.toImageVector(), MiuixIcons.Symbol.Rocket.toImageVector()),
    Battery("电池和充电", MiuixIcons.Symbol.Battery.toImageVector(), MiuixIcons.Symbol.Battery.toImageVector()),
    Settings("设置", MiuixIcons.Symbol.Settings.toImageVector(), MiuixIcons.Symbol.SettingsFill.toImageVector()),
}

/** 更新 APK 应用内下载流程状态；每个状态都记录所属的发布版本，防止跨版本误用。 */
private sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState

    /** [percent] 为 0..100；总大小未知时为 -1（显示不定进度）。 */
    data class Downloading(val version: String, val percent: Int) : UpdateDownloadState
    data class Completed(val version: String, val file: File) : UpdateDownloadState
    data class Failed(val version: String, val message: String) : UpdateDownloadState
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
    @Serializable data object Dtbo : Route
    @Serializable data object DtboUnpack : Route
    @Serializable data object DtboPack : Route
    @Serializable data object DtboPackMenu : Route
    @Serializable data object LiveOcKoSelector : Route
    @Serializable data object ChargeThermalWall : Route
    @Serializable data object ChargeThermalCurve : Route
    @Serializable data object ChargeFullSpeed : Route
    @Serializable data object ChargeParams : Route
    @Serializable data class DtboBackupDetail(val record: com.firefly.opendtbo.device.BackupRecord) : Route
}


/** 顶层弹窗：必须置于根 Scaffold 内以获得 LocalDialogStates/MiuixPopupHost 宿主。 */
@Composable
private fun TopLevelDialogs(
    showBatteryWarning: Boolean,
    onDismissBatteryWarning: () -> Unit,
    blurBars: Boolean,
    dialogBackdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
    updateInfo: UpdateChecker.UpdateInfo?,
    showUpdateDialog: Boolean,
    onDismissUpdate: () -> Unit,
    downloadState: UpdateDownloadState,
    onCancelDownload: () -> Unit,
    onStartDownload: (UpdateChecker.UpdateInfo) -> Unit,
    onIgnoreUpdate: (String) -> Unit,
    onInstallApk: (File) -> Unit,
    onOpenReleasePage: (UpdateChecker.UpdateInfo) -> Unit,
) {
            AdaptiveDialog(
                show = showBatteryWarning,
                title = "电池与充电（实验性功能）风险警告",
                summary = "这是实验性功能，尚不充分验证。本页直接修改电池与充电的底层节点（关机电压、充电电流、温控等）及 dtbo 设备树，属于系统级写操作。错误的数值可能导致续航异常、充电停止、黑屏或无法开机，且可能失去保修。请务必确认：已了解风险、已备份原厂镜像、已备好救砖手段（fastboot / 9008）。",
                onDismissRequest = onDismissBatteryWarning,
                blur = blurBars,
                backdrop = dialogBackdrop,
            ) {
                Row(horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(
                        text = "我知道了",
                        onClick = onDismissBatteryWarning,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }

            // Update prompt: shows the release notes with 忽略 / 更新 actions.
            // 忽略 persists the version so it won't be shown again until the next release.
            // 确认「更新」后在应用内以多线程分段下载 APK（不再跳转浏览器），展示
            // 进度条；完成后点「安装」拉起系统安装器，失败可重试。
            // 模糊开启时走 KSU 式玻璃弹窗，关闭时回退原版 WindowDialog。
            updateInfo?.let { info ->
                // 只采用属于当前版本的下载状态，避免换版本后显示旧任务的结果。
                val rawState = downloadState
                val dl = when (rawState) {
                    is UpdateDownloadState.Downloading ->
                        if (rawState.version == info.version) rawState else UpdateDownloadState.Idle
                    is UpdateDownloadState.Completed ->
                        if (rawState.version == info.version) rawState else UpdateDownloadState.Idle
                    is UpdateDownloadState.Failed ->
                        if (rawState.version == info.version) rawState else UpdateDownloadState.Idle
                    UpdateDownloadState.Idle -> UpdateDownloadState.Idle
                }
                AdaptiveDialog(
                    show = showUpdateDialog,
                    title = "发现新版本 ${info.version}",
                    summary = when (dl) {
                        is UpdateDownloadState.Downloading ->
                            if (dl.percent >= 0) "正在下载 ${dl.percent}%"
                            else "正在下载…"
                        is UpdateDownloadState.Completed -> "下载完成，点击安装"
                        is UpdateDownloadState.Failed -> "下载失败：${dl.message}"
                        else -> "当前版本 ${BuildConfig.VERSION_NAME} · 是否更新到 ${info.version}？"
                    },
                    onDismissRequest = onDismissUpdate,
                    blur = blurBars,
                    backdrop = dialogBackdrop,
                ) {
                    Column {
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
                                .padding(bottom = if (dl is UpdateDownloadState.Downloading) 20.dp else 12.dp),
                        )
                        // 下载中：不定/确定进度条；总大小未知（percent=-1）时走不定态。
                        if (dl is UpdateDownloadState.Downloading) {
                            LinearProgressIndicator(
                                progress = dl.percent.takeIf { it >= 0 }?.let { it / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 16.dp),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.SpaceBetween) {
                            when (dl) {
                                is UpdateDownloadState.Downloading -> {
                                    TextButton(
                                        text = "取消",
                                        onClick = {
                                            onCancelDownload()
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                is UpdateDownloadState.Completed -> {
                                    TextButton(
                                        text = "安装",
                                        onClick = {
                                            onInstallApk(dl.file)
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                    )
                                }
                                is UpdateDownloadState.Failed -> {
                                    Text(
                                        text = "请检查网络连接后重试；持续失败可到项目 Release 页面手动下载。",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.padding(bottom = 12.dp),
                                    )
                                    Row(horizontalArrangement = Arrangement.SpaceBetween) {
                                        TextButton(
                                            text = "打开发布页",
                                            onClick = { onOpenReleasePage(info) },
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(Modifier.width(20.dp))
                                        TextButton(
                                            text = "重试",
                                            onClick = { onStartDownload(info) },
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.textButtonColorsPrimary(),
                                        )
                                    }
                                }
                                else -> {
                                    TextButton(
                                        text = "忽略",
                                        onClick = {
                                            onIgnoreUpdate(info.version)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(20.dp))
                                    TextButton(
                                        text = "更新",
                                        onClick = { onStartDownload(info) },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
}

@Composable
fun MiuixDemoApp() {
    val pagerState = rememberPagerState(initialPage = Page.Device.ordinal) { Page.entries.size }
    val currentPage = Page.entries.getOrNull(pagerState.settledPage) ?: Page.Device

    val context = LocalContext.current
    // Seeded synchronously from SharedPreferences so the first frame already
    // uses the saved appearance (no light/dark flash on launch).
    var themeMode by remember { mutableStateOf(AppThemeMode.load(context)) }
    // ThemeController exposes colorSchemeMode as read-only, so a mode change
    // recreates the controller; MiuixTheme then recomposes with the new scheme.
    // 与 KSU rememberMiuixThemeController 同参：isDark + Spec2025 + TonalSpot
    // （KSU 默认 miuixMonet=false、colorStyle=TonalSpot、colorSpec=SPEC_2025）。
    val resolvedDark = themeMode.resolveDark(isSystemInDarkTheme())
    val themeController = remember(themeMode, resolvedDark) {
        ThemeController(
            colorSchemeMode = themeMode.colorSchemeMode,
            isDark = resolvedDark,
            colorSpec = top.yukonga.miuix.kmp.theme.ThemeColorSpec.Spec2025,
            paletteStyle = top.yukonga.miuix.kmp.theme.ThemePaletteStyle.TonalSpot,
        )
    }

    val scope = rememberCoroutineScope()

    var blurBars by remember { mutableStateOf(AppSettings.loadBarBlur(context)) }
    var predictiveBackEnabled by remember {
        mutableStateOf(AppSettings.loadPredictiveBack(context))
    }
    var floatingBottomBar by remember {
        mutableStateOf(AppSettings.loadFloatingBottomBar(context))
    }
    var glassEffect by remember {
        mutableStateOf(AppSettings.loadGlassEffect(context))
    }
    var updateChannel by remember {
        mutableStateOf(AppSettings.UpdateChannel.load(context))
    }
    var liveOcMatch by remember { mutableStateOf<com.firefly.opendtbo.device.LiveOcCatalog.Match?>(null) }
    var selectedKoId by remember { mutableStateOf<String?>(null) }

    // 开屏自愈已迁移至 LiveOcSelfHealService（前台服务），避免息屏期间
    // Activity 动态广播随进程冻结而失效。

    // Update check: fetch the latest GitHub release, prompt only when it is newer
    // than the running version and the user has not ignored it in this session.
    // 忽略只在本次进程生效，下次进入应用对新版本仍会再次提示。
    var updateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var ignoredVersion by remember { mutableStateOf<String?>(null) }
    // 应用内下载状态：与版本绑定，驱动弹窗按钮与进度条。
    var downloadState by remember { mutableStateOf<UpdateDownloadState>(UpdateDownloadState.Idle) }
    // 当前下载任务：下载/取消都以 Job + session 为准，旧任务的结果不会写回 UI。
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadSession by remember { mutableStateOf<UpdateDownloadSession?>(null) }
    val updateApkDir = remember { File(context.filesDir, "update") }
    // 首页绿色卡片下的小字：检查更新结果（启动静默检查，卡片点击已改为进入 DTBO 分区管理）。
    var updateStatus by remember { mutableStateOf("") }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var lastCheckChannel by remember { mutableStateOf(updateChannel) }
    var manualCheckNonce by remember { mutableStateOf(0) }

    // 电池页首次点击警告：每次启动 App 第一次进电池页时弹一次。
    var showBatteryWarning by remember { mutableStateOf(false) }

    // 欢迎流程：首次安装、首次从无欢迎页的版本升级、或 root 失效时显示一次。
    // 后续版本升级不再弹；条件基于持久化记录，欢迎未完成时抑制检查更新自动弹窗。
    var welcomeDone by remember { mutableStateOf(false) }
    var welcomeChecked by remember { mutableStateOf(false) }

    // 只读模式下「重新检测 Root」的结果提示（是否已恢复写权限）。
    var rootRecheckResult by remember { mutableStateOf<String?>(null) }

    // 检查更新：按当前渠道静默检查。发现新版本则弹窗（忽略仅本次进程生效）。
    suspend fun doCheckUpdate(channel: AppSettings.UpdateChannel = updateChannel) {
        lastCheckChannel = channel
        updateStatus = "正在检查${channel.label}更新…"
        isCheckingUpdate = true
        try {
            UpdateChecker.check(channel).fold(
                onSuccess = { info ->
                    if (info != null) {
                        if (info.version != ignoredVersion) {
                            updateInfo = info
                            updateStatus = "发现新版本 ${info.version}"
                            if (welcomeDone) showUpdateDialog = true
                        } else {
                            updateStatus = "已忽略新版本 ${info.version}"
                        }
                    } else {
                        updateInfo = null
                        updateStatus = "已是最新${channel.label}"
                    }
                },
                onFailure = {
                    updateInfo = null
                    updateStatus = "检查更新失败"
                },
            )
        } finally {
            isCheckingUpdate = false
        }
    }

    // 取消当前下载任务：取消 session（断开连接）并取消协程；UI 状态由调用方决定。
    fun cancelUpdateDownload() {
        downloadSession?.cancel()
        downloadJob?.cancel()
        downloadJob = null
    }

    // 仅当该任务仍是当前任务时才写回状态，避免已取消/被替换的旧任务回来后污染 UI。
    fun updateStateIfCurrent(session: UpdateDownloadSession, state: UpdateDownloadState) {
        if (downloadSession === session) downloadState = state
    }

    // 应用内更新下载：确认弹窗后直接下载新 APK（多线程分段加速），完成后引导
    // 安装；失败可重试，可随时取消。同一时刻只保留一个任务，新任务先取消旧任务。
    fun startUpdateDownload(info: UpdateChecker.UpdateInfo) {
        val url = info.downloadUrl ?: info.apkUrl ?: run {
            // 拿不到直链时退回浏览器打开 Release 页。
            UpdateChecker.openUpdate(context, info)
            showUpdateDialog = false
            return
        }
        // 旧任务先取消并等它真正退出（释放连接与临时文件），再启动新任务。
        val previous = downloadJob
        cancelUpdateDownload()
        downloadSession = null
        val session = UpdateDownloadSession(url, File(updateApkDir, "${info.version}.apk"))
        downloadSession = session
        downloadState = UpdateDownloadState.Downloading(info.version, percent = 0)
        val job = scope.launch {
            // 等旧任务收尾，避免两个任务同时操作同一临时文件或覆盖进度。
            runCatching { previous?.join() }
            // 等待期间可能已被取消（用户点取消或又启动新任务）。
            if (downloadSession !== session) return@launch
            try {
                val file = session.run()
                if (downloadSession === session) {
                    downloadState = UpdateDownloadState.Completed(info.version, file)
                }
            } catch (e: CancellationException) {
                // 用户取消或任务被替换：由取消方负责复位状态，这里不写回。
                throw e
            } catch (t: Throwable) {
                updateStateIfCurrent(
                    session,
                    UpdateDownloadState.Failed(info.version, t.message ?: "下载失败"),
                )
            } finally {
                if (downloadSession === session) downloadJob = null
            }
        }
        downloadJob = job
    }

    // 更新信息变化（换到另一版本）或弹窗关闭时，取消不再匹配的下载任务并复位状态。
    // 弹窗关闭仅隐藏 UI，不打断已开始的下载；只有版本变更才取消。
    LaunchedEffect(updateInfo) {
        val current = downloadState
        val runningVersion = when (current) {
            is UpdateDownloadState.Downloading -> current.version
            is UpdateDownloadState.Completed -> current.version
            is UpdateDownloadState.Failed -> current.version
            UpdateDownloadState.Idle -> null
        }
        val newVersion = updateInfo?.version
        if (runningVersion != null && runningVersion != newVersion) {
            cancelUpdateDownload()
            downloadSession = null
            downloadState = UpdateDownloadState.Idle
        }
    }

    // 进度轮询：以「是否处于下载中」为稳定 key，避免百分比变化反复重启协程；
    // 下载中每 100ms 读取当前 session 的进度换算百分比。
    LaunchedEffect(downloadState is UpdateDownloadState.Downloading) {
        while (downloadState is UpdateDownloadState.Downloading) {
            val session = downloadSession
            val current = downloadState
            if (session == null || current !is UpdateDownloadState.Downloading) break
            val total = session.totalBytes
            val p = session.downloadedBytes.get()
            downloadState = UpdateDownloadState.Downloading(
                current.version,
                percent = if (total > 0) (p * 100f / total).toInt().coerceIn(0, 100) else -1,
            )
            delay(100)
        }
    }

    // Activity/Composition 销毁时同步取消下载 session（断开连接、清理半成品），
    // 仅取消 Compose 协程无法打断阻塞中的网络读取。
    DisposableEffect(Unit) {
        onDispose {
            downloadSession?.cancel()
            downloadJob?.cancel()
        }
    }

    // 决定是否需要显示欢迎流程，并据此恢复访问级别：
    // 常规启动复用上次确认的 accessLevel，不每次执行 su 探测；
    // 仅首次安装、版本首次只读确认、或用户点「重新检测 Root」时才做真实 su 检测。
    LaunchedEffect(Unit) {
        val version = BuildConfig.VERSION_NAME
        val doneVersion = AppSettings.loadWelcomeVersion(context)
        val ackVersion = AppSettings.loadReadonlyAckVersion(context)
        val cachedLevel = runCatching {
            AppSettings.loadLastAccessLevel(context)?.let(AccessLevel::valueOf)
        }.getOrNull()
        val needWelcome = doneVersion.isBlank() || (cachedLevel == AccessLevel.READ_ONLY && ackVersion != version)
        if (needWelcome) {
            val capability = withContext(Dispatchers.IO) {
                val rootOk = DeviceInfoCollector.isRootAvailable()
                if (!rootOk) AccessLevel.READ_ONLY
                else if (SelfCheckRunner.isPersistentRoot()) AccessLevel.FULL
                else AccessLevel.TEMP_OC
            }
            welcomeDone = false
            AppState.accessLevel = capability
            AppSettings.saveLastAccessLevel(context, capability.name)
        } else {
            welcomeDone = true
            AppState.accessLevel = cachedLevel ?: AccessLevel.READ_ONLY
            if (ackVersion == version) AppSettings.clearReadonlyAckVersion(context)
        }
        welcomeChecked = true
    }

    // 与欢迎页完成时机一致：门控通过后仅在成功获取或已有缓存时标记已检测，
    // 避免首次断网导致后续永久跳过云端预取。
    LaunchedEffect(welcomeChecked, welcomeDone) {
        if (!welcomeChecked || !welcomeDone) return@LaunchedEffect
        if (!AppSettings.loadLiveOcSupportChecked(context)) {
            val result = AppState.ensureLiveOcCatalog(context, force = true)
            if (result.isSuccess || AppState.liveOcCatalogUpdatedAt != null) {
                AppSettings.saveLiveOcSupportChecked(context)
            }
        } else {
            AppState.restoreLiveOcCatalogCache(context)
        }
    }

    // dtbo 分区读取与解析改为按需触发：首页只采集轻量设备信息，
    // 进入屏幕/DTBO/临时超频等需要分区数据的页面时才加载，避免每次启动都做整块 IO。
    LaunchedEffect(Unit) {
        AppState.ensureDeviceInfo(BuildConfig.VERSION_NAME)
    }

    // 启动时静默检查一次（失败不打扰用户）。忽略改为仅本次进程生效，
    // 先清掉旧版本持久化保存的忽略记录，避免升级后仍被旧值压制提示。
    LaunchedEffect(updateChannel, manualCheckNonce) {
        UpdateChecker.clearLegacyIgnoredVersion(context)
        doCheckUpdate(updateChannel)
    }

    // 只读模式下重新检测 Root：已授予则按实际能力恢复完整或临时超频模式。
    fun recheckRoot() {
        scope.launch {
            DeviceInfoCollector.resetSuAvailability()
            val capability = withContext(Dispatchers.IO) {
                val rootOk = DeviceInfoCollector.isRootAvailable()
                if (!rootOk) AccessLevel.READ_ONLY
                else if (SelfCheckRunner.isPersistentRoot()) AccessLevel.FULL
                else AccessLevel.TEMP_OC
            }
            if (capability != AccessLevel.READ_ONLY) {
                AppState.accessLevel = capability
                AppSettings.saveLastAccessLevel(context, capability.name)
                AppSettings.clearReadonlyAckVersion(context)
                rootRecheckResult = if (capability == AccessLevel.FULL) {
                    "已检测到持久化 Root，读写功能已恢复"
                } else {
                    "已检测到临时 Root，可使用临时屏幕超频"
                }
                AppState.readDtbo(context, force = true)
            } else {
                AppState.accessLevel = AccessLevel.READ_ONLY
                AppSettings.saveLastAccessLevel(context, AccessLevel.READ_ONLY.name)
                rootRecheckResult = "仍未获取到 Root 权限，请在 Root 管理器中授予后重试"
            }
        }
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

        // 全局弹窗 backdrop：与顶/底栏同一个 LayerBackdrop（各页面内容已挂
        // layerBackdrop），弹窗玻璃采样同一内容源；模糊关闭时 GlassDialog
        // 回退为不透明弹窗。
        val dialogBackdrop = rememberLayerBackdrop(
            backgroundColor = MiuixTheme.colorScheme.surface,
        )
        val glassEnabled = glassEffect && blurBars && isRuntimeShaderSupported()

        // Predictive-back toggle: 开启时为 NavDisplay 提供独立子 dispatcher 驱动跟手预览；
        // 关闭时直接让 NavDisplay 使用父 dispatcher（不依赖 disabled child 的下沉语义），
        // 由 NavDisplay.onBack 处理普通返回。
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
                scopedOwner.navigationEventDispatcher.isEnabled = true
            }
            DisposableEffect(scopedOwner) {
                onDispose { scopedOwner.navigationEventDispatcher.dispose() }
            }
        }
        val navBackOwner = if (predictiveBackEnabled) scopedOwner ?: parentOwner else parentOwner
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
                         pagerState = pagerState,
                         onOpenDtbo = { navController.push(Route.Dtbo) },
                        onOpenUnpack = { navController.push(Route.DtboUnpack) },
                        onOpenPack = { navController.push(Route.DtboPack) },
                        onOpenChargeThermalWall = { navController.push(Route.ChargeThermalWall) },
                        onOpenChargeThermalCurve = { navController.push(Route.ChargeThermalCurve) },
                        onOpenChargeFullSpeed = { navController.push(Route.ChargeFullSpeed) },
                        onOpenChargeParams = { navController.push(Route.ChargeParams) },
                        onOpenLiveOcKoSelector = { m ->
                            liveOcMatch = m
                            navController.push(Route.LiveOcKoSelector)
                        },
                        selectedKoId = selectedKoId,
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
                        floatingBottomBar = floatingBottomBar,
                        onFloatingBottomBarChange = { enabled ->
                            floatingBottomBar = enabled
                            AppSettings.saveFloatingBottomBar(context, enabled)
                        },
                        glassEffect = glassEffect,
                        onGlassEffectChange = { enabled ->
                            glassEffect = enabled
                            AppSettings.saveGlassEffect(context, enabled)
                        },
                        dialogBackdrop = dialogBackdrop,
                        predictiveBackEnabled = predictiveBackEnabled,
                        onPredictiveBackChange = { enabled ->
                            predictiveBackEnabled = enabled
                            AppSettings.savePredictiveBack(context, enabled)
                        },
                        updateChannel = updateChannel,
                        onUpdateChannelChange = { channel ->
                            updateChannel = channel
                            AppSettings.saveUpdateChannel(context, channel)
                            manualCheckNonce++
                        },
                        updateInfo = updateInfo?.takeIf { it.channel == lastCheckChannel },
                        ignoredVersion = ignoredVersion,
                        onUpdateClick = { info ->
                            updateInfo = info
                            showUpdateDialog = true
                        },
                        updateStatus = updateStatus,
                        isCheckingUpdate = isCheckingUpdate,
                        onRefreshUpdate = { manualCheckNonce++ },
                        onBatteryTabClick = {
                            if (!AppState.batteryWarningShown) {
                                AppState.batteryWarningShown = true
                                showBatteryWarning = true
                            }
                        },
                        rootRecheckResult = rootRecheckResult,
                        onRecheckRoot = ::recheckRoot,
                    )
                }
                entry<Route.Dtbo> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "DTBO 分区",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        DtboPage(
                            innerPadding = padding,
                            scrollBehavior = scrollBehavior,
                            onOpenUnpack = { navController.push(Route.DtboUnpack) },
                            onOpenPack = { navController.push(Route.DtboPack) },
                        )
                    }
                }
                entry<Route.LiveOcKoSelector> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "选择 KO 版本",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        LiveOcKoSelectorPage(
                            innerPadding = padding,
                            scrollBehavior = scrollBehavior,
                            match = liveOcMatch,
                            selectedId = selectedKoId,
                            onSelect = { entry ->
                                selectedKoId = entry.id
                                navController.pop()
                            },
                        )
                    }
                }
                entry<Route.About> {
                    AboutPage(
                        onBack = { navController.pop() },
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        isDark = isDark,
                    )
                }
                entry<Route.DtboUnpack> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "dtbo 解包",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior -> DtboUnpackPage(innerPadding = padding, scrollBehavior = scrollBehavior) }
                }
                entry<Route.DtboPack> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "DTBO分区管理",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        DtboPackPage(
                            innerPadding = padding,
                            scrollBehavior = scrollBehavior,
                            onOpenMenu = { navController.push(Route.DtboPackMenu) },
                            onOpenBackupDetail = { record ->
                                navController.push(Route.DtboBackupDetail(record))
                            },
                        )
                    }
                }
                entry<Route.DtboBackupDetail> { entry ->
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "备份详情",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        DtboBackupDetailPage(
                            innerPadding = padding,
                            scrollBehavior = scrollBehavior,
                            record = entry.record,
                        )
                    }
                }
                entry<Route.DtboPackMenu> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "打包 dtbo 镜像",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        DtboPackMenuPage(
                            innerPadding = padding,
                            scrollBehavior = scrollBehavior,
                            panelToken = AppState.deviceInfo?.panelToken,
                            onBack = { navController.pop() },
                        )
                    }
                }
                entry<Route.ChargeThermalWall> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "温控墙",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        ChargeThermalWallPage(innerPadding = padding, scrollBehavior = scrollBehavior)
                    }
                }
                entry<Route.ChargeThermalCurve> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "温控电流曲线",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        ChargeThermalCurvePage(innerPadding = padding, scrollBehavior = scrollBehavior)
                    }
                }
                entry<Route.ChargeFullSpeed> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "满速范围",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        ChargeFullSpeedPage(innerPadding = padding, scrollBehavior = scrollBehavior)
                    }
                }
                entry<Route.ChargeParams> {
                    SubScreen(
                        glass = glassEffect && blurBars && isRuntimeShaderSupported(),
                        dialogBackdrop = dialogBackdrop,
                        title = "充电参数（未验证）",
                        onBack = { navController.pop() },
                        blurBars = blurBars,
                    ) { padding, scrollBehavior ->
                        ChargeParamsPage(innerPadding = padding, scrollBehavior = scrollBehavior)
                    }
                }
            }
        }
        val wrappedNavContent: @Composable () -> Unit = {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalDialogBackdrop provides dialogBackdrop,
                LocalBlurEnabled provides blurBars,
                com.firefly.opendtbo.ui.theme.LocalGlassEffectEnabled provides glassEnabled,
                com.firefly.opendtbo.ui.component.LocalPageBackdrop provides dialogBackdrop,
            ) {
                // 对齐 KernelSU：页面 backdrop 只在 navDisplay 外层挂一次，
                // 内层页面（MainScreen/SubScreen）不得重复 layerBackdrop(same backdrop)，
                // 否则 NavDisplay 返回过渡时前后两页并存会造成同一 backdrop 嵌套录制、
                // 画面卡死在二级页。
                Box(
                    Modifier.fillMaxSize().then(
                        if (glassEnabled) Modifier.layerBackdrop(dialogBackdrop) else Modifier,
                    ),
                ) {
                    navContent()
                }
            }
        }
        // 根层 Scaffold（对齐 KernelSU 的 MainActivity）：只有它保留默认
        // MiuixPopupHost 并成为 LocalRootDialogStates；内层各 Scaffold 一律
        // 传 popupHost = {}，使 GlassDialog/OverlayDialog 统一注册到根层渲染，
        // 否则弹窗注册到内层 Scaffold 的私有 dialogStates 会导致不显示。
        Scaffold(
            containerColor = MiuixTheme.colorScheme.surface,
        ) {
            // 返回处理对齐 KernelSU 的 MainScreenBackHandler：
            // - 二级/三级页的返回完全交给 NavDisplay 的 onBack（含预测返回预览）；
            // - 仅当处于主页且不在第一个 tab 时，注册一个 NavigationBackHandler
            //   把当前 tab 切回「设备信息」，不再额外注册 BackHandler 与 NavDisplay 竞争，
            //   避免返回手势失效或一次返回被消费两次。
            MainTabBackHandler(
                isAtMainRoot = backStack.size == 1,
                isFirstTab = pagerState.currentPage == Page.Device.ordinal,
                onResetToFirstTab = {
                    scope.launch {
                        pagerState.animateScrollToPage(Page.Device.ordinal)
                    }
                },
            )
            val ownedNavContent: @Composable () -> Unit = {
                if (navBackOwner != null) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalNavigationEventDispatcherOwner provides navBackOwner,
                        content = wrappedNavContent,
                    )
                } else {
                    wrappedNavContent()
                }
            }
            ownedNavContent()
            // 顶层弹窗必须位于根 Scaffold 的 LocalDialogStates / LocalRootDialogStates
            // 作用域内，GlassDialog（OverlayDialog）注册的 dialogState 才会由根层
            // MiuixPopupHost 渲染；放在 Scaffold 外会注册到无宿主的默认空列表。
            TopLevelDialogs(
                showBatteryWarning = showBatteryWarning,
                onDismissBatteryWarning = { showBatteryWarning = false },
                blurBars = glassEnabled,
                dialogBackdrop = dialogBackdrop,
                updateInfo = updateInfo,
                showUpdateDialog = showUpdateDialog,
                onDismissUpdate = { showUpdateDialog = false },
                downloadState = downloadState,
                onCancelDownload = {
                    cancelUpdateDownload()
                    downloadSession?.cancel()
                    downloadSession = null
                    downloadState = UpdateDownloadState.Idle
                },
                onStartDownload = { info -> startUpdateDownload(info) },
                onIgnoreUpdate = { version ->
                    ignoredVersion = version
                    showUpdateDialog = false
                },
                onInstallApk = { file -> UpdateDownloadSession.installApk(context, file) },
                onOpenReleasePage = { info -> UpdateChecker.openUpdate(context, info) },
            )
        }

        // 欢迎流程覆盖层：需要显示时走欢迎/协议/自检/快照流程，完成后淡出进入主界面。
        AnimatedVisibility(
            visible = welcomeChecked && !welcomeDone,
            exit = fadeOut(animationSpec = tween(360)) +
                scaleOut(targetScale = 0.96f, animationSpec = tween(360)),
        ) {
            CompositionLocalProvider(
                LocalBlurEnabled provides glassEnabled,
                LocalDialogBackdrop provides dialogBackdrop,
            ) {
            Box(Modifier.fillMaxSize()) {
                WelcomePage { level ->
                    val version = BuildConfig.VERSION_NAME
                    AppSettings.saveWelcomeVersion(context, version)
                    AppState.accessLevel = level
                    AppSettings.saveLastAccessLevel(context, level.name)
                    if (level == AccessLevel.READ_ONLY) {
                        AppSettings.saveReadonlyAckVersion(context, version)
                    } else {
                        AppSettings.clearReadonlyAckVersion(context)
                    }
                    welcomeDone = true
                }
            }
            }
        }
    }
}

/** Theme/translucent styling shared by the frosted top and bottom bars. */
/**
 * 主页非首 tab 时的返回处理：仅此时启用，把 tab 切回「设备信息」。
 * 二级页返回由 NavDisplay 的 onBack 处理，不与此 handler 竞争。
 */
@Composable
private fun MainTabBackHandler(
    isAtMainRoot: Boolean,
    isFirstTab: Boolean,
    onResetToFirstTab: () -> Unit,
) {
    val enabled = isAtMainRoot && !isFirstTab
    val navEventState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = navEventState,
        isBackEnabled = enabled,
        onBackCompleted = onResetToFirstTab,
    )
}

/** Theme/translucent styling shared by the frosted top and bottom bars. */
@Composable
private fun rememberBarStyle(blurBars: Boolean): BarStyle {
    // 对齐 KSU MainActivity：顶栏/通栏底栏采样 blurBackdrop，悬浮胶囊采样
    // floatingBackdrop，二者分离，避免同一个 LayerBackdrop 被多路径录制导致
    // 深色滚动时卡片被反复折射放大与变色。
    val surfaceColor = MiuixTheme.colorScheme.surface
    val blurBackdrop = rememberLayerBackdrop(backgroundColor = surfaceColor)
    val floatingBackdrop = rememberLayerBackdrop(backgroundColor = surfaceColor)
    val density = LocalDensity.current
    // 缓存整个 BarStyle：drawBackdrop 的 effects lambda 每次重组新建会让
    // DrawBackdropNode.update 失效并重建模糊管线，滚动/切页时造成明显掉帧。
    val blurRadiusPx = 24f * density.density
    val modifier = rememberBarBlurModifier(blurBars, blurBackdrop, blurRadiusPx)
    val color = if (blurBars) {
        MiuixTheme.colorScheme.surface.copy(alpha = 0.72f)
    } else {
        MiuixTheme.colorScheme.surface
    }
    return BarStyle(color, modifier, blurBackdrop, floatingBackdrop)
}

/**
 * 缓存 drawBackdrop 的 Modifier 与 effects lambda：每次重组新建 lambda 会让
 * DrawBackdropNode.update 失效并重建模糊管线，滚动/切页时造成明显掉帧。
 * 外观与模糊半径完全不变，只消除重复创建。
 */
@Composable
private fun rememberBarBlurModifier(
    blurBars: Boolean,
    backdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
    blurRadiusPx: Float,
): Modifier = remember(blurBars, backdrop, blurRadiusPx) {
    if (blurBars) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },
            effects = { blur(blurRadiusPx) },
        )
    } else {
        Modifier
    }
}

private class BarStyle(
    val color: Color,
    val blurModifier: Modifier,
    val blurBackdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
    val floatingBackdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
)

/** The tab host: large title + bottom navigation + the four tab pages. */
@Composable
private fun MainScreen(
    pagerState: androidx.compose.foundation.pager.PagerState,
    onOpenDtbo: () -> Unit,
    onOpenUnpack: () -> Unit,
    onOpenPack: () -> Unit,
    onOpenLiveOcKoSelector: (com.firefly.opendtbo.device.LiveOcCatalog.Match?) -> Unit,
    onOpenChargeThermalWall: () -> Unit,
    onOpenChargeThermalCurve: () -> Unit,
    onOpenChargeFullSpeed: () -> Unit,
    onOpenChargeParams: () -> Unit,
    selectedKoId: String?,
    onShowAbout: () -> Unit,
    isDark: Boolean,
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    blurBars: Boolean,
    onBlurBarsChange: (Boolean) -> Unit,
    floatingBottomBar: Boolean,
    onFloatingBottomBarChange: (Boolean) -> Unit,
    glassEffect: Boolean,
    onGlassEffectChange: (Boolean) -> Unit,
    dialogBackdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
    predictiveBackEnabled: Boolean,
    onPredictiveBackChange: (Boolean) -> Unit,
    updateChannel: AppSettings.UpdateChannel,
    onUpdateChannelChange: (AppSettings.UpdateChannel) -> Unit,
    updateInfo: UpdateChecker.UpdateInfo?,
    ignoredVersion: String?,
    onUpdateClick: (UpdateChecker.UpdateInfo) -> Unit,
    updateStatus: String,
    isCheckingUpdate: Boolean,
    onRefreshUpdate: () -> Unit,
    onBatteryTabClick: () -> Unit,
    rootRecheckResult: String?,
    onRecheckRoot: () -> Unit,
) {
    val bar = rememberBarStyle(blurBars)
    val pageScrollBehaviors = Page.entries.map { page ->
        key(page) { MiuixScrollBehavior() }
    }
    val settlePage = Page.entries.getOrNull(pagerState.settledPage) ?: Page.Device
    val scrollBehavior = pageScrollBehaviors[settlePage.ordinal]
    val useRail = shouldShowSplitPane() && !floatingBottomBar
    val railState = if (useRail) rememberGlassNavigationRailState() else null
    val mainPagerState = rememberMainPagerState(
        pagerState = pagerState,
        animatePageChanges = { railState?.let { !it.expanded } ?: !useRail },
    )
    val railTitleAlpha: () -> Float = remember(railState) { { railState?.progress ?: 1f } }
    val railCenterObstructionStart: () -> androidx.compose.ui.unit.Dp = remember(railState) {
        {
            if (railState != null && !railState.expanded && railState.collapsedWidth > 0.dp) {
                railState.collapsedStart
            } else {
                androidx.compose.ui.unit.Dp.Unspecified
            }
        }
    }
    val railStart: () -> androidx.compose.ui.unit.Dp = remember(railState) {
        {
            (GlassNavigationRailDefaults.Margin + GlassNavigationRailDefaults.ExpandedWidth) *
                (railState?.progress ?: 0f)
        }
    }
    val safeHorizontalInsets = glassPageHorizontalInsets()

    CompositionLocalProvider(
        LocalRailTitleAlpha provides railTitleAlpha,
        LocalRailCenterObstructionStart provides railCenterObstructionStart,
        LocalRailStart provides railStart,
    ) {
    Scaffold(
        popupHost = {},
        contentWindowInsets = safeHorizontalInsets,
        topBar = {
            if (glassEffect && blurBars && isRuntimeShaderSupported()) {
                // KSU 同款玻璃顶栏：progressiveBlur 随滚动渐显，backdrop 采样页面内容。
                GlassTopAppBar(
                    title = if (settlePage == Page.Device) "Open DTBO" else settlePage.label,
                    expandable = !useRail,
                    progressiveBlur = true,
                    titleAlpha = LocalRailTitleAlpha.current,
                    centerObstructionStart = LocalRailCenterObstructionStart.current(),
                    contentModifier = Modifier.glassPageTopBarInsets(LocalRailStart.current),
                    defaultWindowInsetsPadding = false,
                    // 悬浮底栏模式下 MainPager 录制的是 floatingBackdrop，顶栏须同源采样；
                    // 通栏底栏模式下录制 blurBackdrop，与 KSU 双 backdrop 结构一致。
                    backdrop = if (floatingBottomBar) bar.floatingBackdrop else bar.blurBackdrop,
                    scrollBehavior = scrollBehavior,
                )
            } else {
                TopAppBar(
                    title = if (settlePage == Page.Device) "Open DTBO" else settlePage.label,
                    largeTitle = if (settlePage == Page.Device) "Open DTBO" else settlePage.label,
                    color = bar.color,
                    modifier = bar.blurModifier,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
    ) { innerPadding ->
        key(floatingBottomBar) {
        MainPager(
            tabs = Page.entries.map { NavTab(it.label, if (floatingBottomBar) it.filledIcon else it.icon) },
            pagerState = pagerState,
            mainState = mainPagerState,
            blurBackdrop = bar.blurBackdrop.takeIf { blurBars && isRuntimeShaderSupported() },
            floatingBackdrop = bar.floatingBackdrop,
            floatingBottomBar = floatingBottomBar,
            floatingGlassEnabled = blurBars && glassEffect,
            barColor = bar.color,
            barBlurModifier = bar.blurModifier,
            useRail = useRail,
            railState = railState,
            batteryTabIndex = Page.Battery.ordinal,
            onBatteryTabClick = onBatteryTabClick,
            floatingBarContent = { activateTab ->
                Box(Modifier.fillMaxWidth()) {
                    FloatingBottomBar(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(
                                start = 28.dp,
                                end = 28.dp,
                                bottom = WindowInsets.navigationBars.asPaddingValues()
                                    .calculateBottomPadding().let { if (it != 0.dp) 8.dp + it else 28.dp },
                            ),
                        selectedIndex = mainPagerState.selectedPage,
                        onSelected = activateTab,
                        backdrop = bar.floatingBackdrop,
                        tabsCount = Page.entries.size,
                        isBlurEnabled = blurBars && glassEffect,
                        themeMode = themeMode,
                    ) { tabActivate ->
                        Page.entries.forEachIndexed { index, page ->
                            FloatingBottomBarItem(
                                selected = mainPagerState.selectedPage == index,
                                onClick = { tabActivate(index) },
                                modifier = Modifier.defaultMinSize(minWidth = 76.dp),
                            ) {
                                Icon(
                                    imageVector = page.filledIcon,
                                    contentDescription = page.label,
                                )
                                Text(
                                    text = page.label,
                                    style = MiuixTheme.textStyles.footnote2,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Visible,
                                )
                            }
                        }
                    }
                }
            },
        ) { page, bottomBarPadding ->
            val railStartPx = if (useRail) {
                val railInsets = railContentStart { railState?.progress ?: 0f }
                val density = LocalDensity.current
                val direction = LocalLayoutDirection.current
                if (direction == LayoutDirection.Rtl) {
                    railInsets.getRight(density, direction)
                } else {
                    railInsets.getLeft(density, direction)
                }
            } else {
                0
            }
            val pagePadding = if (railStartPx > 0) {
                PaddingValues(
                    start = with(LocalDensity.current) { railStartPx.toDp() },
                    top = innerPadding.calculateTopPadding(),
                    bottom = bottomBarPadding,
                )
            } else {
                PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    bottom = bottomBarPadding,
                )
            }
            when (Page.entries.getOrNull(page)) {
                Page.Device -> DeviceInfoPage(
                    innerPadding = pagePadding,
                    scrollBehavior = pageScrollBehaviors[Page.Device.ordinal],
                    isDark = isDark,
                    updateInfo = updateInfo,
                    ignoredVersion = ignoredVersion,
                    onUpdateClick = onUpdateClick,
                    updateStatus = updateStatus,
                    onOpenDtbo = onOpenDtbo,
                    isCheckingUpdate = isCheckingUpdate,
                    onRefreshUpdate = onRefreshUpdate,
                    rootRecheckResult = rootRecheckResult,
                    onRecheckRoot = onRecheckRoot,
                    onShowAbout = onShowAbout,
                )
                Page.Screen -> ScreenPage(
                    innerPadding = pagePadding,
                    scrollBehavior = pageScrollBehaviors[Page.Screen.ordinal],
                )
                Page.Battery -> BatteryPage(
                    innerPadding = pagePadding,
                    scrollBehavior = pageScrollBehaviors[Page.Battery.ordinal],
                    onOpenThermalWall = onOpenChargeThermalWall,
                    onOpenThermalCurve = onOpenChargeThermalCurve,
                    onOpenFullSpeed = onOpenChargeFullSpeed,
                    onOpenChargeParams = onOpenChargeParams,
                )
                Page.LiveOc -> LiveOcPage(
                    innerPadding = pagePadding,
                    selectedKoId = selectedKoId,
                    onOpenKoSelector = onOpenLiveOcKoSelector,
                    scrollBehavior = pageScrollBehaviors[Page.LiveOc.ordinal],
                )
                Page.Settings -> SettingsPage(
                    innerPadding = pagePadding,
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                    blurBars = blurBars,
                    onBlurBarsChange = onBlurBarsChange,
                    floatingBottomBar = floatingBottomBar,
                    onFloatingBottomBarChange = onFloatingBottomBarChange,
                    glassEffect = glassEffect,
                    onGlassEffectChange = onGlassEffectChange,
                    predictiveBackEnabled = predictiveBackEnabled,
                    onPredictiveBackChange = onPredictiveBackChange,
                    updateChannel = updateChannel,
                    onUpdateChannelChange = onUpdateChannelChange,
                    onShowAbout = onShowAbout,
                    scrollBehavior = pageScrollBehaviors[Page.Settings.ordinal],
                )
                null -> Unit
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
    glass: Boolean,
    dialogBackdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
    content: @Composable (PaddingValues, ScrollBehavior) -> Unit,
) {
    val bar = rememberBarStyle(blurBars)
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        popupHost = {},
        contentWindowInsets = WindowInsets.systemBars
            .union(WindowInsets.captionBar)
            .union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
        topBar = {
            if (glass && isRuntimeShaderSupported()) {
                // 玻璃二级顶栏 + 玻璃返回按钮（KSU 同款）。
                GlassTopAppBar(
                    title = title,
                    expandable = false,
                    progressiveBlur = true,
                    scrollBehavior = scrollBehavior,
                    contentModifier = Modifier.glassPageTopBarInsets(),
                    defaultWindowInsetsPadding = false,
                    backdrop = bar.blurBackdrop,
                    navigationIcon = {
                        GlassIconButton(onClick = onBack) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                contentDescription = "返回",
                            )
                        }
                    },
                )
            } else {
                SmallTopAppBar(
                    title = title,
                    color = bar.color,
                    modifier = bar.blurModifier,
                    scrollBehavior = scrollBehavior,
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                contentDescription = "返回",
                            )
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MiuixTheme.colorScheme.surface)
                // KSU SettingsMiuix 同构：二级页内容挂唯一录制点供玻璃顶栏采样，
                // 与根层 dialogBackdrop 分离，避免嵌套录制。
                // 与非玻璃分支 bar.blurModifier 同源：只看 blurBars + RuntimeShader，
                // 避免 blurBars=true、glass=false 时顶栏模糊无采样源。
                .then(if (blurBars && isRuntimeShaderSupported()) Modifier.layerBackdrop(bar.blurBackdrop) else Modifier),
        ) {
            content(innerPadding, scrollBehavior)
        }
    }
}
