package com.firefly.opendtbo.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveOcFlowLogParserTest {

    @Test
    fun parsesRunningFlowWithUnlockWaitAndCompletedSteps() {
        val log = """
            [11:00:00] [FLOW] START id=onyx-135hz-v3.0 steps=4
            [11:00:00] [STEP 1/4] requireAwakeUnlocked START
            [11:00:01] [NEED_UNLOCK] 请解锁屏幕并保持亮屏（App 不会读取或输入 PIN）
            [11:00:05] [UNLOCKED]
            [11:00:05] [STEP 1/4] requireAwakeUnlocked OK
            [11:00:05] [STEP 2/4] keepAwake(true) START
            [11:00:05] [STEP 2/4] keepAwake(true) OK
            [11:00:06] [STEP 3/4] applySettings(pre) START
        """.trimIndent()
        val p = LiveOcFlowLogParser.parse(log)
        assertEquals(4, p.totalSteps)
        assertEquals("onyx-135hz-v3.0", p.profileId)
        assertNull(p.terminal)
        assertTrue(p.running)
        assertEquals(2, p.completedSteps)
        assertEquals(3, p.displayStepIndex)
        assertEquals("applySettings(pre)", p.displayStepLabel)
        assertFalse(p.needsUnlock)
        assertNull(p.failedStep)
    }

    @Test
    fun keepsNeedsUnlockWhileWaiting() {
        val log = """
            [11:00:00] [FLOW] START id=p steps=2
            [11:00:00] [STEP 1/2] requireAwakeUnlocked START
            [11:00:01] [NEED_UNLOCK] 请解锁屏幕并保持亮屏
        """.trimIndent()
        val p = LiveOcFlowLogParser.parse(log)
        assertTrue(p.needsUnlock)
        assertEquals(1, p.displayStepIndex)
        assertEquals("requireAwakeUnlocked", p.displayStepLabel)
    }

    @Test
    fun parsesFailedStepAndVerifyResults() {
        val log = """
            [11:00:00] [FLOW] START id=p steps=2
            [11:00:00] [STEP 1/2] insmod START
            [11:00:00] [STEP 1/2] insmod OK
            [11:00:01] [STEP 2/2] verify START
            [11:00:01] [VERIFY] moduleLoaded PASS expect=oc136b actual=loaded
            [11:00:01] [VERIFY] activeModeFps FAIL expect=135 actual=120
            [11:00:01] [STEP 2/2] verify FAILED reason=验收未通过
            [11:00:01] [FLOW] FAILED reason=验收未通过
        """.trimIndent()
        val p = LiveOcFlowLogParser.parse(log)
        assertEquals(FlowTerminalStatus.FAILED, p.terminal)
        assertEquals("验收未通过", p.terminalReason)
        assertFalse(p.running)
        assertEquals(2, p.verifyResults.size)
        assertTrue(p.verifyResults[0].passed)
        assertEquals("moduleLoaded", p.verifyResults[0].type)
        assertFalse(p.verifyResults[1].passed)
        assertEquals("135", p.verifyResults[1].expect)
        assertEquals("120", p.verifyResults[1].actual)
        assertEquals(2, p.failedStep?.index)
        assertEquals("verify", p.failedStep?.label)
        assertEquals(2, p.displayStepIndex)
    }

    @Test
    fun parsesAbortReasonAndDoesNotOverwriteWithFailedLine() {
        val log = """
            [11:00:00] [FLOW] START id=p steps=3
            [11:00:00] [STEP 1/3] requireAwakeUnlocked START
            [11:00:00] [STEP 1/3] requireAwakeUnlocked OK
            [11:00:01] [STEP 2/3] killProcess(composer) START
            [11:00:02] [ABORT] reason=black_screen
            [11:00:02] [FLOW] FAILED reason=abort:black_screen
        """.trimIndent()
        val p = LiveOcFlowLogParser.parse(log)
        assertEquals(FlowTerminalStatus.ABORTED, p.terminal)
        assertEquals("black_screen", p.abortReason)
        assertEquals("black_screen", p.terminalReason)
        assertFalse(p.needsUnlock)
    }

    @Test
    fun parsesSuccessAndExpectedTotalFallback() {
        val log = """
            [STEP 1/3] keepAwake(true) START
            [STEP 1/3] keepAwake(true) OK
            [FLOW] SUCCESS
        """.trimIndent()
        val p = LiveOcFlowLogParser.parse(log, expectedTotalSteps = 3)
        assertEquals(3, p.totalSteps)
        assertEquals(FlowTerminalStatus.SUCCESS, p.terminal)
        assertNull(p.terminalReason)
        assertNotNull(p.lastEvent)
        assertEquals("keepAwake(true)", p.lastEvent?.label)
    }

    @Test
    fun emptyOrUnknownLogIsRunningWithNoTerminal() {
        val p = LiveOcFlowLogParser.parse("", expectedTotalSteps = 5)
        assertEquals(5, p.totalSteps)
        assertNull(p.terminal)
        assertEquals(0, p.displayStepIndex)
        assertTrue(p.stepEvents.isEmpty())
        assertFalse(p.needsUnlock)
    }

    @Test
    fun parsesPreDoneMarkerAsNonTerminal() {
        val log = """
            [STEP 6/13] killProcess(vendor.qti.hardware.display.composer-service) OK
            [FLOW] PRE_DONE
        """.trimIndent()
        val p = LiveOcFlowLogParser.parse(log, expectedTotalSteps = 13)
        assertTrue(p.preDone, "日志含 [FLOW] PRE_DONE 应标记 preDone")
        assertNull(p.terminal, "PRE_DONE 不是终态")
        assertEquals(6, p.displayStepIndex)
    }
}
