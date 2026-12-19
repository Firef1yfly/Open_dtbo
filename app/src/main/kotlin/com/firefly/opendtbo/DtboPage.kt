package com.firefly.opendtbo

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** DTBO 分区页：分区信息、重新读取；打包与解包均折叠到二级页。 */
@Composable
fun DtboPage(
    innerPadding: PaddingValues,
    onOpenUnpack: () -> Unit,
    onOpenPack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dump = AppState.dtboDump
    val table = AppState.dtboTable

    var rereading by remember { mutableStateOf(false) }
    var rereadError by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        ),
    ) {
        item(key = "dump_title") {
            SmallTitle(text = "分区")
        }
        item(key = "dump_card") {
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (dump != null) {
                    BasicComponent(title = "来源分区", summary = dump.node)
                    BasicComponent(title = "读取位置", summary = dump.file)
                    BasicComponent(title = "大小", summary = formatBytes(dump.sizeBytes))
                } else {
                    Text(
                        text = "本次启动尚未读取 dtbo 分区",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                ArrowPreference(
                    title = if (rereading) "正在重新读取…" else "重新读取 dtbo 分区",
                    summary = rereadError ?: "使用 Root 权限重新导出并解析当前分区",
                    onClick = {
                        if (rereading) return@ArrowPreference
                        rereading = true
                        rereadError = null
                        scope.launch {
                            AppState.readDtbo(context).fold(
                                onSuccess = { rereading = false },
                                onFailure = {
                                    rereading = false
                                    rereadError = "重新读取失败：${it.message ?: "未知错误"}"
                                },
                            )
                        }
                    },
                )
            }
        }

        if (table != null) {
            // 打包与解包信息均折叠到二级页，主页只留入口。
            item(key = "pack_title") {
                SmallTitle(text = "打包")
            }
            item(key = "pack_card") {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ArrowPreference(
                        title = "DTBO分区管理",
                        summary = "备份、打包与刷入 DTBO 分区",
                        onClick = onOpenPack,
                    )
                }
            }

            item(key = "unpack_title") {
                SmallTitle(text = "解包")
            }
            item(key = "unpack_card") {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ArrowPreference(
                        title = "查看解包结果",
                        summary = "AVB 校验、分区镜像与表项概要",
                        onClick = onOpenUnpack,
                    )
                }
            }
        }
    }
}
