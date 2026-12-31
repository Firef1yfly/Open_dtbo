package com.firefly.opendtbo

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.firefly.opendtbo.device.DeviceInfoCollector
import com.firefly.opendtbo.effect.BgEffectBackground
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Close
import top.yukonga.miuix.kmp.icon.symbol.Error
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.AdaptiveDialog

/** 欢迎流程结束后的访问级别。 */
enum class AccessLevel {
    /** 完整模式：持久化 Root，DTBO 分区修改/刷入与临时屏幕超频均可用。 */
    FULL,
    /** 临时超频模式：临时 Root，仅允许临时屏幕超频，其余写操作禁用。 */
    TEMP_OC,
    /** 只读预览模式：无可用 Root，仅查看。 */
    READ_ONLY,
}

/**
 * First-run welcome flow. A colorful flowing-light background stays behind every
 * step. Steps:
 *  0) app icon + name and a "欢迎" button,
 *  1) disclaimer + user agreement with per-text verification codes and a
 *     two-stage code entry dialog,
 *  2) startup self-check, where temporary root can enter the temporary OC mode,
 *  3) official DTBO snapshot (skipped in temporary OC mode).
 */
@Composable
fun WelcomePage(onFinished: (AccessLevel) -> Unit) {
    var step by remember { mutableStateOf(0) }

    val backdrop = rememberLayerBackdrop()
    BgEffectBackground(
        modifier = Modifier.fillMaxSize(),
        dynamicBackground = true,
        isFullSize = true,
        // Register the flowing-light layer so the self-check cards can frost it.
        bgModifier = Modifier.layerBackdrop(backdrop),
    ) {
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                fadeIn(animationSpec = tween(260)) togetherWith fadeOut(animationSpec = tween(260))
            },
            label = "welcomeStep",
        ) { current ->
            when (current) {
                0 -> WelcomeIntro(onNext = { step = 1 })
                1 -> WelcomeAgreement(
                    onPrev = { step = 0 },
                    onAgree = { step = 2 },
                )
                2 -> WelcomePlaceholder(
                    onNext = { step = 3 },
                    onTempOc = { onFinished(AccessLevel.TEMP_OC) },
                    onPreview = { onFinished(AccessLevel.READ_ONLY) },
                    backdrop = backdrop,
                )
                else -> WelcomeSnapshotPage(
                    onFinish = { onFinished(AccessLevel.FULL) },
                    onFinishWithoutSnapshot = { onFinished(AccessLevel.TEMP_OC) },
                    backdrop = backdrop,
                )
            }
        }
    }
}

/** Step 0: centered app icon + name, "欢迎" button at the bottom. */
@Composable
private fun WelcomeIntro(onNext: () -> Unit) {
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

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                bitmap = appIcon,
                contentDescription = null,
                modifier = Modifier.size(120.dp),
            )
            Text(
                text = "Open DTBO",
                style = MiuixTheme.textStyles.title1.copy(fontSize = 40.sp),
                color = MiuixTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 20.dp),
            )
        }
        Button(
            onClick = onNext,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 56.dp),
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(text = "欢迎")
        }
    }
}

/** Step 1: agreement icon, two texts with codes, and a two-stage code dialog. */
@Composable
private fun WelcomeAgreement(
    onPrev: () -> Unit,
    onAgree: () -> Unit,
) {
    var showCodeDialog by remember { mutableStateOf(false) }
    var showDoc by remember { mutableStateOf<AgreementDoc?>(null) }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Document),
                contentDescription = null,
                modifier = Modifier.size(120.dp),
                tint = MiuixTheme.colorScheme.onBackground,
            )
            Text(
                text = "协议",
                style = MiuixTheme.textStyles.title1.copy(fontSize = 40.sp),
                color = MiuixTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 20.dp),
            )
            Text(
                text = "请阅读免责声明与用户协议",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        // First row: disclaimer (left) and user agreement (right).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                text = "免责声明",
                onClick = { showDoc = AgreementDoc.DISCLAIMER },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
            Spacer(Modifier.width(12.dp))
            TextButton(
                text = "用户协议",
                onClick = { showDoc = AgreementDoc.AGREEMENT },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
        // Second row: previous page.
        TextButton(
            text = "上一页",
            onClick = onPrev,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(top = 6.dp),
        )
        // Third row: agree.
        Button(
            onClick = { showCodeDialog = true },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 32.dp),
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(text = "我已阅读并同意")
        }
    }

    // Document viewer: the disclaimer / agreement text is no longer shown inline;
    // it is only readable here after tapping the corresponding button.
    showDoc?.let { doc ->
        AdaptiveDialog(
            show = true,
            title = if (doc == AgreementDoc.DISCLAIMER) "免责声明" else "用户协议",
            onDismissRequest = { showDoc = null },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = if (doc == AgreementDoc.DISCLAIMER) WelcomeTexts.DISCLAIMER else WelcomeTexts.USER_AGREEMENT,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Text(
                    text = if (doc == AgreementDoc.DISCLAIMER) "你的验证码是fly" else "你的验证码是1225",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                )
            }
            Row(
                modifier = Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    text = "我已阅读",
                    onClick = { showDoc = null },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }

    if (showCodeDialog) {
        VerificationDialog(
            onDismiss = { showCodeDialog = false },
            onSuccess = {
                showCodeDialog = false
                onAgree()
            },
        )
    }
}

/**
 * Asks for the disclaimer code ("fly") then the agreement code ("1225").
 * Both must be correct before the caller advances.
 */
@Composable
private fun VerificationDialog(
    onDismiss: () -> Unit,
    onSuccess: () -> Unit,
) {
    var stage by remember { mutableStateOf(0) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AdaptiveDialog(
        show = true,
        title = "请输入验证码（${stage + 1}/2）",
        summary = "请依次输入免责声明与用户协议底部的验证码。" +
            if (stage == 0) "当前：免责声明底部的验证码。" else "当前：用户协议底部的验证码。",
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = input,
            onValueChange = {
                input = it
                error = null
            },
            label = "验证码",
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        if (error != null) {
            Text(
                text = error!!,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Row(
            modifier = Modifier.padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            TextButton(
                text = if (stage == 0) "下一步" else "确认",
                onClick = {
                    val expected = if (stage == 0) "fly" else "1225"
                    if (input.trim() == expected) {
                        if (stage == 0) {
                            stage = 1
                            input = ""
                            error = null
                        } else {
                            onSuccess()
                        }
                    } else {
                        error = "验证码不正确，请重新输入"
                    }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

/** Step 2: startup self-check menu; any error blocks advancing to the next page. */
@Composable
private fun WelcomePlaceholder(
    onNext: () -> Unit,
    onTempOc: () -> Unit,
    onPreview: () -> Unit,
    backdrop: LayerBackdrop,
) {
    var result by remember { mutableStateOf<SelfCheckResult?>(null) }
    LaunchedEffect(Unit) {
        result = withContext(Dispatchers.IO) { SelfCheckRunner.run() }
    }

    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current
    val cardShape = RoundedCornerShape(12.dp)
    val frosted = Modifier.drawBackdrop(
        backdrop = backdrop,
        shape = { cardShape },
        effects = { blur(24f * density.density) },
    )
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 48.dp),
        ) {
            Text(
                text = "启动自检",
                style = MiuixTheme.textStyles.title2,
                color = colors.onBackground,
            )
            Text(
                text = "请确认以下项目均正常后再进入应用",
                style = MiuixTheme.textStyles.body2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            val items = result?.items ?: emptyList()
            if (items.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth().then(frosted),
                    cornerRadius = CardDefaults.CornerRadius,
                    colors = CardDefaults.defaultColors(color = colors.surface.copy(alpha = 0.72f)),
                ) {
                    Text(
                        text = "正在检查…",
                        style = MiuixTheme.textStyles.body2,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                // Reveal cards one by one with a short stagger after the check finishes.
                var revealed by remember { mutableStateOf(0) }
                LaunchedEffect(result) {
                    revealed = 0
                    for (index in items.indices) {
                        delay(90)
                        revealed = index + 1
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items.forEachIndexed { index, item ->
                        AnimatedVisibility(
                            visible = index < revealed,
                            enter = fadeIn(animationSpec = tween(220)) +
                                slideInVertically(
                                    animationSpec = spring(
                                        dampingRatio = 0.8f,
                                        stiffness = 320f,
                                    ),
                                    initialOffsetY = { it / 2 },
                                ),
                        ) {
                            Card(
                                modifier = Modifier.fillMaxWidth().then(frosted),
                                cornerRadius = CardDefaults.CornerRadius,
                                colors = CardDefaults.defaultColors(
                                    color = colors.surface.copy(alpha = 0.72f),
                                ),
                            ) {
                                SelfCheckRow(item = item)
                            }
                        }
                    }
                }
            }
        }
        Button(
            onClick = onNext,
            enabled = result?.hasError == false,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(
                text = when {
                    result == null -> "正在检查…"
                    result?.hasError == true -> "存在错误，无法继续"
                    else -> "下一步"
                }
            )
        }
        // 临时 Root 允许进入「仅临时超频」模式；无 Root 时仅能只读预览。
        AnimatedVisibility(visible = result?.hasError == true) {
            Column(modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
                var tempOcAvailable by remember { mutableStateOf(false) }
                LaunchedEffect(result) {
                    tempOcAvailable = withContext(Dispatchers.IO) {
                        DeviceInfoCollector.isRootAvailable() &&
                            !SelfCheckRunner.isPersistentRoot()
                    }
                }
                if (tempOcAvailable) {
                    Button(
                        onClick = onTempOc,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(text = "仅使用临时屏幕超频")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(
                    text = "仅预览（只读模式）",
                    onClick = onPreview,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** One self-check row: status icon + title + detail. */
@Composable
private fun SelfCheckRow(item: SelfCheckItem) {
    val colors = MiuixTheme.colorScheme
    val (icon, iconTint) = when (item.status) {
        SelfCheckStatus.PASS -> MiuixIcons.Symbol.Ok to colors.primary
        SelfCheckStatus.WARN -> MiuixIcons.Symbol.Error to colors.onErrorContainer
        SelfCheckStatus.ERROR -> MiuixIcons.Symbol.Close to colors.error
    }
    // The status icon pops in with a spring when the row first appears.
    var iconVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { iconVisible = true }
    val iconScale by animateFloatAsState(
        targetValue = if (iconVisible) 1f else 0.4f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 380f),
        label = "selfCheckIconScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
            tint = iconTint,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurface,
            )
            Text(
                text = item.detail,
                style = MiuixTheme.textStyles.body2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private enum class AgreementDoc { DISCLAIMER, AGREEMENT }

private object WelcomeTexts {
    const val DISCLAIMER = """
        一、风险告知
        Open DTBO 面向已取得 Root 权限的 Android 设备，提供 DTBO 分区的读取、解析、修改与刷入功能。此类操作直接作用于系统底层分区，具有高风险性。

        二、潜在后果
        使用本应用可能导致设备无法开机（变砖）、系统不稳定、数据丢失、安全机制失效或失去厂商保修资格。以上后果由使用者自行承担。

        三、操作前提
        进行修改或刷入前，请务必自行备份重要数据及原始 DTBO 镜像，并确认已具备相应的恢复手段（如线刷环境、救砖工具）。请仔细阅读每次操作前的风险提示与二次确认。

        四、责任限制
        本应用按“现状”提供，作者不对因使用、误用本应用或设备故障所导致的任何直接或间接损失承担责任。
    """

    const val USER_AGREEMENT = """
        一、适用对象
        你确认对所操作的设备拥有合法所有权或已获得设备所有者的明确授权，并承诺遵守所在国家或地区的法律法规。

        二、使用规范
        你仅可将本应用用于合法目的，不得利用本应用实施任何违法违规行为，不得对应用进行反向工程、反编译、篡改或用于商业分发。

        三、知识产权
        本应用及其相关代码的知识产权归作者所有，受适用法律保护。本应用以开源方式发布，具体授权条款以项目仓库中的许可证文件为准。

        四、条款变更
        作者保留在必要时更新本应用功能及本协议条款的权利，更新后的条款将通过应用内提示或项目仓库公布。继续使用本应用即视为你已阅读并接受更新后的条款。
    """
}
