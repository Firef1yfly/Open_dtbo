package com.firefly.opendtbo.ui.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import com.firefly.opendtbo.ui.theme.LocalGlassEffectEnabled
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassCardDefaults
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 页面级玻璃 backdrop：由 MiuixDemoApp 在根层唯一 [Modifier.layerBackdrop] 处
 * provide，用于卡片/弹窗等玻璃表面采样页面内容。
 */
val LocalPageBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * 对齐 KSU / Miuix 示例工程的「玻璃文字卡片」：
 * - 开启「液态玻璃」且 RuntimeShader 可用时，使用 Miuix 原生 [GlassCard]，
 *   呈现半透明玻璃填充，与顶栏/弹窗材质语言一致；
 * - 否则回退到不透明 Miuix [Card]（颜色与圆角沿用组件 Defaults，不硬编码令牌）。
 *
 * 卡片自身不采样 backdrop（避免嵌套录制冲突），复用根层唯一 backdrop。
 */
@Composable
fun GlassTextCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = GlassCardDefaults.CornerRadius,
    insideMargin: PaddingValues = GlassCardDefaults.InsideMargin,
    colors: CardColors? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val glass = LocalGlassEffectEnabled.current &&
        LocalBlurEnabled.current &&
        LocalPageBackdrop.current != null &&
        colors == null
    if (glass) {
        GlassCard(
            modifier = modifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            pressFeedbackType = if (onClick != null) PressFeedbackType.Tilt else PressFeedbackType.None,
            showIndication = onClick != null,
            onClick = onClick,
            content = content,
        )
    } else {
        Card(
            modifier = modifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = colors ?: CardColors(
                color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.surfaceContainer,
                contentColor = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceContainer,
            ),
            onClick = onClick,
            showIndication = onClick != null,
            pressFeedbackType = if (onClick != null) PressFeedbackType.Tilt else PressFeedbackType.None,
            content = content,
        )
    }
}
