package com.firefly.opendtbo

import androidx.compose.ui.geometry.Offset
import com.firefly.opendtbo.device.ChargeCurvePoint
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 曲线弹窗的拖动换算与命中逻辑单测（纯函数，不依赖 UI）。
 * 对应界面里「节点难拖动」的修复：浮点累加、命中半径、边界夹取。
 */
class ChargeCurveDialogTest {

    private fun geo(usableH: Float = 1000f, maxY: Float = 10000f): CurveGeometry =
        CurveGeometry(
            pad = 0f,
            usableW = 900f,
            usableH = usableH,
            maxX = 2,
            maxY = maxY,
            nodeRadius = 6f,
            selectedRadius = 9f,
        )

    @Test
    fun dragUpIncreasesCurrent() {
        // 向上拖（dy<0）→ 电流增大；1000px 满量程对应 maxY=10000mA。
        val step = dragStep(currentMaxMa = 1000, dy = -100f, usableH = 1000f, maxY = 10000f, accum = 0f)
        assertEquals(2000, step.newMaxMa)
    }

    @Test
    fun dragDownDecreasesCurrent() {
        // 向下拖 300px：1000 - 3000 = -2000，夹到下限 0。
        val step = dragStep(currentMaxMa = 1000, dy = 300f, usableH = 1000f, maxY = 10000f, accum = 0f)
        assertEquals(0, step.newMaxMa)
    }

    @Test
    fun smallDragsAccumulateInsteadOfBeingDropped() {
        // 每次只拖 0.5px（≈5mA < 1 单位阈值之外的极小位移），累加后仍应生效。
        var cur = 1000
        var accum = 0f
        repeat(10) {
            val step = dragStep(cur, dy = -0.4f, usableH = 1000f, maxY = 10000f, accum = accum)
            cur = step.newMaxMa
            accum = step.accum
        }
        // 10 × 0.4px = 4px → 40mA
        assertEquals(1040, cur)
        assertTrue(abs(accum) < 1f)
    }

    @Test
    fun currentIsClampedToZeroAndMaximum() {
        val up = dragStep(currentMaxMa = 99_000, dy = -500f, usableH = 1000f, maxY = 10000f, accum = 0f)
        assertEquals(MAX_CURVE_MA, up.newMaxMa)
        assertEquals(0f, up.accum, "夹到边界后应丢弃累加，避免反向拖动跳动")

        val down = dragStep(currentMaxMa = 100, dy = 500f, usableH = 1000f, maxY = 10000f, accum = 0f)
        assertEquals(0, down.newMaxMa)
        assertEquals(0f, down.accum)
    }

    @Test
    fun invalidGeometryLeavesValueUnchanged() {
        val step = dragStep(500, dy = -10f, usableH = 0f, maxY = 10000f, accum = 0.3f)
        assertEquals(500, step.newMaxMa)
        assertEquals(0.3f, step.accum)
    }

    @Test
    fun hitIndexPicksNodeWithinRadius() {
        val points = listOf(
            ChargeCurvePoint(4000, 5000, 1000),
            ChargeCurvePoint(4200, 10000, 5000),
            ChargeCurvePoint(4400, 8000, 1000),
        )
        val g = geo()
        // 点中第 2 个节点（x = 450, y = 0）
        val hit = g.hitIndex(Offset(452f, 3f), points, hitRadius = 30f)
        assertEquals(1, hit)
        // 远离所有节点 → null（保留当前选中）
        val miss = g.hitIndex(Offset(450f, 600f), points, hitRadius = 30f)
        assertEquals(null, miss)
    }

    @Test
    fun nearestIndexFallsBackWhenNoHit() {
        val points = listOf(
            ChargeCurvePoint(4000, 5000, 1000),
            ChargeCurvePoint(4200, 10000, 5000),
        )
        val g = geo()
        // 没有命中半径内节点时，nearestIndex 仍能返回最近的那个。
        assertEquals(1, g.nearestIndex(Offset(460f, 400f), points))
    }
}
