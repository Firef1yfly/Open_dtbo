package com.firefly.opendtbo

import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import com.firefly.opendtbo.ui.theme.pageScrollModifier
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
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** dtbo 解包结果：只展示 AVB 校验、版本、分区等核心信息。 */
@Composable
fun DtboUnpackPage(innerPadding: PaddingValues, scrollBehavior: ScrollBehavior? = null) {
    val dtboContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        if (!AppState.dtboLoadDone) AppState.readDtbo(dtboContext)
    }
    val dump = AppState.dtboDump
    val table = AppState.dtboTable
    // AVB 校验已在启动时静默读取阶段基于内存字节完成，这里只取缓存。
    val avb = AppState.avbInfo

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (dump == null) {
            item(key = "unpack_empty") {
                SmallTitle(text = "解包")
                GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        text = AppState.dtboLoadState ?: "本次启动未能读取 dtbo 分区。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            return@LazyColumn
        }

        item(key = "avb_title") {
            SmallTitle(text = "AVB 校验")
        }
        item(key = "avb_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                val info = avb
                if (info == null) {
                    BasicComponent(title = "校验状态", summary = "计算中…")
                } else {
                    BasicComponent(title = "校验状态", summary = info.statusText)
                    if (!info.present) {
                        info.error?.let { BasicComponent(title = "原因", summary = it) }
                    } else {
                        BasicComponent(title = "签名算法", summary = info.algorithmText)
                        if (info.hashAlgorithm.isNotEmpty()) {
                            BasicComponent(
                                title = "摘要算法",
                                summary = "${info.hashAlgorithm} · ${info.partitionName.ifBlank { "未命名" }}",
                            )
                        }
                        BasicComponent(title = "AVB 版本", summary = info.requiredVersion)
                        BasicComponent(title = "footer 版本", summary = info.footerVersion)
                        BasicComponent(title = "镜像大小", summary = formatBytes(info.originalImageSize))
                        BasicComponent(
                            title = "vbmeta",
                            summary = "偏移 ${info.vbmetaOffset} · ${formatBytes(info.vbmetaSize)}",
                        )
                        if (info.rollbackIndex != 0L) {
                            BasicComponent(title = "回滚索引", summary = "${info.rollbackIndex}")
                        }
                        if (info.releaseString.isNotEmpty()) {
                            BasicComponent(title = "avbtool 版本", summary = info.releaseString)
                        }
                        if (info.computedDigest.isNotEmpty()) {
                            BasicComponent(title = "计算摘要", summary = info.computedDigest)
                        }
                        if (info.storedDigest.isNotEmpty()) {
                            BasicComponent(title = "存储摘要", summary = info.storedDigest)
                        }
                    }
                }
            }
        }

        if (avb?.present == true) {
            val avbInfo = avb
            if (avbInfo.properties.isNotEmpty()) {
                item(key = "avb_prop_title") {
                    SmallTitle(text = "AVB 属性")
                }
                item(key = "avb_prop_card") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        avbInfo.properties.forEach { (key, value) ->
                            BasicComponent(title = key.substringAfterLast('.'), summary = value)
                        }
                    }
                }
            }
            if (avbInfo.chainPartitions.isNotEmpty()) {
                item(key = "avb_chain_title") {
                    SmallTitle(text = "链式分区")
                }
                item(key = "avb_chain_card") {
                    GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        avbInfo.chainPartitions.forEach { name ->
                            BasicComponent(title = name, summary = "由该镜像继续校验")
                        }
                    }
                }
            }
        }

        item(key = "table_title") {
            SmallTitle(text = "分区镜像")
        }
        item(key = "table_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(title = "来源分区", summary = dump.node)
                BasicComponent(title = "大小", summary = formatBytes(dump.sizeBytes))
                if (table == null) {
                    BasicComponent(title = "解析状态", summary = AppState.dtboLoadState ?: "无法解析 dtbo 表")
                } else {
                    BasicComponent(title = "表头 magic", summary = table.magicText)
                    BasicComponent(title = "dtbo 版本", summary = "${table.version}")
                    BasicComponent(title = "overlay 条目", summary = "${table.entryCount} 个")
                    BasicComponent(title = "解出节点", summary = "${table.nodeCount} 个")
                    table.overlays.forEach { overlay ->
                        BasicComponent(
                            title = "Overlay ${overlay.index}",
                            summary = "ID ${overlay.idText} · rev ${overlay.rev} · ${formatBytes(overlay.size.toLong())}",
                        )
                    }
                }
            }
        }
    }
}
