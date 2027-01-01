package com.firefly.opendtbo

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext

/**
 * 屏幕页：直接展开刷新率管理内容（原二级菜单已放出来作为一级页）。
 *
 * 进入时同步采集设备信息，便于在无法识别调参面板时给出具体原因；
 * 真正的编辑与刷写流程仍由 [RefreshRatePage] 承载。
 */
@Composable
fun ScreenPage(
    innerPadding: PaddingValues,
    scrollBehavior: top.yukonga.miuix.kmp.basic.ScrollBehavior? = null,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        AppState.readDtbo(context)
        AppState.ensureDeviceInfo(BuildConfig.VERSION_NAME)
        AppState.ensureScreenMetrics(context)
    }
    RefreshRatePage(innerPadding = innerPadding, scrollBehavior = scrollBehavior)
}
