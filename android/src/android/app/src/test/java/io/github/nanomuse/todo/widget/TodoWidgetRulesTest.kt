package io.github.nanomuse.todo.widget

import org.junit.Assert.*
import org.junit.Test

/** 从桌面查看任务时，逾期、今天、无日期和完成日必须与待办页一致。 */
class TodoWidgetRulesTest {
    private val today = 20_800L
    private val plain = WidgetTask("plain", "收件箱", "todo", null, null, null, false, false, 1, 100)
    private val overdue = plain.copy(id = "overdue", dueDay = today - 1)
    private val scheduled = plain.copy(id = "scheduled", scheduledDay = today - 2, dueDay = today + 2)
    private val tomorrow = plain.copy(id = "tomorrow", scheduledDay = today + 1)
    private val done = plain.copy(id = "done", status = "done", completedDay = today)

    @Test fun should_separateTodayFromInbox_andReclassifyAtMidnight() {
        val tasks = listOf(plain, tomorrow, scheduled, overdue, done, done.copy(id = "old", completedDay = today - 1))
        val current = TodoWidgetRules.select(tasks, today, true)
        assertEquals(listOf(overdue, scheduled), current.tasks)
        assertEquals(1, current.completedToday)
        val next = TodoWidgetRules.select(tasks, today + 1, true)
        assertTrue(tomorrow in next.tasks)
        assertEquals(0, next.completedToday)
        assertTrue(plain in TodoWidgetRules.select(tasks, today, false).tasks)
    }

    @Test fun should_prioritizeDeadlinesAndActiveWork_withoutDroppingSameTitles() {
        val active = plain.copy(id = "active", status = "in_progress")
        val due = plain.copy(id = "due", dueDay = today)
        val tasks = listOf(plain, active, tomorrow, due, scheduled, overdue)
        val result = TodoWidgetRules.select(tasks, today, false)
        assertEquals(listOf(overdue, due, scheduled, active), result.tasks.take(4))
        assertEquals(6, result.tasks.size)
        assertEquals(result, TodoWidgetRules.select(tasks.reversed(), today, false))
    }

    @Test fun should_keepPagesReachable_when_resizingOrCompletingTheLastItem() {
        val rows = (1..7).map { plain.copy(id = it.toString()) }
        val last = TodoWidgetRules.page(rows, 3, 2)
        assertEquals(listOf(rows.last()), last.rows)
        assertEquals(0, last.next)
        assertEquals(1, TodoWidgetRules.page(rows.dropLast(1), 3, 2).index)
        assertEquals(0, TodoWidgetRules.page(emptyList(), 3, 999).index)
        assertEquals(0, TodoWidgetRules.page(rows, 4, -1).index)
    }

    @Test fun should_fitAtLeastOneRow_andBoundLargeLayouts() {
        assertEquals(1, TodoWidgetRules.capacity(100))
        assertEquals(3, TodoWidgetRules.capacity(214))
        assertEquals(8, TodoWidgetRules.capacity(2000))
    }
}
