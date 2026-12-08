package io.github.nanomuse.hands.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** UUID不编码创建时间，保留顺序只能来自摘要文件修改时间。 */
class RunRetentionTest {
    @Test
    fun `modified time outranks UUID lexical order`() {
        val newest = UUID(0, 1).toString()
        val oldest = UUID(0, 999).toString()
        val runs = listOf(RunSummaryAge(oldest, 100), RunSummaryAge(newest, 200))
        assertEquals(setOf(oldest), RunRetention.expired(runs, newest, 1))
    }

    @Test
    fun `old active run reserves a place inside the two hundred limit`() {
        val runs = (1L..205L).map { RunSummaryAge(UUID(0, it).toString(), it) }
        val expired = RunRetention.expired(runs, runs.first().runId)
        assertEquals(5, expired.size)
        assertFalse(expired.contains(runs.first().runId))
        assertEquals(runs.drop(1).take(5).map { it.runId }.toSet(), expired)
    }

    @Test
    fun `unknown names do not count toward or enter deletion candidates`() {
        val current = UUID(0, 1).toString()
        val unknown = listOf("notes", "1-1-1-1-1", "../other-chat", "20261206-120000")
        val runs = unknown.map { RunSummaryAge(it, 0) } + RunSummaryAge(current, 1)
        assertTrue(RunRetention.expired(runs, current, 1).isEmpty())
    }
}
