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
import top.yukonga.miuix.kmp.basic.SmallTitle
import com.firefly.opendtbo.device.BackupRecord

/** 备份详情三级页：显示单个备份的名称、时间、改动项目、大小与文件路径。 */
@Composable
fun DtboBackupDetailPage(innerPadding: PaddingValues, record: BackupRecord, scrollBehavior: ScrollBehavior? = null) {
    LazyColumn(
        modifier = pageScrollModifier(scrollBehavior).fillMaxWidth(),
        contentPadding = innerPadding,
    ) {
        item(key = "detail_title") {
            SmallTitle(text = "备份详情")
        }
        item(key = "detail_card") {
            GlassTextCard(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicComponent(title = "名称", summary = record.name)
                BasicComponent(title = "时间", summary = record.timeText)
                BasicComponent(title = "改动项目", summary = record.changes)
                BasicComponent(title = "大小", summary = formatBytes(record.sizeBytes))
                BasicComponent(title = "类型", summary = if (record.official) "官方原版备份" else "用户备份")
                BasicComponent(title = "文件", summary = record.fileName)
            }
        }
    }
}
