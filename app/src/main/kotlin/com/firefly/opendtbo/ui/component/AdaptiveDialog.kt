package com.firefly.opendtbo.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.firefly.opendtbo.ui.theme.LocalBlurEnabled
import com.firefly.opendtbo.ui.theme.LocalDialogBackdrop
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * 受「模糊」开关控制的统一弹窗入口：
 * - blur 开 + RuntimeShader 可用 → KSU 式 GlassDialog（backdrop 采样页面内容）
 * - 否则 → 原版 WindowDialog（不透明）
 *
 * [blur] 不传时自动取 [LocalBlurEnabled]；[backdrop] 不传时自动取
 * [LocalDialogBackdrop]（MiuixDemoApp 顶层提供），与顶/底栏采样同一内容源。
 */
@Composable
fun AdaptiveDialog(
    show: Boolean,
    title: String,
    summary: String? = null,
    onDismissRequest: () -> Unit,
    blur: Boolean = LocalBlurEnabled.current,
    backdrop: LayerBackdrop? = LocalDialogBackdrop.current,
    content: @Composable () -> Unit,
) {
    val useGlass = blur && isRuntimeShaderSupported() && backdrop != null
    if (useGlass) {
        GlassDialog(
            backdrop = backdrop!!,
            show = show,
            title = title,
            summary = summary,
            onDismissRequest = onDismissRequest,
            content = content,
        )
    } else {
        WindowDialog(
            show = show,
            title = title,
            summary = summary,
            onDismissRequest = onDismissRequest,
            content = content,
        )
    }
}

/** 供 AdaptiveDialog 之外的玻璃场景（如顶栏）复用的 backdrop 判空。 */
@Composable
fun rememberGlassBackdrop(override: LayerBackdrop?): Backdrop? = override ?: LocalDialogBackdrop.current
