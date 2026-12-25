package io.github.nanomuse.chat

import org.junit.Assert.*
import org.junit.Test

/** 任务通知以当前模型回答为准，不用历史气泡或工具摘要推测成功。 */
class ChatTaskRunTest {
    /** 只有结束标记的兼容接口也能完成，空白、过程文字和空工具回合都不能完成。 */
    @Test fun should_requireFinalText_when_streamEnds() {
        val run = ChatTaskRun("chat") {}
        assertEquals(TaskOutcome.STOPPED, run.outcome())
        for (reason in listOf("stop", "end_turn", null)) {
            run.beginAttempt()
            run.endReply(reason, true, "最终回答", false)
            assertEquals(TaskOutcome.DONE, run.outcome())
            assertEquals("最终回答", run.finalText)
            run.beginAttempt()
            run.endReply(reason, true, "  \n", false)
            assertEquals(TaskOutcome.STOPPED, run.outcome())
            assertNull(run.finalText)
        }
        run.endReply("stop", true, "我先查查", true)
        assertEquals(TaskOutcome.STOPPED, run.outcome())
        assertNull(run.finalText)
    }

    /** 无输出错误显示停止；断流、截断和过滤不能显示已完成。 */
    @Test fun should_rejectIncompleteReplies_when_requestFails() {
        val run = ChatTaskRun("chat") {}
        run.fail()
        assertEquals(TaskOutcome.STOPPED, run.outcome())
        for (reason in listOf(null, "length", "content_filter", "max_tokens", "tool_calls")) {
            run.beginAttempt()
            run.endReply(reason, reason != null, "未完", false)
            assertNotEquals(TaskOutcome.DONE, run.outcome())
            assertNull(run.finalText)
        }
        run.beginAttempt()
        run.noteText("部分正文")
        run.fail()
        assertEquals(TaskOutcome.FAILED, run.outcome())
    }

    /** 重试和排队消息重新判断，另一条并行任务的正文不能作为本轮依据。 */
    @Test fun should_isolateResults_when_retryingOrDrainingQueue() {
        val first = ChatTaskRun("first") {}
        val second = ChatTaskRun("second") {}
        first.endReply("stop", true, "第一条", false)
        second.fail()
        assertEquals(TaskOutcome.DONE, first.outcome())
        assertEquals(TaskOutcome.STOPPED, second.outcome())
        first.beginAttempt()
        assertNull(first.finalText)
        assertEquals(TaskOutcome.STOPPED, first.outcome())
        second.beginAttempt()
        second.endReply("end_turn", true, "重试成功", false)
        assertEquals(TaskOutcome.DONE, second.outcome())
        assertEquals(TaskOutcome.STOPPED, first.outcome())
    }
}
