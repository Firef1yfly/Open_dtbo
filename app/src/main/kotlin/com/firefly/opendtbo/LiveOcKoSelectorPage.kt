package com.firefly.opendtbo

import top.yukonga.miuix.kmp.basic.ScrollBehavior
import com.firefly.opendtbo.ui.theme.pageScrollModifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.firefly.opendtbo.ui.component.GlassTextCard
import com.firefly.opendtbo.ui.component.StatusTag
import com.firefly.opendtbo.device.LiveOcCatalog

/**
 * 临时屏幕超频的 KO 选择二级页：每个 KO 版本一张独立卡片。
 * 卡片标题统一为「<刷新率>Hz 临时屏幕超频」，时间、刷新率与验证状态用标签展示，
 * 文件名由适配仓库统一命名（onyx<fps>.ko）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveOcKoSelectorPage(
    innerPadding: PaddingValues,
    match: LiveOcCatalog.Match?,
    selectedId: String?,
    onSelect: (LiveOcCatalog.Entry) -> Unit,
    scrollBehavior: ScrollBehavior? = null,
) {
    val context = LocalContext.current
    val showExperimental = remember { AppSettings.loadLiveOcShowExperimental(context) }
    val candidates = LiveOcCatalog.visibleCandidates(match, showExperimental)
    val currentId = selectedId ?: match?.entry?.id
    val currentKernel = AppState.deviceInfo?.kernelVersion
    val colors = MiuixTheme.colorScheme
    val tagTextStyle = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold)

    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        if (candidates.isEmpty()) {
            item(key = "ko_selector_empty") {
                GlassTextCard(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                    BasicComponent(
                        title = if (!match?.candidates.isNullOrEmpty()) "暂无可显示的适配" else "暂无同机型适配",
                        summary = if (!match?.candidates.isNullOrEmpty()) {
                            "当前机型仅有实验性模块，请在临时屏幕超频页开启「显示实验性模块」后查看。"
                        } else {
                            match?.reason ?: "适配仓库中没有当前设备的 KO 版本"
                        },
                    )
                }
            }
            return@LazyColumn
        }

        items(candidates, key = { it.id }) { candidate ->
            val selected = candidate.id == currentId
            val kernelMatched = LiveOcCatalog.kernelsMatch(candidate, currentKernel)
            val statusContainer = when {
                candidate.isVerified -> colors.secondaryContainerVariant
                candidate.isExperimental -> colors.tertiaryContainer
                candidate.isDeprecated -> colors.errorContainer
                else -> colors.surfaceContainerHigh
            }
            val statusContent = when {
                candidate.isDeprecated -> colors.onErrorContainer
                else -> colors.onSurfaceContainer
            }
            GlassTextCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                onClick = { onSelect(candidate) },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = candidate.displayTitle,
                        style = MiuixTheme.textStyles.headline1,
                        color = colors.onSurfaceContainer,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (selected) {
                            StatusTag(
                                label = "已选择",
                                backgroundColor = colors.secondaryContainerVariant,
                                contentColor = colors.onSecondaryVariant,
                                textStyle = tagTextStyle,
                                horizontalPadding = 8.dp,
                            )
                        }
                        if (candidate.displayTime != "未知") {
                            StatusTag(
                                label = candidate.displayTime,
                                backgroundColor = colors.surfaceContainerHigh,
                                contentColor = colors.onSurfaceContainer,
                                textStyle = tagTextStyle,
                                horizontalPadding = 8.dp,
                            )
                        }
                        candidate.refreshRateLabel?.let {
                            StatusTag(
                                label = it,
                                backgroundColor = colors.surfaceContainerHigh,
                                contentColor = colors.onSurfaceContainer,
                                textStyle = tagTextStyle,
                                horizontalPadding = 8.dp,
                            )
                        }
                        StatusTag(
                            label = candidate.statusLabel,
                            backgroundColor = statusContainer,
                            contentColor = statusContent,
                            textStyle = tagTextStyle,
                            horizontalPadding = 8.dp,
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = candidate.koFileName,
                            style = MiuixTheme.textStyles.footnote1,
                            color = colors.onSurfaceContainerVariant,
                            maxLines = 1,
                        )
                        Text(
                            text = if (kernelMatched) {
                                "适配内核 ${candidate.kernelRelease}"
                            } else {
                                "适配内核 ${candidate.kernelRelease}（与本机不同，需开启实验性放行）"
                            },
                            style = MiuixTheme.textStyles.footnote2,
                            color = if (kernelMatched) colors.onSurfaceContainerVariant else colors.error,
                            maxLines = 2,
                        )
                    }
                }
            }
        }

        item(key = "ko_selector_hint") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(
                    text = "仅列出与当前设备代号相同的 KO 版本；实验性模块默认隐藏，可在临时屏幕超频页开启「显示实验性模块」查看。内核版本与本机不同的模块需开启「允许加载与本机内核版本不同的模块（实验性）」后才可启用；启用仅临时加载，重启手机后失效。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}
