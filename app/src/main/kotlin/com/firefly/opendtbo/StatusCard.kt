package com.firefly.opendtbo

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Root 状态卡，视觉对齐 KernelSU 首页的状态卡：
 * 浅绿底色、粗体主标题承载状态、灰色副标题带版本号，
 * 右下角一枚大号绿色勾/叉水印溢出卡片边缘、被圆角裁切。
 *
 * 三态配色：
 * - 已授权：浅绿底 + 深色标题 + 绿色勾水印
 * - 未授权：浅红底 + 深色标题 + 红色叉水印
 * - 检测中：中性底 + 灰色标题，无彩色水印
 *
 * 字号取自 [MiuixTheme]，容器色按 Miuix [Colors.copy] 的语义派生，
 * 深色模式换用暗底亮字，保持与系统主题一致。
 *
 * @param rootGranted true = 已授权，false = 未授权，null = 仍在检测。
 * @param appVersion 副标题里显示的软件版本。
 * @param updateStatus 软件版本下方的小字，显示检查更新状态；点击卡片触发检查。
 * @param onCheckUpdate 点击卡片时触发检查更新。
 */
@Composable
fun RootStatusCard(
    rootGranted: Boolean?,
    appVersion: String,
    updateStatus: String = "",
    onCheckUpdate: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f

    val container: Color
    val titleColor: Color
    val subtitleColor: Color
    val accent: Color
    val title: String
    val watermark = when (rootGranted) {
        false -> MiuixIcons.Symbol.Close1
        else -> MiuixIcons.Symbol.Ok
    }

    when (rootGranted) {
        true -> {
            container = if (dark) Color(0xFF1B2A1E) else Color(0xFFE4F9E5)
            titleColor = colors.onSurface
            subtitleColor = colors.onSurfaceVariantSummary
            accent = if (dark) Color(0xFF57C066) else Color(0xFF6ACE73)
            title = "Root 已授权"
        }

        false -> {
            container = if (dark) Color(0xFF2B1B1B) else Color(0xFFFBE8E6)
            titleColor = colors.onSurface
            subtitleColor = colors.onSurfaceVariantSummary
            accent = if (dark) Color(0xFFE46A62) else Color(0xFFE0574C)
            title = "Root 未授权"
        }

        null -> {
            container = colors.surfaceVariant
            titleColor = colors.onSurfaceVariantSummary
            subtitleColor = colors.onSurfaceVariantSummary
            accent = colors.onSurfaceVariantSummary
            title = "Root 检测中…"
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onCheckUpdate != null) Modifier.clickable { onCheckUpdate() } else Modifier,
            ),
        colors = CardDefaults.defaultColors(color = container, contentColor = titleColor),
        insideMargin = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp),
        ) {
            // 水印是「圆环 + 勾」，贴右下整体外移，被卡片圆角裁掉一部分——KSU 同款。
            if (rootGranted != null) {
                Box(
                    // requiredSize 才能突破父级 96dp 高度约束，否则圆环会被压成椭圆。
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
                    text = "软件版本 $appVersion",
                    style = MiuixTheme.textStyles.body2,
                    color = subtitleColor,
                )
                if (updateStatus.isNotEmpty()) {
                    Text(
                        text = updateStatus,
                        style = MiuixTheme.textStyles.footnote1,
                        color = subtitleColor,
                    )
                }
            }
        }
    }
}
