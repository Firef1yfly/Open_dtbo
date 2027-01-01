package com.firefly.opendtbo

import com.firefly.opendtbo.ui.theme.pageScrollModifier
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import com.firefly.opendtbo.ui.theme.overScrollTopAppBar
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** DTBO 分区页：分区信息来自启动时静默读取的内存快照；打包与解包折叠到二级页。 */
@Composable
fun DtboPage(
    innerPadding: PaddingValues,
    onOpenUnpack: () -> Unit,
    onOpenPack: () -> Unit,
    scrollBehavior: ScrollBehavior? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (!AppState.dtboLoadDone) AppState.readDtbo(context)
    }
    val dump = AppState.dtboDump
    val table = AppState.dtboTable
    val loading = !AppState.dtboLoadDone

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        ),
    ) {
        item(key = "dump_title") {
            SmallTitle(text = "分区")
        }
        item(key = "dump_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                when {
                    dump != null -> {
                        BasicComponent(title = "来源分区", summary = dump.node)
                        BasicComponent(title = "读取方式", summary = "启动时静默读取，常驻运行内存")
                        BasicComponent(title = "大小", summary = formatBytes(dump.sizeBytes))
                    }
                    loading -> {
                        Text(
                            text = "正在读取 dtbo 分区…",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    else -> {
                        Text(
                            text = AppState.dtboLoadState
                                ?: (if (dump != null) "dtbo 表解析失败（分区镜像可查看解包结果）"
                                    else "本次启动未能读取 dtbo 分区"),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }

        if (table != null) {
            // 打包与解包信息均折叠到二级页，主页只留入口。
            item(key = "pack_title") {
                SmallTitle(text = "打包")
            }
            item(key = "pack_card") {
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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
