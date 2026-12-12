package top.yukonga.miuix.demo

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
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.demo.device.DeviceInfo

@Composable
fun DeviceInfoPage(innerPadding: PaddingValues, isDark: Boolean) {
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
                rootGranted = if (loading && info == null) null else (info?.rootGranted == true),
                appVersion = BuildConfig.VERSION_NAME,
                isDark = isDark,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        info?.let { data ->
            for ((groupTitle, entries) in data.toGroups()) {
                item(key = "title_$groupTitle") {
                    SmallTitle(text = groupTitle)
                }
                item(key = "card_$groupTitle") {
                    Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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
@Composable
fun SettingsPage(
    innerPadding: PaddingValues,
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    blurBars: Boolean,
    onBlurBarsChange: (Boolean) -> Unit,
    predictiveBackEnabled: Boolean,
    onPredictiveBackChange: (Boolean) -> Unit,
    onShowAbout: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item {
            SmallTitle(text = "外观")
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                OverlayDropdownPreference(
                    renderInRootScaffold = false,
                    title = "主题",
                    items = AppThemeMode.labels,
                    selectedIndex = themeMode.ordinal,
                    onSelectedIndexChange = { index ->
                        AppThemeMode.entries.getOrNull(index)?.let(onThemeModeChange)
                    },
                )
                SwitchPreference(
                    title = "顶栏和底栏模糊",
                    summary = "毛玻璃效果，内容从栏下透出",
                    checked = blurBars,
                    onCheckedChange = onBlurBarsChange,
                )
            }
        }
        item {
            SmallTitle(text = "交互")
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                SwitchPreference(
                    title = "预测性返回手势",
                    summary = "返回时跟手预览，可中途取消",
                    checked = predictiveBackEnabled,
                    onCheckedChange = onPredictiveBackChange,
                )
            }
        }
        item {
            SmallTitle(text = "其他")
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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
    const val REPO_URL = "https://github.com/Firef1yfly/miuix-sample"

    /** Open-source libraries this app is built on. */
    val libraries: List<Pair<String, String>> = listOf(
        "Miuix" to "Apache-2.0 · HyperOS 风格 Compose UI 组件库",
        "Jetpack Compose" to "Apache-2.0 · 声明式 UI 工具包",
        "AndroidX (Core / Activity / Lifecycle)" to "Apache-2.0 · 官方基础库",
        "Kotlin & Kotlin Coroutines" to "Apache-2.0 · 语言与协程",
    )
}

@Composable
fun AboutPage(innerPadding: PaddingValues) {
    val context = LocalContext.current
    fun open(url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item {
            SmallTitle(text = "应用")
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(title = "名称", summary = "Miuix Demo")
                BasicComponent(title = "版本", summary = BuildConfig.VERSION_NAME)
            }
        }
        item {
            SmallTitle(text = "作者")
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                ArrowPreference(
                    title = "GitHub",
                    summary = "@${AboutInfo.GITHUB_USER}",
                    onClick = { open(AboutInfo.GITHUB_URL) },
                )
                ArrowPreference(
                    title = "示例工程源码",
                    summary = "github.com/${AboutInfo.GITHUB_USER}/miuix-sample",
                    onClick = { open(AboutInfo.REPO_URL) },
                )
            }
        }
        item {
            SmallTitle(text = "开源库")
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                AboutInfo.libraries.forEach { (name, license) ->
                    BasicComponent(title = name, summary = license)
                }
            }
        }
        item {
            Box(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                SmallTitle(text = "本示例以 Apache-2.0 许可开源")
            }
        }
    }
}
