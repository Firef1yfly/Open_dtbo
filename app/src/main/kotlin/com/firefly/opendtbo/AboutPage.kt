package com.firefly.opendtbo

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.BasicComponent
import com.firefly.opendtbo.ui.component.LocalPageBackdrop
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassCardDefaults
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import com.firefly.opendtbo.ui.theme.LocalGlassEffectEnabled
import com.firefly.opendtbo.effect.BgEffectBackground

/**
 * About page following the official Miuix example design:
 * - a large app icon + name + version header that fades/scales away while scrolling,
 * - a transparent top bar that turns solid and reveals the title once collapsed,
 * - the official flowing-light background behind the header (fades out on scroll),
 * - grouped [Card]s whose [ArrowPreference] rows show a trailing value label,
 * - an edge scrollbar.
 *
 * All typography and colors come from [MiuixTheme] tokens (no hardcoded sizes/colors).
 */
@OptIn(ExperimentalScrollBarApi::class)
@Composable
fun AboutPage(
    onBack: () -> Unit,
    glass: Boolean = false,
    dialogBackdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop? = null,
    isDark: Boolean = false,
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
        val blurBarsEnabled = remember { AppSettings.loadBarBlur(context) }
    val listState = rememberLazyListState()
    // 顶栏滚动行为：与 KSU 关于页一致，nestedScroll 把滚动联动给顶栏，
    // progressiveBlur 才能随滚动渐显；expandable=false 避免顶栏内部的
    // 可折叠大标题与滚动上来的内容重叠。
    val scrollBehavior = MiuixScrollBehavior()

    // 0f at the top -> 1f once the header has scrolled out. Drives the header fade/scale,
    // the top-bar color/title reveal and the flowing-light alpha, like the official page.
    val scrollProgress by remember {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            if (first > 0) {
                1f
            } else {
                val header = listState.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.key == "aboutHeader" }
                if (header != null && header.size > 0) {
                    (listState.firstVisibleItemScrollOffset.toFloat() / header.size).coerceIn(0f, 1f)
                } else {
                    0f
                }
            }
        }
    }
    // The top bar scrim fades in smoothly as the header collapses, instead of
    // snapping on at a single threshold. It also frosts (blurs) the content
    // scrolling underneath it, using the official Miuix blur APIs.
    val showBar by remember { derivedStateOf { scrollProgress >= 0.45f } }
    val barAlpha by animateFloatAsState(
        targetValue = if (showBar) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "aboutBarAlpha",
    )
    val backdrop = rememberLayerBackdrop()
    // KSU 同款：顶栏模糊采样独立 backdrop（blur 关闭时不采样，直接 null 走无模糊）。
    // 注意 backdrop 只能挂一个录制点（bgModifier），否则嵌套 beginRecording 崩溃。
    val barBlurBackdrop = if (glass && blurBarsEnabled) {
        rememberLayerBackdrop(backgroundColor = MiuixTheme.colorScheme.surface)
    } else {
        null
    }
    val density = LocalDensity.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    // KSU 同款 GlassCard 是半透明填充、自身不采样 backdrop；
    // 复用 LocalPageBackdrop 的条件判断，但卡片材质由 GlassCardDefaults.color() 决定。
    val useGlassCard = LocalGlassEffectEnabled.current &&
        LocalBlurEnabled.current &&
        LocalPageBackdrop.current != null

    Scaffold(
        popupHost = {},
        topBar = {
            if (glass && top.yukonga.miuix.kmp.material.isRuntimeShaderSupported()) {
                // 玻璃顶栏 + 玻璃返回按钮（KSU 同款）：
                // titleAlpha/backgroundAlpha 随 scrollProgress 渐显，与流光背景淡出联动。
                top.yukonga.miuix.kmp.glass.GlassTopAppBar(
                    title = "关于",
                    expandable = false,
                    progressiveBlur = true,
                    scrollBehavior = scrollBehavior,
                    backdrop = barBlurBackdrop,
                    titleAlpha = { ((scrollProgress - 0.35f) / 0.65f).coerceIn(0f, 1f) },
                    backgroundAlpha = { if (scrollProgress == 1f) 1f else 0f },
                    navigationIcon = {
                        top.yukonga.miuix.kmp.glass.GlassIconButton(onClick = onBack) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                contentDescription = "返回",
                            )
                        }
                    },
                )
            } else {
                // The scrim color fades in smoothly (barAlpha) instead of snapping on,
                // and the backdrop frosts the content scrolling beneath the bar. Both
                // are driven by the same animated alpha so they appear together.
                SmallTopAppBar(
                    title = "关于",
                    color = MiuixTheme.colorScheme.surface.copy(alpha = barAlpha * 0.8f),
                    modifier = Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        effects = { blur(24f * density.density * barAlpha.coerceAtLeast(0.01f)) },
                    ),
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
        // Register the scrolling content with the backdrop so the bar can blur it.
        // KSU AboutMiuix 同构：玻璃顶栏单独录制一层 backdrop，采样页面内容。
        Box(modifier = Modifier.fillMaxSize().then(
            if (barBlurBackdrop != null) Modifier.layerBackdrop(barBlurBackdrop) else Modifier,
        )) {
        // Official Miuix flowing-light background: visible behind the header at the top,
        // fading out as the user scrolls so the cards read on a plain surface.
        BgEffectBackground(
            modifier = Modifier.fillMaxSize(),
            bgModifier = Modifier.layerBackdrop(backdrop),
            dynamicBackground = true,
            isFullSize = true,
            alpha = { 1f - scrollProgress },
            isDarkThemeOverride = isDark,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    start = innerPadding.calculateLeftPadding(layoutDirection),
                    end = innerPadding.calculateRightPadding(layoutDirection),
                    bottom = innerPadding.calculateBottomPadding(),
                ),
            ) {
            // Header: icon + name + version, fading and gently scaling as it scrolls away.
            item(key = "aboutHeader") {
                AboutHeader(progressProvider = { scrollProgress })
            }

            item(key = "about_app") {
                AboutGlassCard(
                    glass = useGlassCard,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    BasicComponent(
                        title = "版本",
                        summary = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    )
                    ArrowPreference(
                        title = "支持开发",
                        summary = "Open DTBO 将保持免费开源，向开发者捐赠以表示支持",
                        startAction = {
                            Icon(
                                imageVector = MiuixIcons.Symbol.Favorites.toImageVector(),
                                contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp),
                                tint = MiuixTheme.colorScheme.onBackground,
                            )
                        },
                        onClick = { uriHandler.openUri(AboutInfo.SUPPORT_URL) },
                    )
                }
            }

            item(key = "about_author") {
                AboutGlassCard(
                    glass = useGlassCard,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    ArrowPreference(
                        title = "GitHub",
                        endActions = {
                            Text(
                                text = "@${AboutInfo.GITHUB_USER}",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            )
                        },
                        onClick = { uriHandler.openUri(AboutInfo.GITHUB_URL) },
                    )
                    ArrowPreference(
                        title = "项目源码",
                        endActions = {
                            Text(
                                text = "GitHub",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            )
                        },
                        onClick = { uriHandler.openUri(AboutInfo.REPO_URL) },
                    )
                }
            }

            item(key = "about_libraries") {
                AboutGlassCard(
                    glass = useGlassCard,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    AboutInfo.libraries.forEach { (name, license, desc) ->
                        BasicComponent(title = name, summary = "$license · $desc")
                    }
                }
            }

            item(key = "about_license") {
                AboutGlassCard(
                    glass = useGlassCard,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    ArrowPreference(
                        title = "开源许可",
                        endActions = {
                            Text(
                                text = "Apache-2.0",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            )
                        },
                        onClick = { uriHandler.openUri("https://www.apache.org/licenses/LICENSE-2.0.txt") },
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }

            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                trackPadding = innerPadding,
            )
        }
        }
    }
}

/** 关于页卡片：与首页 GlassTextCard 一致，GlassCard 自身只绘制半透明玻璃填充。 */
@Composable
private fun AboutGlassCard(
    glass: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    if (glass) {
        GlassCard(
            modifier = modifier,
            cornerRadius = GlassCardDefaults.CornerRadius,
            insideMargin = GlassCardDefaults.InsideMargin,
            content = content,
        )
    } else {
        top.yukonga.miuix.kmp.basic.Card(
            modifier = modifier,
            cornerRadius = GlassCardDefaults.CornerRadius,
            insideMargin = GlassCardDefaults.InsideMargin,
            colors = CardDefaults.defaultColors(),
            content = content,
        )
    }
}

/** Large app icon, name and version at the top of the official About page. */
@Composable
private fun AboutHeader(progressProvider: () -> Float) {
    // Fade the header out over the first part of the scroll, with a subtle scale,
    // exactly like the reference About page.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 40.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Use the exact icon the system renders on the home screen (adaptive icon,
        // shape and scaling decided by the launcher), so it matches the launcher icon.
        val context = LocalContext.current
        val appIcon = remember(context) {
            val drawable = context.packageManager.getApplicationIcon(context.packageName)
            val size = maxOf(drawable.intrinsicWidth, drawable.intrinsicHeight, 1)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bitmap.asImageBitmap()
        }
        Image(
            bitmap = appIcon,
            contentDescription = null,
            modifier = Modifier
                .size(88.dp)
                .graphicsLayer {
                    val p = ((progressProvider() - 0.35f) / 0.15f).coerceIn(0f, 1f)
                    alpha = 1f - p
                    val scale = 1f - p * 0.05f
                    scaleX = scale
                    scaleY = scale
                },
        )
        Text(
            text = "Open DTBO",
            style = MiuixTheme.textStyles.title1,
            color = MiuixTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 12.dp)
                .graphicsLayer {
                    val p = ((progressProvider() - 0.20f) / 0.15f).coerceIn(0f, 1f)
                    alpha = 1f - p
                    val scale = 1f - p * 0.05f
                    scaleX = scale
                    scaleY = scale
                },
        )
        Text(
            text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 4.dp)
                .graphicsLayer {
                    val p = ((progressProvider() - 0.05f) / 0.15f).coerceIn(0f, 1f)
                    alpha = 1f - p
                },
        )
    }
}
