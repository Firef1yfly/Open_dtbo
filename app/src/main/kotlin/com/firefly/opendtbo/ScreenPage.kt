package com.firefly.opendtbo

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference

/** 屏幕页：只负责显示相关的能力，dtbo 内容已迁至独立的「DTBO 分区」页。 */
@Composable
fun ScreenPage(
    innerPadding: PaddingValues,
    onOpenRefreshRate: () -> Unit,
) {
    // The panel string lives in the shared device info, so make sure it is
    // collected even when the user enters this tab before opening 设备信息.
    val context = LocalContext.current
    var info by remember { mutableStateOf(AppState.deviceInfo) }
    var metrics by remember { mutableStateOf(AppState.screenMetrics) }
    LaunchedEffect(Unit) {
        info = AppState.ensureDeviceInfo(BuildConfig.VERSION_NAME)
        metrics = AppState.ensureScreenMetrics(context)
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        ),
    ) {
        item(key = "panel_title") {
            SmallTitle(text = "显示")
        }
        item(key = "panel_card") {
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(
                    title = "活跃面板",
                    summary = info?.activePanel ?: "读取中…",
                )
                BasicComponent(
                    title = "当前分辨率",
                    summary = metrics?.resolution ?: "读取中…",
                )
                BasicComponent(
                    title = "当前刷新率",
                    summary = metrics?.refreshRate ?: "读取中…",
                )
                ArrowPreference(
                    title = "刷新率管理",
                    summary = "调整面板刷新率与帧率策略",
                    onClick = onOpenRefreshRate,
                )
            }
        }
    }
}
