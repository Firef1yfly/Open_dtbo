package com.firefly.opendtbo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import com.firefly.opendtbo.ui.theme.LocalDialogBackdrop
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.device.DeviceInfo

@Composable
fun DeviceInfoPage(
    innerPadding: PaddingValues,
    isDark: Boolean,
    updateInfo: UpdateChecker.UpdateInfo?,
    ignoredVersion: String?,
    onUpdateClick: (UpdateChecker.UpdateInfo) -> Unit,
    updateStatus: String,
    onOpenDtbo: () -> Unit,
) {
    var info by remember { mutableStateOf(AppState.deviceInfo) }
    var loading by remember { mutableStateOf(AppState.deviceInfo == null) }

    LaunchedEffect(Unit) {
        info = AppState.ensureDeviceInfo(BuildConfig.VERSION_NAME)
        loading = false
    }

    // Bottom inset lives in contentPadding (not a padding modifier) so list items
    // scroll *under* the blurred navigation bar instead of stopping above it.
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        ),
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
        // New-version banner right below the green status card. Shown whenever a
        // newer release exists and the user hasn't ignored that version.
        if (updateInfo != null && updateInfo.version != ignoredVersion) {
            item(key = "update_banner") {
                UpdateBanner(info = updateInfo, onClick = { onUpdateClick(updateInfo) })
            }
        }
        info?.let { data ->
            for ((groupTitle, entries) in data.toGroups()) {
                item(key = "title_$groupTitle") {
                    SmallTitle(text = groupTitle)
                }
                item(key = "card_$groupTitle") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        entries.forEach { entry ->
                            BasicComponent(
                                title = entry.label,
                                summary = entry.value,
                            )
                        }
                    }
                }
            }
        }
    }

    if (loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { }
    }
}

/**
 * Clickable banner shown under the status card when a newer release is available.
 * Uses Miuix [ArrowPreference] so the row is natively clickable with an arrow.
 */
@Composable
private fun UpdateBanner(info: UpdateChecker.UpdateInfo, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Card(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.defaultColors(
            color = colors.errorContainer,
            contentColor = colors.onErrorContainer,
        ),
    ) {
        ArrowPreference(
            title = "检测到新版本（${info.version}）",
            summary = "点击更新",
            onClick = onClick,
            titleColor = BasicComponentDefaults.titleColor(
                color = colors.onErrorContainer,
                disabledColor = colors.onErrorContainer,
            ),
            summaryColor = BasicComponentDefaults.summaryColor(
                color = colors.onErrorContainer,
                disabledColor = colors.onErrorContainer,
            ),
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
) {
    // 玻璃下拉的采样源：模糊关闭时为 null，回退 Overlay 版。
    val dropdownBackdrop = LocalDialogBackdrop.current
    val useGlassDropdown = LocalBlurEnabled.current && isRuntimeShaderSupported() && dropdownBackdrop != null
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item {
            SmallTitle(text = "外观")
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
            SmallTitle(text = "更新")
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
            SmallTitle(text = "其他")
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
