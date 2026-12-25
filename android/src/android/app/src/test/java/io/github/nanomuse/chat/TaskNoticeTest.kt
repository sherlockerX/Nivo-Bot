package io.github.nanomuse.chat

import org.junit.Assert.*
import org.junit.Test

/** 验证通知只展示真实任务的计时和终态，不混入服务存活时间。 */
class TaskNoticeTest {
    /** 并行任务逐个完成后，最后一项只结算自己的时间。 */
    @Test fun should_keepIndependentClocks_when_finishingParallelChats() {
        val ledger = ConversationRunLedger()
        ledger.start("first", 1_000, "第一项")
        ledger.start("second", 31_000, "第二项 · 有分隔符")
        ledger.start("second", 40_000, "重复登记")
        val first = ledger.finish("first", false, 61_000)
        assertEquals(60_000L, first?.durationMs)
        val pending = ledger.notice(setOf("first"))
        assertNull(pending.result)
        assertEquals(31_000L, pending.running.single().startedAt)
        assertEquals("第二项 · 有分隔符", pending.running.single().preview("聊天"))
        ledger.finish("second", false, 65_000)
        val final = ledger.notice(setOf("second")).result!!
        assertEquals(34_000L, final.durationMs)
        assertEquals(TaskOutcome.DONE, final.outcome)
        assertNull(ledger.finish("second", true, 99_000))
        assertEquals(final, ledger.notice(setOf("second")).result)
    }

    /** 用户终止不冒充成功，工具报错后正常恢复也只认整轮结果。 */
    @Test fun should_distinguishStoppedAndFailed_when_endingTask() {
        val ledger = ConversationRunLedger()
        ledger.start("chat", 100, "")
        val stopped = ledger.finish("chat", false, 200, isCancelled = true)
        assertEquals(TaskOutcome.STOPPED, stopped?.outcome)
        assertTrue(ledger.outcomes.value.isEmpty())
        ledger.start("chat", 300, "")
        assertNull(ledger.notice(setOf("chat")).result)
        val failed = ledger.finish("chat", true, 400)
        assertEquals(TaskOutcome.FAILED, failed?.outcome)
        assertEquals(false, ledger.outcomes.value["chat"])
        assertNull(ledger.notice(setOf("different")).result)
    }

    /** 关闭后再回来不显示上一轮，待命状态没有时钟，跨小时仍能读出秒数。 */
    @Test fun should_forgetOldResults_when_leavingTheConversation() {
        val ledger = ConversationRunLedger()
        ledger.start("chat", 2_000, "")
        ledger.finish("chat", false, 3_602_000)
        assertEquals("1:00:00", ConversationRunLedger.elapsed(ledger.notice(setOf("chat")).result!!.durationMs))
        ledger.clearResult("chat")
        assertNull(ledger.notice(setOf("chat")).result)
        assertTrue(ledger.notice(emptySet()).running.isEmpty())
    }

    /** 首页旧定时器不能误收起同一对话中恰好时长相等的新任务。 */
    @Test fun should_ignoreOldExpiry_when_nextTaskFinishesInTheSameChat() {
        val ledger = ConversationRunLedger()
        ledger.start("home", 1000, "同一任务")
        val first = ledger.finish("home", false, 2000)!!
        assertSame(first, ledger.notice(emptySet()).result)
        ledger.start("home", 3000, "同一任务")
        assertFalse(ledger.expire(first))
        val second = ledger.finish("home", false, 4000)!!
        assertFalse(ledger.expire(first))
        assertTrue(ledger.expire(second))
        assertNull(ledger.notice(emptySet()).result)
    }
}
