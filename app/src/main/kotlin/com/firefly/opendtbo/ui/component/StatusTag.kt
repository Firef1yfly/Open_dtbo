package com.firefly.opendtbo.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text

/** KSU 同构徽章：跟随状态卡动态/静态语义色显示短标签。 */
@Composable
fun StatusTag(
    label: String,
    backgroundColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = TextStyle(fontSize = 9.sp, fontWeight = FontWeight(750)),
    horizontalPadding: Dp = 4.dp,
    verticalPadding: Dp = 2.dp,
) {
    Box(
        modifier = modifier.background(color = backgroundColor, shape = RoundedCornerShape(6.dp)),
    ) {
        Text(
            text = label,
            style = textStyle,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
        )
    }
}
