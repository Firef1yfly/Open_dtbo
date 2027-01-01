package com.firefly.opendtbo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.firefly.opendtbo.ui.component.StatusTag
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Rocket
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 首页状态卡，对齐 KernelSU HomeMiuix.StatusCard：
 * 动态取色优先（secondaryContainerVariant / primary），静态模式用明暗双套浅绿/浅红；
 * 右下角一枚 110dp 原生图标水印溢出卡片边缘，主标题 22sp SemiBold，
 * 版本行右侧带权限徽章。
 *
 * @param accessLevel 当前访问级别；null = 仍在检测。
 * @param appVersion 副标题里显示的软件版本。
 * @param updateStatus 软件版本下方的小字，显示检查更新结果。
 * @param onManageDtbo 非空时在卡片底部显示「点击管理 DTBO 分区」提示，点击卡片进入分区管理。
 */
@Composable
fun RootStatusCard(
    accessLevel: AccessLevel?,
    appVersion: String,
    updateStatus: String = "",
    onManageDtbo: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val dynamic = MiuixTheme.isDynamicColor

    val container: Color
    val titleColor: Color
    val subtitleColor: Color
    val accent: Color
    val title: String
    val badgeLabel: String?
    val watermark = when (accessLevel) {
        AccessLevel.FULL -> MiuixIcons.Symbol.Ok
        AccessLevel.TEMP_OC -> MiuixIcons.Symbol.Rocket
        AccessLevel.READ_ONLY -> MiuixIcons.Symbol.Close
        null -> MiuixIcons.Symbol.Refresh
    }

    when (accessLevel) {
        AccessLevel.FULL, AccessLevel.TEMP_OC -> {
            container = if (dynamic) {
                colors.secondaryContainerVariant
            } else {
                StatusTone.Success.container(dark)
            }
            titleColor = if (dynamic) colors.onSecondaryContainerVariant else colors.onSurfaceContainer
            subtitleColor = colors.onSurfaceVariantSummary
            accent = if (dynamic) {
                colors.primary.copy(alpha = 0.8f)
            } else {
                StatusTone.Success.accent(dark)
            }
            title = if (accessLevel == AccessLevel.FULL) "工作中[完整模式]" else "工作中[临时超频]"
            badgeLabel = if (accessLevel == AccessLevel.FULL) "完整" else "临时"
        }

        AccessLevel.READ_ONLY -> {
            container = if (dynamic) colors.errorContainer else StatusTone.Warning.container(dark)
            titleColor = if (dynamic) colors.onErrorContainer else colors.onSurface
            subtitleColor = if (dynamic) colors.onErrorContainer else colors.onSurfaceVariantSummary
            accent = if (dynamic) colors.error else StatusTone.Warning.accent(dark)
            title = "工作中[只读预览]"
            badgeLabel = "只读"
        }

        null -> {
            container = colors.surfaceVariant
            titleColor = colors.onSurfaceVariantSummary
            subtitleColor = colors.onSurfaceVariantSummary
            accent = colors.onSurfaceVariantSummary
            title = "检测中[模式]"
            badgeLabel = null
        }
    }

    val badgeBackground: Color
    val badgeContent: Color
    if (dynamic) {
        badgeBackground = colors.tertiaryContainer
        badgeContent = colors.onTertiaryContainer
    } else {
        badgeBackground = if (dark) Color(0xFF315D3E) else Color(0xFFB8E8C5)
        badgeContent = if (dark) Color(0xFFB8E8C5) else Color(0xFF164A29)
    }

    val watermarkVector: ImageVector = watermark.toImageVector()
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = container, contentColor = titleColor),
        onClick = onManageDtbo,
        showIndication = onManageDtbo != null,
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            // 与 KSU 一致：单枚 110dp 图标贴右下外移，被卡片圆角裁掉一部分。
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .padding(end = 96.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(text = title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = titleColor)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "软件版本 $appVersion",
                        fontSize = 15.sp,
                        color = subtitleColor,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (badgeLabel != null) {
                        Spacer(Modifier.width(8.dp))
                        StatusTag(label = badgeLabel, backgroundColor = badgeBackground, contentColor = badgeContent)
                    }
                }
                if (updateStatus.isNotEmpty()) {
                    Text(
                        text = updateStatus,
                        style = MiuixTheme.textStyles.footnote1,
                        color = subtitleColor,
                    )
                }
                if (onManageDtbo != null) {
                    Text(
                        text = "点击管理 DTBO 分区",
                        style = MiuixTheme.textStyles.footnote1,
                        color = accent,
                    )
                }
                if (accessLevel == null) {
                    InfiniteProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                }
            }
        }
    }
}
