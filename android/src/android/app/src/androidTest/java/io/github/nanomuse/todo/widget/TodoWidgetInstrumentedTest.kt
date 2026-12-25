package io.github.nanomuse.todo.widget

import android.content.Context
import android.net.Uri
import android.view.View
import android.content.res.Configuration
import java.util.Locale
import android.widget.LinearLayout
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.mosaic.MosaicDatabase
import io.github.nanomuse.todo.TodoConflictException
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.todo.TodoTask
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.time.LocalDate

/** 仅使用独立测试包和内存数据库，验证桌面按钮与任务事务。 */
@RunWith(AndroidJUnit4::class)
class TodoWidgetInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val today = LocalDate.now().toEpochDay()
    private lateinit var store: TodoStore
    private val token get() = TodoWidgetActions.ownerToken(store.ownerKey)

    @Before fun prepare() {
        check(context.packageName.endsWith(".uitest"))
        val db = Room.inMemoryDatabaseBuilder(context, MosaicDatabase::class.java).build()
        store = TodoStore(context, db, AccountData.key(context), AccountData.epoch.value)
    }

    @After fun close() { store.database.close() }

    private suspend fun create(key: String) = store.saveTask(TodoTask(ownerKey = store.ownerKey, title = "整理笔记",
        scheduledDay = today, notes = "不展示备注", tagsJson = "[\"学习\"]"), key)

    private fun path(task: TodoTask) = listOf(token, task.id, task.revision.toString())

    @Test fun should_completeOnlyChosenTaskOnce_when_repeatedAcrossWidgets() = runBlocking {
        val first = create("first")
        val second = create("second")
        repeat(2) { TodoWidgetActions.complete(store, path(first)) }
        val done = requireNotNull(store.task(first.id))
        assertEquals(first.revision + 1, done.revision)
        assertEquals(today, done.completedDay)
        assertEquals(first.tagsJson, done.completionTagsJson)
        assertEquals(1, store.dao.events(store.ownerKey).count { it.taskId == first.id && it.status == "done" })
        assertEquals(second, store.task(second.id))
    }

    @Test fun should_rejectOldAndForeignButtons_afterEdit() = runBlocking {
        val before = create("before")
        val current = store.saveTask(before.copy(title = "已修改"), "edit")
        val failure = runCatching { TodoWidgetActions.complete(store, path(before)) }.exceptionOrNull()
        assertEquals("stale_revision", (failure as TodoConflictException).code)
        assertTrue(runCatching { TodoWidgetActions.complete(store, listOf("other") + path(current).drop(1)) }.isFailure)
        assertEquals(current, store.task(current.id))
    }

    @Test fun should_hideDeletedHistoryAndOtherOwners_when_queryingWidgetRows() = runBlocking {
        val visible = create("visible")
        val deleted = create("deleted")
        store.deleteTask(deleted.id, deleted.revision, "delete")
        store.dao.putTask(visible.copy(ownerKey = "other", title = "另一账号"))
        val past = create("past")
        store.changeStatus(past.id, "done", past.revision, "past-done", today - 1)
        val done = create("now")
        TodoWidgetActions.complete(store, path(done))
        val rows = store.dao.widgetTasks(store.ownerKey, today)
        assertEquals(setOf(visible.id, done.id), rows.map { it.id }.toSet())
        assertEquals(2, rows.size)
        assertEquals(1, TodoWidgetRules.select(rows, today, true).completedToday)
    }

    /** 窄卡片和筛选切换都保留优先级、真实截止日与跨年信息。 */
    @Test fun should_distinguishDeadlinesFromPlans_when_reusingCompactRows() {
        val date = LocalDate.of(2026, 12, 30)
        val factory = TodoWidgetViews(context, token, date.toEpochDay())
        val task = WidgetTask("one", "整理笔记", "in_progress", date.toEpochDay(), date.plusDays(3).toEpochDay(),
            null, true, true, 1, 0)
        val display = WidgetDisplay(1, true, 0, 110, 220)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            fun render(row: WidgetTask) = factory.render(display, WidgetPage(listOf(row), 0, 1), 1, 0)
            val view = render(task).apply(context, LinearLayout(context))
            fun label(id: Int) = view.findViewById<TextView>(id).text.toString()
            assertEquals(context.getString(R.string.nm_todo_q1), label(R.id.widget_priority))
            assertEquals(context.getString(R.string.nm_todo_due_value, "2027/1/2"), label(R.id.widget_status))
            render(task.copy(dueDay = null, isUrgent = false)).reapply(context, view)
            assertEquals(context.getString(R.string.nm_todo_important), label(R.id.widget_priority))
            assertEquals(context.getString(R.string.nm_todo_scheduled_value, "12/30"), label(R.id.widget_status))
            render(task.copy(dueDay = date.minusDays(1).toEpochDay(), isImportant = false)).reapply(context, view)
            assertEquals(context.getString(R.string.nm_todo_urgent), label(R.id.widget_priority))
            assertTrue(label(R.id.widget_status).contains("12/29"))
            assertTrue(label(R.id.widget_status).contains(context.getString(R.string.nm_todo_section_overdue)))
            render(task.copy(dueDay = null, scheduledDay = null, isImportant = false, isUrgent = false)).reapply(context, view)
            assertEquals(context.getString(R.string.nm_widget_priority_normal), label(R.id.widget_priority))
            assertEquals(context.getString(R.string.nm_todo_section_no_date), label(R.id.widget_status))
        }
    }

    /** 中文最窄桌面设置大字号后，优先级与跨年截止日应同时读完。 */
    @Test fun should_showChinesePriorityAndDeadline_when_textIsEnlarged() {
        val scaled = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.SIMPLIFIED_CHINESE)
            fontScale = 1.6f
        })
        val date = LocalDate.of(2026, 12, 30)
        val task = WidgetTask("test", "整理很长的年度学习记录", "todo", null, date.plusYears(1).toEpochDay(),
            null, true, true, 1, 1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = TodoWidgetViews(scaled, token, date.toEpochDay())
                .render(WidgetDisplay(1, false, 0, 110, 220), WidgetPage(listOf(task), 0, 2), 2, 0)
                .apply(scaled, LinearLayout(scaled))
            fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * scaled.resources.displayMetrics.density).toInt(),
                View.MeasureSpec.EXACTLY)
            view.measure(exact(220), exact(110))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            listOf(R.id.widget_priority, R.id.widget_status).forEach { id ->
                val label = view.findViewById<TextView>(id)
                assertEquals(label.text.toString(), 1, label.lineCount)
                assertEquals(label.text.toString(), 0, label.layout.getEllipsisCount(0))
            }
        }
    }

    /** 首条任务让桌面首次加载任务行，缩小系统字号后也必须能刷新同一张卡片。 */
    @Test fun should_showFirstTask_when_reusingEmptyWidgetWithSmallFonts() = runBlocking {
        create("first-task")
        val page = WidgetPage(store.dao.widgetTasks(store.ownerKey, today), 0, 1)
        val empty = page.copy(rows = emptyList())
        val display = WidgetDisplay(1, false, 0, 110, 220)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (scale in listOf(0.75f, 0.85f, 0.9f, 1f, 1.6f, 2f)) {
                val scaled = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                    fontScale = scale
                })
                val factory = TodoWidgetViews(scaled, token, today)
                val view = factory.render(display, empty, 0, 0).apply(scaled, LinearLayout(scaled))
                val message = view.findViewById<TextView>(R.id.widget_message)
                assertEquals(View.VISIBLE, message.visibility)
                factory.render(display, page, 1, 0).reapply(scaled, view)
                assertEquals(View.GONE, message.visibility)
                assertEquals("整理笔记", view.findViewById<TextView>(R.id.widget_task).text.toString())
                assertTrue(view.findViewById<TextView>(R.id.widget_priority).text.isNotBlank())
                assertTrue(view.findViewById<TextView>(R.id.widget_status).text.isNotBlank())
                factory.render(display, empty, 0, 1).reapply(scaled, view)
                assertEquals(View.VISIBLE, message.visibility)
                assertEquals(0, view.findViewById<LinearLayout>(R.id.widget_rows).childCount)
            }
        }
    }

    @Test fun should_removeOldRows_when_reapplyingViews() = runBlocking {
        create("row")
        val page = WidgetPage(store.dao.widgetTasks(store.ownerKey, today), 0, 1)
        val display = WidgetDisplay(1, false, 0, 180, 300)
        val factory = TodoWidgetViews(context, token, today)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = factory.render(display, page, 1, 0).apply(context, LinearLayout(context))
            val rows = view.findViewById<LinearLayout>(R.id.widget_rows)
            assertEquals(1, rows.childCount)
            assertEquals("整理笔记", rows.findViewById<TextView>(R.id.widget_task).text.toString())
            factory.render(display, page.copy(rows = emptyList()), 0, 1).reapply(context, view)
            assertEquals(0, rows.childCount)
            factory.unavailable(1).reapply(context, view)
            assertEquals(context.getString(R.string.nm_todo_widget_retry), view.findViewById<TextView>(R.id.widget_message).text.toString())
        }
    }

    @Test fun should_openOnlyTheCurrentTodoWidgetRequest_andRejectReplay() {
        val id = 86420
        val ticket = "todo-widget-ticket"
        val preferences = context.getSharedPreferences("nm_todo_widget_$id", Context.MODE_PRIVATE)
        preferences.edit().putString("nm_todo_widget_ticket", ticket).commit()
        val uri = Uri.parse("minis://views/todo?owner=$token&target=new&widget=$id")
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri).putExtra("nm_todo_widget_ticket", ticket)

        assertTrue(TodoWidgetActions.consume(context, intent))
        val request = requireNotNull(TodoWidgetActions.destination.value)
        assertTrue(request.isNew)
        assertEquals(token, request.owner)
        assertNotEquals(ticket, preferences.getString("nm_todo_widget_ticket", null))
        assertFalse(TodoWidgetActions.consume(context, intent))

        preferences.edit().clear().commit()
        TodoWidgetActions.destination.value = null
    }

    @Test fun should_notConsumeCurrentRequest_whenOwnerDoesNotMatch() {
        val id = 86421
        val ticket = "owner-bound-ticket"
        val preferences = context.getSharedPreferences("nm_todo_widget_$id", Context.MODE_PRIVATE)
        preferences.edit().putString("nm_todo_widget_ticket", ticket).commit()
        val uri = Uri.parse("minis://views/todo?owner=another-owner&target=list&widget=$id")
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri).putExtra("nm_todo_widget_ticket", ticket)

        assertFalse(TodoWidgetActions.consume(context, intent))
        assertEquals(ticket, preferences.getString("nm_todo_widget_ticket", null))
        assertNull(TodoWidgetActions.destination.value)
        preferences.edit().clear().commit()
    }
}
