package com.firefly.opendtbo.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** 提示级别：Notice 用于更新/说明，Error 用于权限或错误状态。 */
enum class WarningLevel { Error, Notice }

/**
 * KSU 同构警示卡：动态取色优先，静态模式用明暗双套色；
 * [onClick] 非空时整卡可点击，带 Sink 按压反馈。
 */
@Composable
fun WarningCard(
    message: String,
    modifier: Modifier = Modifier,
    level: WarningLevel = WarningLevel.Error,
    onClick: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val container: Color
    val content: Color
    if (MiuixTheme.isDynamicColor) {
        container = when (level) {
            WarningLevel.Error -> colors.errorContainer
            WarningLevel.Notice -> colors.tertiaryContainer
        }
        content = when (level) {
            WarningLevel.Error -> colors.onErrorContainer
            WarningLevel.Notice -> colors.onTertiaryContainer
        }
    } else {
        container = when (level) {
            WarningLevel.Error -> if (dark) Color(0xFF310808) else Color(0xFFF8E2E2)
            WarningLevel.Notice -> if (dark) Color(0xFF3E2F1B) else Color(0xFFFFF0DB)
        }
        content = when (level) {
            WarningLevel.Error -> Color(0xFFF72727)
            WarningLevel.Notice -> Color(0xFFF5A623)
        }
    }
    Card(
        modifier = modifier,
        onClick = onClick,
        colors = CardDefaults.defaultColors(color = container, contentColor = content),
        showIndication = onClick != null,
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                fontSize = 14.sp,
                color = content,
                modifier = if (action != null) Modifier.weight(1f) else Modifier,
            )
            if (action != null) {
                Spacer(Modifier.width(8.dp))
                action()
            }
        }
    }
}
