package com.firefly.opendtbo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.firefly.opendtbo.device.BackupRecord
import com.firefly.opendtbo.device.DtboBackupManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 欢迎流程最后一页：提示保存官方 DTBO 快照。
 *
 * - 已有官方快照 → 显示快照信息（名称/时间/大小），可直接进入应用。
 * - 尚无快照 → 提供「立即保存快照」按钮，点击后在 IO 线程保存当前原厂分区。
 * - 保存失败 → 显示错误并允许重试；也提供「跳过」避免卡死。
 *
 * 视觉与自检页一致：流光背景由上层提供，卡片用毛玻璃，逐项揭晓动画。
 */
@Composable
fun WelcomeSnapshotPage(
    onFinish: () -> Unit,
    onFinishWithoutSnapshot: (() -> Unit)? = null,
    backdrop: LayerBackdrop,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var official by remember { mutableStateOf<BackupRecord?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        official = withContext(Dispatchers.IO) {
            DtboBackupManager.list(context).firstOrNull { it.official }
        }
        loading = false
    }

    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current
    val cardShape = RoundedCornerShape(12.dp)
    val frosted = Modifier.drawBackdrop(
        backdrop = backdrop,
        shape = { cardShape },
        effects = { blur(24f * density.density) },
    )

    fun saveSnapshot() {
        saving = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DtboBackupManager.backup(context, "官方原版", "原厂未修改镜像", official = true)
            }
            saving = false
            result.fold(
                onSuccess = {
                    official = withContext(Dispatchers.IO) {
                        DtboBackupManager.list(context).firstOrNull { it.official }
                    }
                },
                onFailure = { error = it.message ?: "保存失败" },
            )
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 96.dp),
        ) {
            if (onFinishWithoutSnapshot != null) {
                TextButton(
                    text = "跳过快照，仅使用临时屏幕超频",
                    onClick = onFinishWithoutSnapshot,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
            }
            Text(
                text = "保存官方 DTBO 快照",
                style = MiuixTheme.textStyles.title2,
                color = colors.onBackground,
            )
            Text(
                text = "修改 DTBO 之前，建议先保存一份当前原厂镜像，出现问题时可一键回滚。",
                style = MiuixTheme.textStyles.body2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(12.dp))

            AnimatedVisibility(
                visible = !loading && official != null,
                enter = fadeIn() + slideInVertically(
                    animationSpec = spring(dampingRatio = 0.8f, stiffness = 320f),
                    initialOffsetY = { it / 2 },
                ),
            ) {
                official?.let { record ->
                    Column {
                        Card(
                            modifier = Modifier.fillMaxWidth().then(frosted),
                            cornerRadius = CardDefaults.CornerRadius,
                            colors = CardDefaults.defaultColors(
                                color = colors.surface.copy(alpha = 0.72f),
                            ),
                        ) {
                            BasicComponent(
                                title = "官方快照已保存",
                                summary = "${record.name} · ${record.timeText}",
                            )
                            BasicComponent(title = "大小", summary = formatBytes(record.sizeBytes))
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = colors.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "可随时在 DTBO 分区管理中回滚到此快照",
                                style = MiuixTheme.textStyles.body2,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = !loading && official == null,
                enter = fadeIn() + slideInVertically(
                    animationSpec = spring(dampingRatio = 0.8f, stiffness = 320f),
                    initialOffsetY = { it / 2 },
                ),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth().then(frosted),
                    cornerRadius = CardDefaults.CornerRadius,
                    colors = CardDefaults.defaultColors(
                        color = colors.surface.copy(alpha = 0.72f),
                    ),
                ) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Info),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = colors.onErrorContainer,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "尚未保存官方快照。强烈建议现在保存，避免后续修改导致无法恢复原厂 DTBO。",
                            style = MiuixTheme.textStyles.body2,
                            color = colors.onSurface,
                        )
                    }
                }
            }

            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "保存失败：${error}",
                    style = MiuixTheme.textStyles.body2,
                    color = colors.error,
                )
            }
        }

        // Primary action: save (if needed) then advance.
        Button(
            onClick = {
                if (official == null) saveSnapshot() else onFinish()
            },
            enabled = !loading && !saving,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp),
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(
                text = when {
                    loading -> "正在检查…"
                    saving -> "正在保存…"
                    official != null -> "进入应用"
                    else -> "立即保存快照"
                }
            )
        }
        // Secondary action: skip, so a failed backup never blocks first launch.
        TextButton(
            text = "跳过",
            onClick = onFinish,
            enabled = !loading && !saving,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}
