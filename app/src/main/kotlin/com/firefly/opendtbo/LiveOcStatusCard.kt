package com.firefly.opendtbo

import androidx.compose.foundation.border
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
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
 * 临时屏幕超频的状态卡，视觉与首页 Root 状态卡一致：
 * 浅绿 = 受支持、中性 = 检测中、浅红 = 不支持，右下角原生图标水印溢出卡片边缘。
 * [onClick] 非空时整卡可点击（Miuix 原生按压反馈），用于进入 KO 版本选择二级页。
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

    val container: Color
    val titleColor: Color
    val subtitleColor: Color
    val accent: Color
    val title: String
    val watermark = when (state) {
        LiveOcSupportState.Supported -> MiuixIcons.Symbol.Ok
        LiveOcSupportState.Unsupported -> MiuixIcons.Symbol.Close1
        LiveOcSupportState.Checking -> MiuixIcons.Symbol.Refresh
    }

    when (state) {
        LiveOcSupportState.Supported -> {
            container = if (dark) Color(0xFF1B2A1E) else Color(0xFFE4F9E5)
            titleColor = colors.onSurface
            subtitleColor = colors.onSurfaceVariantSummary
            accent = if (dark) Color(0xFF57C066) else Color(0xFF6ACE73)
            title = "受支持"
        }

        LiveOcSupportState.Unsupported -> {
            container = if (dark) Color(0xFF2B1B1B) else Color(0xFFFBE8E6)
            titleColor = colors.onSurface
            subtitleColor = colors.onSurfaceVariantSummary
            accent = if (dark) Color(0xFFE46A62) else Color(0xFFE0574C)
            title = "不支持"
        }

        LiveOcSupportState.Checking -> {
            container = colors.surfaceVariant
            titleColor = colors.onSurfaceVariantSummary
            subtitleColor = colors.onSurfaceVariantSummary
            accent = colors.onSurfaceVariantSummary
            title = "检测中…"
        }
    }

    val cardColors = CardDefaults.defaultColors(color = container, contentColor = titleColor)
    if (onClick != null) {
        Card(
            modifier = modifier.fillMaxWidth(),
            colors = cardColors,
            insideMargin = CardDefaults.InsideMargin,
            onClick = onClick,
        ) {
            LiveOcStatusCardContent(title, summary, titleColor, subtitleColor, accent, watermark)
            checkingProgress(state)
        }
        return
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = cardColors,
        insideMargin = CardDefaults.InsideMargin,
    ) {
        LiveOcStatusCardContent(title, summary, titleColor, subtitleColor, accent, watermark)
        checkingProgress(state)
    }
}

/** 检测中是过渡态：中性底（语义 token）上加原生进度指示，避免空白卡观感。 */
@Composable
private fun checkingProgress(state: LiveOcSupportState) {
    if (state == LiveOcSupportState.Checking) {
        InfiniteProgressIndicator(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        )
    }
}

@Composable
private fun LiveOcStatusCardContent(
    title: String,
    summary: String,
    titleColor: Color,
    subtitleColor: Color,
    accent: Color,
    watermark: VariableSymbol,
) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .requiredSize(160.dp)
                    .align(Alignment.CenterEnd)
                    .offset(x = 56.dp, y = 30.dp)
                    .border(width = 13.dp, color = accent, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = rememberSymbolPainter(watermark),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(84.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.CenterStart)
                    .padding(end = 96.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                )
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.body2,
                    color = subtitleColor,
                )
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
