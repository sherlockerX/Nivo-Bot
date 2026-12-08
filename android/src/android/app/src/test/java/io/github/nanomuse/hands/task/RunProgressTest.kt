package io.github.nanomuse.hands.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 任务暂停、模型失败和完成核验共用的纯规则回归。 */
class RunProgressTest {
    /** 暂停耗费的时间仍计入总预算。 */
    @Test fun should_expireBudget_when_elapsedTimeIncludesPause() {
        val progress = RunProgress("goal", 100, budgetMs = 1_000)
        assertEquals(500L, progress.remainingMillis(600))
        assertEquals(0L, progress.remainingMillis(1_100))
        assertFalse(progress.canContinue(1_100))
    }

    /** 时钟倒退不允许重新取得预算。 */
    @Test fun should_rejectClock_when_timeMovesBackward() {
        val progress = RunProgress("goal", 100).checkpoint("opened", 200)
        assertThrows(IllegalArgumentException::class.java) { progress.remainingMillis(199) }
    }

    /** 连续失败计数必须在成功响应后清零。 */
    @Test fun should_resetFailures_when_modelCallSucceeds() {
        val progress = RunProgress("goal", 100).modelFailed(110).modelFailed(120)
        assertEquals(2, progress.consecutiveModelFailures)
        assertEquals(0, progress.modelSucceeded(130).consecutiveModelFailures)
    }

    /** 候选答案必须另有当前画面证据才能算完成。 */
    @Test fun should_rejectCompletion_when_confirmationOrEvidenceIsMissing() {
        assertFalse(RunProgress.isCompletionConfirmed(false, listOf("visible result")))
        assertFalse(RunProgress.isCompletionConfirmed(true, emptyList()))
        assertFalse(RunProgress.isCompletionConfirmed(true, listOf(" ")))
        assertTrue(RunProgress.isCompletionConfirmed(true, listOf("visible result")))
    }

    /** 计划和检查点有界，原目标始终保留。 */
    @Test fun should_boundPlanAndCheckpoints_when_runIsLong() {
        var progress = RunProgress("original goal", 100).withPlan((1..30).map { "goal $it" })
        repeat(100) { progress = progress.checkpoint("step $it", 101L + it) }
        assertEquals("original goal", progress.goal)
        assertEquals(8, progress.subgoals.size)
        assertEquals(12, progress.checkpoints.size)
        assertEquals(100, progress.steps)
    }

    /** 澄清答案独立保留，后续轮次压缩不会丢掉用户约束。 */
    @Test fun should_preserveClarification_when_laterStepsReplaceHistory() {
        var progress = RunProgress("original goal", 100).clarify("Use the second option", 101)
        repeat(30) { progress = progress.checkpoint("step $it", 102L + it) }
        assertEquals(listOf("Use the second option"), progress.clarifications)
    }
}
