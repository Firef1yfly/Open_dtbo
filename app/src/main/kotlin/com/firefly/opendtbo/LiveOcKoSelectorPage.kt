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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import com.firefly.opendtbo.ui.component.GlassTextCard
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.device.LiveOcCatalog

/**
 * 临时屏幕超频的 KO 版本选择二级页：只列出同机型适配条目，按时间从新到旧排列。
 * 全部使用 Miuix 原生 [ArrowPreference] / [BasicComponent] 与 [Card]，不自定义卡片样式。
 */
@Composable
fun LiveOcKoSelectorPage(
    innerPadding: PaddingValues,
    match: LiveOcCatalog.Match?,
    selectedId: String?,
    onSelect: (LiveOcCatalog.Entry) -> Unit,
    scrollBehavior: ScrollBehavior? = null,
) {
    val candidates = match?.candidates.orEmpty()
    val currentId = selectedId ?: match?.entry?.id

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item(key = "ko_selector_title") {
            SmallTitle(text = "选择 KO 版本")
        }
        if (candidates.isEmpty()) {
            item(key = "ko_selector_empty") {
                GlassTextCard(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                    BasicComponent(
                        title = "暂无同机型适配",
                        summary = match?.reason ?: "适配仓库中没有当前设备的 KO 版本",
                    )
                }
            }
            return@LazyColumn
        }
        item(key = "ko_selector_list") {
            GlassTextCard(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                candidates.forEach { candidate ->
                    val kernelMatched = candidate.id == match?.entry?.id
                    ArrowPreference(
                        title = candidate.name,
                        summary = buildString {
                            append(candidate.cardSummary)
                            append("\n")
                            append(candidate.kernelRelease)
                            if (candidate.profile != null) append(" · 档位描述文件驱动")
                            if (candidate.id == currentId) append(" · 已选择")
                            else if (kernelMatched) append(" · 当前内核匹配")
                        },
                        onClick = { onSelect(candidate) },
                    )
                }
            }
        }
        item(key = "ko_selector_hint") {
            Text(
                text = "仅列出与当前设备代号相同的 KO 版本；需内核版本完全一致才可启用，否则显示不支持。启用仅临时加载，重启手机后失效。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
