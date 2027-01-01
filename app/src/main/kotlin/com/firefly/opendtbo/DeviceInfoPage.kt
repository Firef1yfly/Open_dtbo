package com.firefly.opendtbo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.firefly.opendtbo.ui.component.GlassTextCard
import com.firefly.opendtbo.ui.component.WarningCard
import com.firefly.opendtbo.ui.component.WarningLevel
import com.firefly.opendtbo.ui.theme.pageScrollModifier
import com.firefly.opendtbo.ui.theme.rememberTopBarOverlap
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import com.firefly.opendtbo.ui.theme.LocalDialogBackdrop
import com.firefly.opendtbo.ui.theme.overScrollTopAppBar
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.BookCourseSchedule
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Fingerprint
import top.yukonga.miuix.kmp.icon.symbol.PhoneBackupRestore
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.SecurityCheck
import top.yukonga.miuix.kmp.icon.symbol.Tags
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.focus.focusRestorer
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun DeviceInfoPage(
    innerPadding: PaddingValues,
    isDark: Boolean,
    updateInfo: UpdateChecker.UpdateInfo?,
    ignoredVersion: String?,
    onUpdateClick: (UpdateChecker.UpdateInfo) -> Unit,
    updateStatus: String,
    onOpenDtbo: () -> Unit,
    scrollBehavior: ScrollBehavior? = null,
    isCheckingUpdate: Boolean = false,
    onRefreshUpdate: (() -> Unit)? = null,
    rootRecheckResult: String? = null,
    onRecheckRoot: (() -> Unit)? = null,
    onShowAbout: (() -> Unit)? = null,
) {
    var info by remember { mutableStateOf(AppState.deviceInfo) }
    var loading by remember { mutableStateOf(AppState.deviceInfo == null) }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        info = AppState.ensureDeviceInfo(BuildConfig.VERSION_NAME)
        loading = false
    }

    val hasUpdate = updateInfo != null && updateInfo.version != ignoredVersion
    val listModifier = if (scrollBehavior != null) {
        Modifier.focusRestorer()
            .scrollEndHaptic()
            .overScrollTopAppBar(scrollBehavior)
            .nestedScroll(scrollBehavior.nestedScrollConnection)
    } else {
        Modifier
    }
    val refreshTexts = listOf("下拉检查更新", "松手开始检查", "正在检查更新…", "检查完成")
    val pageContent: @Composable () -> Unit = {
        LazyColumn(
            modifier = listModifier.fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding(),
                bottom = innerPadding.calculateBottomPadding(),
            ),
            overscrollEffect = null,
        ) {
        item(key = "root_status_card") {
            RootStatusCard(
                accessLevel = if (loading && AppState.deviceInfo == null) null else AppState.accessLevel,
                appVersion = BuildConfig.VERSION_NAME,
                updateStatus = updateStatus,
                onManageDtbo = onOpenDtbo,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        item(key = "access_warning") {
            AnimatedVisibility(
                visible = AppState.accessLevel != AccessLevel.FULL,
                enter = fadeIn() + expandVertically(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    WarningCard(
                        message = if (AppState.accessLevel == AccessLevel.TEMP_OC) {
                            "临时 Root 模式：仅可使用「临时屏幕超频」，分区修改与刷入已禁用"
                        } else {
                            "只读预览模式：修改、刷入与备份操作已禁用"
                        },
                        level = WarningLevel.Error,
                        action = if (onRecheckRoot != null) {
                            {
                                TextButton(
                                    text = "检测",
                                    onClick = onRecheckRoot,
                                    colors = ButtonDefaults.textButtonColors(
                                        color = MiuixTheme.colorScheme.surfaceContainer,
                                        disabledColor = MiuixTheme.colorScheme.surfaceContainer,
                                        textColor = MiuixTheme.colorScheme.onErrorContainer,
                                        disabledTextColor = MiuixTheme.colorScheme.onErrorContainer,
                                    ),
                                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        } else null,
                    )
                    if (rootRecheckResult != null) {
                        WarningCard(
                            message = rootRecheckResult,
                            level = WarningLevel.Notice,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }
        item(key = "update_banner") {
            AnimatedVisibility(
                visible = hasUpdate,
                enter = fadeIn() + expandVertically(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                if (updateInfo != null) {
                    WarningCard(
                        message = "检测到新版本（${updateInfo.version}），点击更新",
                        level = WarningLevel.Notice,
                        onClick = { onUpdateClick(updateInfo) },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
        info?.let { data ->
            item(key = "info_card") {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassTextCard {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            InfoText(
                                icon = MiuixIcons.Symbol.Processor.toImageVector(SymbolWeights.Medium),
                                title = "内核版本",
                                content = data.kernelVersion,
                                bottomPadding = 0.dp,
                            )
                            InfoText(
                                icon = MiuixIcons.Symbol.PhoneBackupRestore.toImageVector(SymbolWeights.Medium),
                                title = "设备型号",
                                content = data.deviceCodename,
                                bottomPadding = 0.dp,
                            )
                            InfoText(
                                icon = MiuixIcons.Symbol.Fingerprint.toImageVector(SymbolWeights.Regular),
                                title = "系统指纹",
                                content = data.fingerprint,
                                bottomPadding = 0.dp,
                            )
                        }
                    }
                    GlassTextCard {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            InfoText(
                                icon = MiuixIcons.Symbol.SecurityCheck.toImageVector(SymbolWeights.Medium),
                                title = "SELinux 状态",
                                content = data.selinuxStatus,
                                bottomPadding = 0.dp,
                            )
                            InfoText(
                                icon = MiuixIcons.Symbol.Filter.toImageVector(SymbolWeights.Medium),
                                title = "DTBO 可读写性",
                                content = data.dtboWritable,
                                bottomPadding = 0.dp,
                            )
                            InfoText(
                                icon = MiuixIcons.Symbol.Tags.toImageVector(SymbolWeights.Medium),
                                title = "活跃面板",
                                content = data.activePanel,
                                bottomPadding = 0.dp,
                            )
                        }
                    }
                }
            }
        }
        if (onShowAbout != null) {
            item(key = "support_links") {
                SupportLinks(
                    onShowAbout = onShowAbout,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
    }
    if (onRefreshUpdate != null) {
        PullToRefresh(
            isRefreshing = isCheckingUpdate,
            onRefresh = onRefreshUpdate,
            refreshTexts = refreshTexts,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(top = innerPadding.calculateTopPadding()),
            content = { pageContent() },
        )
    } else {
        pageContent()
    }
}

@Composable
private fun InfoText(
    icon: ImageVector,
    title: String,
    content: String,
    bottomPadding: androidx.compose.ui.unit.Dp = 24.dp,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = bottomPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            modifier = Modifier.padding(end = 12.dp).size(24.dp),
            tint = colors.onSurface,
        )
        Column {
            Text(
                text = title,
                fontSize = MiuixTheme.textStyles.headline1.fontSize,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
            )
            Text(
                text = content,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun SupportLinks(
    onShowAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 与首页上方两组信息卡统一玻璃材质，避免底部这组呈灰且不接入玻璃。
    GlassTextCard(modifier = modifier) {
        ArrowPreference(
            title = "支持开发",
            summary = "Open DTBO 将保持免费开源，向开发者捐赠以表示支持",
            startAction = {
                Icon(
                    imageVector = MiuixIcons.Symbol.Favorites.toImageVector(SymbolWeights.Medium),
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = MiuixTheme.colorScheme.onBackground,
                )
            },
            onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://afdian.com/a/Fireflyem"),
                        ),
                    )
                }
            },
        )
        ArrowPreference(
            title = "问题反馈",
            summary = "在 GitHub 上反馈问题或贡献代码",
            startAction = {
                Icon(
                    imageVector = MiuixIcons.Symbol.Notes.toImageVector(SymbolWeights.Medium),
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = MiuixTheme.colorScheme.onBackground,
                )
            },
            onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("${AboutInfo.REPO_URL}/issues"),
                        ),
                    )
                }
            },
        )
        ArrowPreference(
            title = "了解 Open DTBO",
            summary = "开源许可与依赖说明",
            startAction = {
                Icon(
                    imageVector = MiuixIcons.Symbol.BookCourseSchedule.toImageVector(SymbolWeights.Medium),
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = MiuixTheme.colorScheme.onBackground,
                )
            },
            onClick = onShowAbout,
        )
    }
}

@Composable
fun SettingsPage(
    innerPadding: PaddingValues,
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    blurBars: Boolean,
    onBlurBarsChange: (Boolean) -> Unit,
    floatingBottomBar: Boolean,
    onFloatingBottomBarChange: (Boolean) -> Unit,
    glassEffect: Boolean,
    onGlassEffectChange: (Boolean) -> Unit,
    predictiveBackEnabled: Boolean,
    onPredictiveBackChange: (Boolean) -> Unit,
    updateChannel: AppSettings.UpdateChannel,
    onUpdateChannelChange: (AppSettings.UpdateChannel) -> Unit,
    onShowAbout: () -> Unit,
    scrollBehavior: ScrollBehavior? = null,
) {
    val listModifier = pageScrollModifier(scrollBehavior)
    val dropdownBackdrop = LocalDialogBackdrop.current
    val useGlassDropdown = LocalBlurEnabled.current && isRuntimeShaderSupported() && dropdownBackdrop != null
    LazyColumn(
        modifier = listModifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (useGlassDropdown) {
                    GlassDropdownPreference(
                        backdrop = dropdownBackdrop,
                        title = "主题",
                        summary = "跟随系统明暗或手动指定浅色 / 深色",
                        items = AppThemeMode.labels,
                        selectedIndex = themeMode.ordinal,
                        onSelectedIndexChange = { index ->
                            AppThemeMode.entries.getOrNull(index)?.let(onThemeModeChange)
                        },
                    )
                } else {
                    OverlayDropdownPreference(
                        renderInRootScaffold = false,
                        title = "主题",
                        summary = "跟随系统明暗或手动指定浅色 / 深色",
                        items = AppThemeMode.labels,
                        selectedIndex = themeMode.ordinal,
                        onSelectedIndexChange = { index ->
                            AppThemeMode.entries.getOrNull(index)?.let(onThemeModeChange)
                        },
                    )
                }
                SwitchPreference(
                    title = "模糊",
                    summary = "顶栏与底栏的实时毛玻璃，是液态玻璃效果的前提",
                    checked = blurBars,
                    onCheckedChange = onBlurBarsChange,
                )
                if (blurBars) {
                    SwitchPreference(
                        title = "液态玻璃",
                        summary = "在模糊之上叠加折射、边缘高光与玻璃弹窗",
                        checked = glassEffect,
                        onCheckedChange = onGlassEffectChange,
                    )
                }
                SwitchPreference(
                    title = "悬浮底栏",
                    summary = "底部改为悬浮胶囊形态，支持拖拽换页",
                    checked = floatingBottomBar,
                    onCheckedChange = onFloatingBottomBarChange,
                )
                SwitchPreference(
                    title = "预测性返回手势",
                    summary = "系统返回时预览上一页，跟随手指滑动",
                    checked = predictiveBackEnabled,
                    onCheckedChange = onPredictiveBackChange,
                )
            }
        }
        item {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (useGlassDropdown) {
                    GlassDropdownPreference(
                        backdrop = dropdownBackdrop,
                        title = "版本更新渠道",
                        summary = "稳定版仅推送正式版；开发版额外接收开发版更新",
                        items = AppSettings.UpdateChannel.entries.map { it.label },
                        selectedIndex = updateChannel.ordinal,
                        onSelectedIndexChange = { index ->
                            AppSettings.UpdateChannel.entries.getOrNull(index)
                                ?.let(onUpdateChannelChange)
                        },
                    )
                } else {
                    OverlayDropdownPreference(
                        renderInRootScaffold = false,
                        title = "版本更新渠道",
                        summary = "稳定版仅推送正式版；开发版额外接收开发版更新",
                        items = AppSettings.UpdateChannel.entries.map { it.label },
                        selectedIndex = updateChannel.ordinal,
                        onSelectedIndexChange = { index ->
                            AppSettings.UpdateChannel.entries.getOrNull(index)
                                ?.let(onUpdateChannelChange)
                        },
                    )
                }
            }
        }
        item {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                ArrowPreference(
                    title = "关于",
                    summary = "GitHub @${AboutInfo.GITHUB_USER} · 开源许可",
                    onClick = onShowAbout,
                )
            }
        }
    }
}

/** Static metadata shown on the About page. */
object AboutInfo {
    const val GITHUB_USER = "Firef1yfly"
    const val GITHUB_URL = "https://github.com/Firef1yfly"
    const val REPO_URL = "https://github.com/Firef1yfly/Open_dtbo"
    const val SUPPORT_URL = "https://afdian.com/a/Fireflyem"

    /** Open-source libraries this app is built on（版本对齐 gradle/libs.versions.toml）。 */
    val libraries: List<Triple<String, String, String>> = listOf(
        Triple("Miuix UI", "Apache-2.0", "HyperOS 风格 Compose 组件库（0.9.5-rc08），提供主题、卡片与导航栏等界面基件"),
        Triple("miuix-blur", "Apache-2.0", "基于 RuntimeShader 的 backdrop 模糊与折射管线，驱动顶栏/底栏/弹窗的毛玻璃"),
        Triple("miuix-glass", "Apache-2.0", "液态玻璃组件集：玻璃顶栏、玻璃弹窗与玻璃下拉弹层"),
        Triple("miuix-nav", "Apache-2.0", "连续栈导航与预测性返回转场"),
        Triple("miuix-material", "Apache-2.0", "玻璃材质、边缘高光描边与 RuntimeShader 支持"),
        Triple("miuix-icons-symbol", "Apache-2.0", "可变字重 Symbol 图标库"),
        Triple("Jetpack Compose", "Apache-2.0", "声明式 UI 工具包（BOM 2026.12.00）"),
        Triple("AndroidX Core / Activity / Lifecycle", "Apache-2.0", "官方基础库：窗口 Insets、预测性返回与生命周期"),
        Triple("Kotlin", "Apache-2.0", "语言运行时（2.5.0）"),
        Triple("kotlinx.serialization", "Apache-2.0", "Kotlin 官方序列化，支撑导航路由的进程级恢复"),
        Triple("Android Gradle Plugin", "Apache-2.0", "应用构建工具链（9.4.1）"),
    )
}
