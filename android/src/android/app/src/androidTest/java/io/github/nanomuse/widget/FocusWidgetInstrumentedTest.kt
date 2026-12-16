package io.github.nanomuse.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.view.View
import android.widget.Chronometer
import android.widget.LinearLayout
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.focus.FocusAlarm
import io.github.nanomuse.focus.FocusStore
import io.github.nanomuse.mosaic.MosaicDatabase
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.todo.TodoTask
import io.github.nanomuse.todo.widget.TodoWidgetActions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.Date

/** 专注组件在隔离内存库中验证任务版本校验和原有结束语义。 */
@RunWith(AndroidJUnit4::class)
class FocusWidgetInstrumentedTest {
    private val widgetId = 87653
    private lateinit var context: Context
    private lateinit var database: MosaicDatabase
    private lateinit var focus: FocusStore
    private lateinit var todos: TodoStore

    /** 限定在独立测试应用中准备任务和计时数据库。 */
    @Before
    fun prepare() {
        context = ApplicationProvider.getApplicationContext()
        check(context.packageName.endsWith(".uitest"))
        database = Room.inMemoryDatabaseBuilder(context, MosaicDatabase::class.java).build()
        focus = FocusStore(context, database, AccountData.key(context), AccountData.epoch.value)
        todos = TodoStore(context, database, focus.ownerKey, focus.ownerEpoch)
    }

    /** 清理本组测试的闹钟与组件配置。 */
    @After
    fun close() {
        WidgetLinks.clear(context, WidgetTarget.FOCUS, widgetId)
        FocusAlarm.schedule(context, null)
        database.close()
    }

    /** 同一个桌面视图反复复用时，普通闹钟不能让宿主把倒计时画成负数。 */
    @Test
    fun should_showEndTimeOrLiveClock_when_alarmPrecisionChanges() = runBlocking {
        val row = start(create("clock"))
        val now = 1_800_000_000_000L
        val owner = TodoWidgetActions.ownerToken(focus.ownerKey)
        val card = FocusCard(context, widgetId, owner)
        val expectedEnd = DateFormat.getTimeFormat(context).format(Date(now + 240_000L))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val display = card.running(row, 60_000L, false, true, now).apply(context, LinearLayout(context))
            val clock = display.findViewById<Chronometer>(R.id.focus_clock)
            val time = display.findViewById<TextView>(R.id.focus_time)
            assertEquals(View.VISIBLE, clock.visibility)
            assertTrue(clock.isCountDown)
            card.running(row, 60_000L, false, false, now).reapply(context, display)
            assertEquals(View.GONE, clock.visibility)
            assertEquals(View.VISIBLE, time.visibility)
            assertEquals(context.getString(R.string.nm_focus_live_ends, expectedEnd), time.text.toString())
            assertEquals(time.text.toString(), time.contentDescription.toString())
            card.running(row.copy(status = "paused"), 60_000L, false, false, now).reapply(context, display)
            assertEquals("04:00", time.text.toString())
            assertEquals(View.GONE, clock.visibility)
            card.running(row.copy(mode = "stopwatch"), 60_000L, false, false, now).reapply(context, display)
            assertEquals(View.VISIBLE, clock.visibility)
            assertFalse(clock.isCountDown)
            assertEquals(View.GONE, time.visibility)
            card.running(row, row.targetMs, false, true, now).reapply(context, display)
            assertEquals(View.GONE, clock.visibility)
            assertEquals("00:00", time.text.toString())
        }
    }

    /** 连点时收到的旧按钮相同，必须逐次轮换并撤销旧开始请求。 */
    @Test
    fun should_advanceEachTapAndInvalidateStart_when_sameDurationButtonIsDeliveredRepeatedly() = runBlocking {
        val task = create("repeat")
        val prefs = WidgetLinks.prefs(context, WidgetTarget.FOCUS, widgetId)
        prefs.edit().putString("start_token", "old").putString("task", task.id).putInt("minutes", 25).commit()
        val repeated = Intent("focus.minutes", Uri.parse("nivo-widget://focus/owner/25"))
        repeat(3) { FocusWidget.handle(context, focus, prefs, repeated) }
        assertEquals(5, prefs.getInt("minutes", 0))
        assertNull(prefs.getString("start_token", null))
        val stale = Intent("focus.start", Uri.parse("nivo-widget://focus/owner/${task.id}/${task.revision}/25/old"))
        FocusWidget.handle(context, focus, prefs, stale)
        assertTrue(focus.sessions().isEmpty())
        FocusWidget.handle(context, focus, prefs, Intent("focus.minutes", Uri.parse("nivo-widget://focus/owner")))
        assertEquals(25, prefs.getInt("minutes", 0))
    }

    @Test
    fun should_rejectStaleCompletedAndDeletedTasks_whenStartingFromWidget() = runBlocking {
        val stale = create("stale")
        val edited = todos.saveTask(stale.copy(title = "修改后的任务"), "stale-edit")
        assertTrue(runCatching { start(stale) }.isFailure)
        assertEquals(edited, todos.task(stale.id))

        val completed = create("completed")
        todos.changeStatus(completed.id, "done", completed.revision, "complete")
        assertTrue(runCatching { start(completed) }.isFailure)

        val deleted = create("deleted")
        todos.deleteTask(deleted.id, deleted.revision, "delete")
        assertTrue(runCatching { start(deleted) }.isFailure)
        assertTrue(focus.sessions().isEmpty())
    }

    @Test
    fun should_startAndFinishTimer_withoutCompletingItsLinkedTask() = runBlocking {
        val task = create("valid")
        val started = start(task)
        assertEquals(task.title, started.title)
        val finished = focus.command("finish", "finish:${started.id}", started.id, started.revision)

        assertEquals("finished", finished.status)
        assertEquals("todo", todos.task(task.id)?.status)
    }

    private suspend fun create(key: String) = todos.saveTask(
        TodoTask(ownerKey = focus.ownerKey, title = "专注任务", scheduledDay = LocalDate.now().toEpochDay()), key,
    )

    private suspend fun start(task: TodoTask) = FocusWidget.startForTask(
        focus, task.id, task.revision, 5, "widget-start:${task.id}:${task.revision}",
    )
}
