package com.firefly.opendtbo

import androidx.compose.ui.graphics.Color

/**
 * 状态卡语义色令牌：Miuix 主题没有「成功 / 警示」语义角色，
 * 这里把 KSU 风格状态卡用到的浅绿（成功）与浅红（警示）色板
 * 集中定义为设计令牌，供 [RootStatusCard] 与 [LiveOcStatusCard] 复用，
 * 避免同一色值散落在多个页面。
 */
internal data class StatusTone(
    val containerLight: Color,
    val containerDark: Color,
    val accentLight: Color,
    val accentDark: Color,
) {
    /** 按当前明暗模式取容器底色。 */
    fun container(dark: Boolean): Color = if (dark) containerDark else containerLight

    /** 按当前明暗模式取强调色（水印圆环 / 图标 tint / 强调文字）。 */
    fun accent(dark: Boolean): Color = if (dark) accentDark else accentLight

    companion object {
        /** 成功态：浅绿底 + 绿色强调。 */
        val Success = StatusTone(
            containerLight = Color(0xFFE4F9E5),
            containerDark = Color(0xFF1B2A1E),
            accentLight = Color(0xFF6ACE73),
            accentDark = Color(0xFF57C066),
        )

        /** 警示态：浅红底 + 红色强调。 */
        val Warning = StatusTone(
            containerLight = Color(0xFFFBE8E6),
            containerDark = Color(0xFF2B1B1B),
            accentLight = Color(0xFFE0574C),
            accentDark = Color(0xFFE46A62),
        )
    }
}
