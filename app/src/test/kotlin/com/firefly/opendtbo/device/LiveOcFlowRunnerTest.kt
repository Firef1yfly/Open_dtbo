package com.firefly.opendtbo.device

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveOcFlowRunnerTest {

    @Test
    fun scriptDiedOnlyWhenNoTerminalAndProcessGone() {
        // 无终态 + 脚本进程消失 ＝ 死亡（pre 段 PRE_DONE 前 / post 段 / full 段）。
        assertTrue(LiveOcFlowRunner.shouldMarkScriptDied(hasTerminal = false, scriptAlive = false))
        // 有终态（成功/失败/中止）不算死亡。
        assertFalse(LiveOcFlowRunner.shouldMarkScriptDied(hasTerminal = true, scriptAlive = false))
        // 脚本还活着不算死亡（即使日志暂未更新）。
        assertFalse(LiveOcFlowRunner.shouldMarkScriptDied(hasTerminal = false, scriptAlive = true))
    }

    @Test
    fun stateRoundTripKeepsSegmentFields() {
        // 仅验证数据类字段存在与默认值（SharedPreferences 持久化依赖 Android 框架，不在本单测范围）。
        val state = LiveOcFlowRunner.State(
            active = true,
            entryId = "e",
            profileId = "p",
            title = "t",
            totalSteps = 16,
            startedAt = 1L,
            moduleName = "oc136b",
            phase = LiveOcFlowScript.SEGMENT_PRE,
            prePids = "1 2 3 4",
            postLaunched = false,
        )
        assertTrue(state.active && state.phase == LiveOcFlowScript.SEGMENT_PRE && !state.postLaunched)
        val default = LiveOcFlowRunner.State()
        assertTrue(default.phase == LiveOcFlowScript.SEGMENT_FULL && default.prePids.isEmpty())
    }
}
