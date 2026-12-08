package io.github.nanomuse.hands.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 历史限制同时约束模型请求和实际保留的图片引用。 */
class RunHistoryTest {
    /** 旧截图必须真的丢弃，不能只在组装消息时隐藏。 */
    @Test fun should_keepTwoImages_when_historyGrows() {
        var history = RunHistory()
        repeat(30) { history = history.append(RunTurn("step $it", byteArrayOf(it.toByte()), "reply")) }
        assertEquals(20, history.turns.size)
        assertEquals(2, history.turns.count { it.image != null })
        assertTrue(history.turns.dropLast(2).all { it.image == null })
    }

    /** 文字总量不会随运行时间无界增长。 */
    @Test fun should_boundText_when_turnsContainLargeResponses() {
        var history = RunHistory()
        repeat(30) { history = history.append(RunTurn("u".repeat(5_000), null, "a".repeat(5_000))) }
        assertTrue(history.turns.sumOf { it.userText.length + it.assistant.length } <= 64_000)
    }

    /** 单次超长回复也受同一个内存边界约束。 */
    @Test fun should_boundSingleTurn_when_responseExceedsBudget() {
        val history = RunHistory().append(RunTurn("u".repeat(80_000), byteArrayOf(1), "a".repeat(80_000)))
        assertEquals(1, history.turns.size)
        assertTrue(history.turns.sumOf { it.userText.length + it.assistant.length } <= 64_000)
        assertEquals(1, history.turns.count { it.image != null })
    }
}
