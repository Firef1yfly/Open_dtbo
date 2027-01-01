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
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RocketLaunch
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

/**
 * 首页状态卡，严格对齐 KernelSU HomeMiuix.StatusCard：
 * 动态取色走 secondaryContainerVariant / primary；静态浅色 0xFFDFFAE4、深色 0xFF1A3825，
 * 水印 0xFF36D167，单枚 110dp 的 KSU 同款 Material Rounded 描边图标贴右下外移、被卡片圆角裁切。
 * 主标题 22sp SemiBold，版本行 15sp，不附加自定义徽章。
 *
 * @param accessLevel 当前访问级别；null = 仍在检测。
 * @param appVersion 副标题里显示的软件版本。
 * @param updateStatus 软件版本下方的小字，显示检查更新结果。
 * @param onManageDtbo 非空时整卡可点击进入 DTBO 分区管理。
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
    val accent: Color
    val title: String
    val watermark = when (accessLevel) {
        AccessLevel.FULL -> Icons.Rounded.CheckCircleOutline
        AccessLevel.TEMP_OC -> Icons.Rounded.RocketLaunch
        AccessLevel.READ_ONLY -> Icons.Rounded.ErrorOutline
        null -> Icons.Rounded.Refresh
    }

    when (accessLevel) {
        AccessLevel.FULL, AccessLevel.TEMP_OC -> {
            container = when {
                dynamic -> colors.secondaryContainerVariant
                dark -> Color(0xFF1A3825)
                else -> Color(0xFFDFFAE4)
            }
            titleColor = if (dynamic) colors.onSecondaryContainerVariant else colors.onSurfaceContainer
            accent = if (dynamic) colors.primary.copy(alpha = 0.8f) else Color(0xFF36D167)
            title = if (accessLevel == AccessLevel.FULL) "工作中[完整模式]" else "工作中[临时超频]"
        }

        AccessLevel.READ_ONLY -> {
            container = if (dynamic) {
                colors.errorContainer
            } else if (dark) {
                Color(0xFF310808)
            } else {
                Color(0xFFF8E2E2)
            }
            titleColor = if (dynamic) colors.onErrorContainer else colors.onSurface
            accent = if (dynamic) colors.error else Color(0xFFF72727)
            title = "工作中[只读预览]"
        }

        null -> {
            container = colors.surfaceVariant
            titleColor = colors.onSurfaceVariantSummary
            accent = colors.onSurfaceVariantSummary
            title = "检测中[模式]"
        }
    }
    val subtitleColor = if (accessLevel == AccessLevel.READ_ONLY) colors.onSurfaceVariantSummary else titleColor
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
            onClick = onManageDtbo,
            showIndication = onManageDtbo != null,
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
                            text = "软件版本 $appVersion",
                            fontSize = 15.sp,
                            color = subtitleColor,
                        )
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
    }
}
