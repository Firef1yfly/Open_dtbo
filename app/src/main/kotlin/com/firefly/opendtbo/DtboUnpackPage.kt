package com.firefly.opendtbo

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.device.AvbInfo
import com.firefly.opendtbo.device.AvbParser

/** dtbo 解包结果：只展示 AVB 校验、版本、分区等核心信息。 */
@Composable
fun DtboUnpackPage(innerPadding: PaddingValues) {
    val dump = AppState.dtboDump
    val table = AppState.dtboTable

    // AVB 校验要流式算一遍分区摘要（24 MB），放进 IO 线程并缓存结果。
    val avb by produceState<AvbInfo?>(initialValue = AppState.avbInfo, key1 = dump?.file) {
        val cached = AppState.avbInfo
        if (cached != null || dump == null) {
            value = cached
            return@produceState
        }
        val parsed = withContext(Dispatchers.IO) { AvbParser.parse(java.io.File(dump.file)) }
        AppState.avbInfo = parsed
        value = parsed
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (dump == null || table == null) {
            item(key = "unpack_empty") {
                SmallTitle(text = "解包")
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        text = "本次启动尚未读取 dtbo 分区，请回到「屏幕」页重新进入以读取。",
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
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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
            if (avb!!.properties.isNotEmpty()) {
                item(key = "avb_prop_title") {
                    SmallTitle(text = "AVB 属性")
                }
                item(key = "avb_prop_card") {
                    Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        avb!!.properties.forEach { (key, value) ->
                            BasicComponent(title = key.substringAfterLast('.'), summary = value)
                        }
                    }
                }
            }
            if (avb!!.chainPartitions.isNotEmpty()) {
                item(key = "avb_chain_title") {
                    SmallTitle(text = "链式分区")
                }
                item(key = "avb_chain_card") {
                    Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        avb!!.chainPartitions.forEach { name ->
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
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(title = "文件", summary = dump.file)
                BasicComponent(title = "大小", summary = formatBytes(dump.sizeBytes))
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
