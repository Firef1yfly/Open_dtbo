package top.yukonga.miuix.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

/**
 * KernelSU-style status card: one large surface whose main title carries the
 * Root state and whose subtitle carries the app version, with a soft tinted
 * background and a large low-contrast watermarked Miuix icon (check / close).
 *
 * @param rootGranted true = granted, false = denied, null = still detecting.
 * @param appVersion the app version shown as the subtitle.
 * @param isDark the effective dark state of the app theme (not the system one),
 *   so the card follows a manual light/dark override.
 */
@Composable
fun RootStatusCard(
    rootGranted: Boolean?,
    appVersion: String,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {

    val containerColor: Color
    val accentColor: Color
    val title: String
    val watermark = when (rootGranted) {
        true -> MiuixIcons.Symbol.Ok
        false -> MiuixIcons.Symbol.Close1
        null -> MiuixIcons.Symbol.Ok
    }
    val watermarkPainter = rememberSymbolPainter(watermark)

    when (rootGranted) {
        true -> {
            containerColor = if (isDark) Color(0xFF1C3A24) else Color(0xFFE7F5EA)
            accentColor = if (isDark) Color(0xFF7BD98F) else Color(0xFF1E7E34)
            title = "Root 已授权"
        }

        false -> {
            containerColor = if (isDark) Color(0xFF3D1F1F) else Color(0xFFFCE9E7)
            accentColor = if (isDark) Color(0xFFF29B94) else Color(0xFFC5221F)
            title = "Root 未授权"
        }

        null -> {
            containerColor = if (isDark) Color(0xFF2A2A2C) else Color(0xFFF1F1F3)
            accentColor = if (isDark) Color(0xFFBDBDBD) else Color(0xFF6B6B70)
            title = "Root 检测中…"
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = containerColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(124.dp),
        ) {
            Icon(
                painter = watermarkPainter,
                contentDescription = null,
                tint = accentColor.copy(alpha = 0.18f),
                modifier = Modifier
                    .size(116.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 14.dp, y = 14.dp),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.CenterStart)
                    .padding(horizontal = 22.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                )
                Text(
                    text = "软件版本 $appVersion",
                    fontSize = 14.sp,
                    color = accentColor.copy(alpha = 0.72f),
                )
            }
        }
    }
}
