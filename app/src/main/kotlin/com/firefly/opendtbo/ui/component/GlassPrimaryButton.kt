package com.firefly.opendtbo.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import top.yukonga.miuix.kmp.basic.Text
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported

/**
 * 主操作按钮：模糊开启时走 KSU 同款玻璃主按钮，否则回退 Miuix 原生主按钮。
 */
@Composable
fun GlassPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalBlurEnabled.current && isRuntimeShaderSupported()) {
        GlassDialogButton(
            modifier = modifier,
            onClick = onClick,
            enabled = enabled,
            role = GlassDialogButtonRole.Primary,
        ) {
            Text(text)
        }
    } else {
        Button(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(text)
        }
    }
}
