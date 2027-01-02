package com.firefly.opendtbo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.firefly.opendtbo.device.ChargeCurvePoint
import com.firefly.opendtbo.ui.component.AdaptiveDialog
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 快充曲线弹窗：把 temp_para 引用的电压-电流曲线（每点 电压mV / 最大电流mA / 最小电流mA）
 * 画成折线，每个数据点是一个可上下拖动的节点。
 *
 * 交互设计（便于手指操作）：
 * - 节点命中半径 28dp，点按或拖动时优先选中触点附近的节点；
 * - 未点中任何节点时，拖动会移动当前已选中的节点（没有选中则取最近节点）；
 * - 拖动用浮点累加，小位移不会因取整被丢弃；
 * - Canvas 的 pointerInput 只以初始曲线为 key，拖动过程中改写编辑态不会重启手势。
 *
 * 拖动节点只改「最大电流 mA」；确认后写入 chargeCurves 补丁，打包刷入 DTBO 后生效。
 * 数值位数受原属性 token 长度限制（等长改写），这里把电流限制在 0..99999 mA。
 */
@Composable
fun ChargeCurveDialog(
    title: String,
    points: List<ChargeCurvePoint>,
    onDismiss: () -> Unit,
    onConfirm: (List<ChargeCurvePoint>) -> Unit,
) {
    // 编辑态：初始值来自当前曲线；拖动过程中只改这一个 state。
    var edited by remember(points) { mutableStateOf(points.toList()) }
    var selected by remember(points) { mutableIntStateOf(-1) }

    val density = LocalDensity.current
    val padPx = with(density) { 16.dp.toPx() }
    val nodeRadiusPx = with(density) { 6.dp.toPx() }
    val selectedRadiusPx = with(density) { 9.dp.toPx() }
    val hitRadiusPx = with(density) { 30.dp.toPx() }
    val axisStrokePx = with(density) { 1.dp.toPx() }
    val curveStrokePx = with(density) { 2.dp.toPx() }

    val lineColor = MiuixTheme.colorScheme.primary
    val nodeColor = MiuixTheme.colorScheme.primary
    val selectedColor = MiuixTheme.colorScheme.error
    val axisColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    AdaptiveDialog(
        show = true,
        title = title,
        summary = "拖动节点上下调节最大电流（mA）；数值限制 0..99999（受原属性等长改写约束）",
        onDismissRequest = onDismiss,
    ) {
        if (edited.isEmpty()) {
            BasicComponent(title = "曲线", summary = "该温区没有可编辑的曲线数据")
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(text = "关闭", onClick = onDismiss, modifier = Modifier.weight(1f))
            }
            return@AdaptiveDialog
        }

        // 纵轴比例按初始曲线固定（拖高节点不改变坐标轴，避免拖动时比例跳动）；
        // 下限取 22000mA（覆盖 120W 档），保证可拖到常见快充电流档。
        val maxY = remember(points) {
            maxOf(22_000, points.maxOfOrNull { it.currentMaxMa } ?: 0) * 1.1f
        }

        // 几何换算集中在一处，绘制与手势使用同一套坐标。
        fun geometry(width: Float, height: Float): CurveGeometry {
            val usableW = (width - padPx * 2).coerceAtLeast(1f)
            val usableH = (height - padPx * 2).coerceAtLeast(1f)
            return CurveGeometry(
                pad = padPx,
                usableW = usableW,
                usableH = usableH,
                maxX = (edited.size - 1).coerceAtLeast(1),
                maxY = maxY,
                nodeRadius = nodeRadiusPx,
                selectedRadius = selectedRadiusPx,
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                // 只以初始曲线 points 为 key：拖动过程中 edited 每帧变化，若以 edited 为 key 会
                // 重启 pointerInput 并打断正在进行的拖动（原实现难拖的根因）。
                .pointerInput(points) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val geo = geometry(size.width.toFloat(), size.height.toFloat())
                        // 优先选命中半径内的节点；没有则保留当前选中；再没有则取最近节点。
                        val active = geo.hitIndex(down.position, edited, hitRadiusPx)
                            ?: selected.takeIf { it in edited.indices }
                            ?: geo.nearestIndex(down.position, edited)
                        selected = active
                        down.consume()

                        // 浮点累加：小位移不会因 toInt() 取整而被丢弃。
                        var accum = 0f
                        var lastY = down.position.y
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val dy = change.position.y - lastY
                            lastY = change.position.y
                            if (dy != 0f && active in edited.indices) {
                                val step = dragStep(
                                    currentMaxMa = edited[active].currentMaxMa,
                                    dy = dy,
                                    usableH = geo.usableH,
                                    maxY = geo.maxY,
                                    accum = accum,
                                )
                                accum = step.accum
                                if (step.newMaxMa != edited[active].currentMaxMa) {
                                    val old = edited[active]
                                    edited = edited.toMutableList().also {
                                        it[active] = old.copy(currentMaxMa = step.newMaxMa)
                                    }
                                }
                            }
                            change.consume()
                        }
                    }
                },
        ) {
            val geo = geometry(size.width, size.height)

            // 坐标轴线
            drawLine(axisColor.copy(alpha = 0.4f), Offset(geo.pad, geo.pad), Offset(geo.pad, geo.pad + geo.usableH), strokeWidth = axisStrokePx)
            drawLine(axisColor.copy(alpha = 0.4f), Offset(geo.pad, geo.pad + geo.usableH), Offset(geo.pad + geo.usableW, geo.pad + geo.usableH), strokeWidth = axisStrokePx)

            // 折线（最大电流）
            val path = Path()
            edited.forEachIndexed { i, p ->
                val x = geo.xOf(i)
                val y = geo.yOf(p.currentMaxMa)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, lineColor, style = Stroke(width = curveStrokePx))

            // 节点圆：选中点放大并变色，便于看清当前拖动的是哪个点。
            edited.forEachIndexed { i, p ->
                val center = Offset(geo.xOf(i), geo.yOf(p.currentMaxMa))
                val isSelected = i == selected
                drawCircle(
                    color = if (isSelected) selectedColor else nodeColor,
                    radius = if (isSelected) geo.selectedRadius else geo.nodeRadius,
                    center = center,
                )
            }
        }

        // 当前值列表：选中点高亮，便于对照。
        val sel = selected.takeIf { it in edited.indices }
        Column {
            edited.forEachIndexed { i, p ->
                BasicComponent(
                    title = "点 ${i + 1} · ${p.voltageMv} mV" + if (i == sel) "（选中）" else "",
                    summary = "最大 ${p.currentMaxMa} mA / 最小 ${p.currentMinMa} mA",
                )
            }
        }

        Text(
            text = "拖动节点上下调整最大电流；点按选中节点，之后在图上任意位置上下拖动都会调节当前选中的节点。改动写入待打包补丁，打包刷入 DTBO 后重启生效。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
        )

        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            TextButton(
                text = "确定",
                onClick = { onConfirm(edited) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

/** 曲线画布与手势共用的几何换算。 */
internal class CurveGeometry(
    val pad: Float,
    val usableW: Float,
    val usableH: Float,
    val maxX: Int,
    val maxY: Float,
    val nodeRadius: Float,
    val selectedRadius: Float,
) {
    fun xOf(i: Int): Float = pad + usableW * i / maxX
    fun yOf(v: Int): Float = pad + usableH * (1f - v / maxY)

    fun positionOf(i: Int, value: Int): Offset = Offset(xOf(i), yOf(value))

    /** 命中半径内的最近节点；没有则返回 null。 */
    fun hitIndex(pos: Offset, points: List<ChargeCurvePoint>, hitRadius: Float): Int? {
        val idx = nearestIndex(pos, points)
        if (idx < 0) return null
        val d = pos - positionOf(idx, points[idx].currentMaxMa)
        return if (d.getDistance() <= hitRadius) idx else null
    }

    /** 最近节点（按欧氏距离，不考虑阈值）。 */
    fun nearestIndex(pos: Offset, points: List<ChargeCurvePoint>): Int {
        var best = -1
        var bestDist = Float.MAX_VALUE
        points.forEachIndexed { i, p ->
            val d = pos - positionOf(i, p.currentMaxMa)
            val distSq = d.x * d.x + d.y * d.y
            if (distSq < bestDist) {
                bestDist = distSq
                best = i
            }
        }
        return best
    }
}

/** 拖动一步的结果：新的最大电流（已夹到 0..MAX_CURVE_MA）与剩余浮点累加值。 */
internal data class CurveDragStep(val newMaxMa: Int, val accum: Float)

internal const val MAX_CURVE_MA = 99_999

/**
 * 把一次拖动位移换算成电流变化（纯函数，便于单测）。
 * 向上拖（dy < 0）→ 电流增大；用浮点累加避免小位移被 toInt() 取整丢弃。
 */
internal fun dragStep(
    currentMaxMa: Int,
    dy: Float,
    usableH: Float,
    maxY: Float,
    accum: Float,
): CurveDragStep {
    if (usableH <= 0f || maxY <= 0f) return CurveDragStep(currentMaxMa, accum)
    val total = accum + (-dy / usableH * maxY)
    val delta = total.toInt()
    val remainder = total - delta
    val raw = currentMaxMa + delta
    val clamped = raw.coerceIn(0, MAX_CURVE_MA)
    // 夹到边界时丢弃剩余累加，避免反向拖动时「先还债」造成跳动。
    val nextAccum = if (clamped != raw) 0f else remainder
    return CurveDragStep(clamped, nextAccum)
}
