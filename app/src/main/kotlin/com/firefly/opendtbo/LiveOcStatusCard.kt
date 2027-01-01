package com.firefly.opendtbo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import com.firefly.opendtbo.device.LiveOcCatalog

/** 等待提示在检测超过该时长后显示，避免短暂网络请求造成闪烁。 */
internal const val LIVE_OC_SLOW_CHECK_MILLIS = 2500L

/** 临时屏幕超频页面运行态。 */
internal enum class OcState {
    Loading,
    Unsupported,
    Ready,
    Active,
    Error,
}

/** 状态卡三态：检测中 / 受支持 / 不支持。 */
enum class LiveOcSupportState {
    Checking,
    Supported,
    Unsupported,
}

/**
 * 临时屏幕超频的状态卡，与首页 [RootStatusCard] 同构、对齐 KernelSU HomeMiuix.StatusCard：
 * 受支持 = 首页同款浅绿与绿色水印；不支持 = 首页同款浅红与红色水印；
 * 检测中 = 中性底 + 原生进度指示。110dp 单枚 KSU 同款 Material Rounded 描边图标水印溢出右下角，
 * 22sp 主标题 + 15sp 摘要。
 */
@Composable
fun LiveOcStatusCard(
    state: LiveOcSupportState,
    summary: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val dynamic = MiuixTheme.isDynamicColor

    val container: Color
    val titleColor: Color
    val accent: Color
    val title: String
    val watermark = when (state) {
        LiveOcSupportState.Supported -> Icons.Rounded.CheckCircleOutline
        LiveOcSupportState.Unsupported -> Icons.Rounded.ErrorOutline
        LiveOcSupportState.Checking -> Icons.Rounded.Refresh
    }

    when (state) {
        LiveOcSupportState.Supported -> {
            container = when {
                dynamic -> colors.secondaryContainerVariant
                dark -> Color(0xFF1A3825)
                else -> Color(0xFFDFFAE4)
            }
            titleColor = if (dynamic) colors.onSecondaryContainerVariant else colors.onSurfaceContainer
            accent = if (dynamic) colors.primary.copy(alpha = 0.8f) else Color(0xFF36D167)
            title = "受支持"
        }

        LiveOcSupportState.Unsupported -> {
            container = if (dynamic) {
                colors.errorContainer
            } else if (dark) {
                Color(0xFF310808)
            } else {
                Color(0xFFF8E2E2)
            }
            titleColor = if (dynamic) colors.onErrorContainer else colors.onSurface
            accent = if (dynamic) colors.error else Color(0xFFF72727)
            title = "不支持"
        }

        LiveOcSupportState.Checking -> {
            container = colors.surfaceVariant
            titleColor = colors.onSurfaceVariantSummary
            accent = colors.onSurfaceVariantSummary
            title = "检测中…"
        }
    }
    val subtitleColor = if (state == LiveOcSupportState.Checking) colors.onSurfaceVariantSummary else titleColor
    val watermarkVector: ImageVector = watermark

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.defaultColors(color = container, contentColor = titleColor),
            onClick = onClick,
            showIndication = onClick != null,
            pressFeedbackType = PressFeedbackType.Tilt,
        ) {
            Box {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset(27.dp, 31.dp),
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    Icon(
                        imageVector = watermarkVector,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(110.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp, 14.dp),
                    contentAlignment = Alignment.TopStart,
                ) {
                    Column {
                        Text(
                            text = title,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = titleColor,
                        )
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = summary,
                            fontSize = 15.sp,
                            color = subtitleColor,
                        )
                        if (state == LiveOcSupportState.Checking) {
                            InfiniteProgressIndicator(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 将当前页面状态映射为三色状态卡显示所需的数据。 */
internal fun LiveOcSupportState(
    state: OcState,
    match: LiveOcCatalog.Match?,
    selectedEntry: LiveOcCatalog.Entry? = null,
): Pair<LiveOcSupportState, String> = when (state) {
    OcState.Loading -> LiveOcSupportState.Checking to "正在连接适配仓库，请耐心等待…"
    OcState.Ready, OcState.Active -> LiveOcSupportState.Supported to
        (selectedEntry?.name ?: match?.entry?.name ?: "当前设备已匹配适配模块")
    OcState.Unsupported, OcState.Error -> LiveOcSupportState.Unsupported to
        (match?.reason ?: "当前设备暂无适配")
}
