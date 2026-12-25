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
import io.github.nanomuse.focus.lock.LockStore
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
import kotlin.math.roundToInt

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

    /** 验证桌面复用后按钮、提示和时长上下限都会更新，常用时长可被系统加载。 */
    @Test
    fun should_restoreControls_when_reusingLockedCardAndOpeningPresets() = runBlocking {
        val task = create("controls")
        val selected = database.todoDao().widgetTasks(focus.ownerKey, LocalDate.now().toEpochDay()).single()
        val row = start(task)
        val card = FocusCard(context, widgetId, TodoWidgetActions.ownerToken(focus.ownerKey))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val parent = LinearLayout(context)
            val display = card.running(row, 0L, locked = true, guardReady = false).apply(context, parent)
            val state = display.findViewById<TextView>(R.id.focus_lock_state)
            val primary = display.findViewById<TextView>(R.id.focus_primary)
            assertEquals(context.getString(R.string.nm_widget_focus_lock_attention), state.text.toString())
            assertEquals(context.getString(R.string.nm_widget_focus_view), primary.text.toString())
            card.running(row, 0L, locked = true, guardReady = true).reapply(context, display)
            assertEquals(context.getString(R.string.nm_widget_focus_lock_active), state.text.toString())
            card.ready(selected, 5, "first", forced = true, lockReady = true).reapply(context, display)
            assertEquals(context.getString(R.string.nm_widget_focus_start_locked), primary.text.toString())
            assertFalse(display.findViewById<View>(R.id.focus_decrease).isEnabled)
            assertTrue(display.findViewById<View>(R.id.focus_increase).isEnabled)
            card.ready(selected, 180, "second", forced = true, lockReady = false).reapply(context, display)
            assertEquals(context.getString(R.string.nm_widget_focus_setup), primary.text.toString())
            assertTrue(display.findViewById<View>(R.id.focus_decrease).isEnabled)
            assertFalse(display.findViewById<View>(R.id.focus_increase).isEnabled)
            card.ready(selected, 25, "third", forced = false, lockReady = false).reapply(context, display)
            assertEquals(context.getString(R.string.nm_focus_start), primary.text.toString())
            assertTrue(state.text.toString().contains(context.getString(R.string.nm_widget_focus_lock_off)))
            assertTrue(state.text.toString().contains(context.getString(R.string.nm_widget_focus_setup)))
            assertTrue(display.findViewById<View>(R.id.focus_lock).contentDescription.toString().contains(
                context.getString(R.string.nm_widget_focus_lock_setup), ignoreCase = true,
            ))
            card.running(row, 0L, locked = false, guardReady = false).reapply(context, display)
            assertTrue(display.findViewById<View>(R.id.focus_lock).contentDescription.toString().contains(
                context.getString(R.string.nm_widget_focus_view), ignoreCase = true,
            ))
            card.ready(selected, 25, "third", forced = false, lockReady = true).reapply(context, display)
            val presets = card.durations(45).apply(context, parent)
            assertEquals("180", presets.findViewById<TextView>(R.id.focus_preset_8).text.toString())
            assertTrue(presets.findViewById<View>(R.id.focus_cancel).hasOnClickListeners())
        }
    }

    /** 在组件允许的最小尺寸下实际加载两种布局，检查可见按钮的触摸区域。 */
    @Test
    fun should_keepTouchTargets_when_widgetIsAtMinimumSize() = runBlocking {
        create("small")
        val task = database.todoDao().widgetTasks(focus.ownerKey, LocalDate.now().toEpochDay()).single()
        val card = FocusCard(context, widgetId, TodoWidgetActions.ownerToken(focus.ownerKey))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val parent = LinearLayout(context)
            val display = card.ready(task, 180, "small", forced = false, lockReady = false).apply(context, parent)
            checkTargets(display, R.id.focus_open, R.id.focus_pick, R.id.focus_decrease, R.id.focus_increase,
                R.id.focus_time, R.id.focus_lock, R.id.focus_primary)
            card.ready(task, 180, "locked", forced = true, lockReady = true).reapply(context, display)
            checkTargets(display, R.id.focus_lock, R.id.focus_primary)
            val presets = card.durations(180).apply(context, parent)
            checkTargets(presets, R.id.focus_cancel, R.id.focus_preset_1, R.id.focus_preset_2,
                R.id.focus_preset_3, R.id.focus_preset_4, R.id.focus_preset_5, R.id.focus_preset_6,
                R.id.focus_preset_7, R.id.focus_preset_8)
        }
    }

    private fun checkTargets(display: View, vararg ids: Int) {
        val density = context.resources.displayMetrics.density
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).roundToInt(), View.MeasureSpec.EXACTLY)
        display.measure(exact(226), exact(160))
        display.layout(0, 0, display.measuredWidth, display.measuredHeight)
        val minimum = (48 * density).roundToInt()
        ids.forEach { id ->
            val button = display.findViewById<View>(id)
            val name = context.resources.getResourceEntryName(id)
            assertEquals(name, View.VISIBLE, button.visibility)
            assertTrue("$name: $button", button.width >= minimum && button.height >= minimum)
        }
        listOf(R.id.focus_primary, R.id.focus_lock_state).forEach { id ->
            val label = display.findViewById<TextView>(id) ?: return@forEach
            assertTrue(label.text.toString(), (0 until label.lineCount).all { label.layout.getEllipsisCount(it) == 0 })
        }
    }

    /** 更换任务保留分钟数，但不能把原任务的锁机选择带给新任务。 */
    @Test
    fun should_clearLockOnlyForNewTask_when_pickingTask() = runBlocking {
        val prefs = WidgetLinks.prefs(context, WidgetTarget.FOCUS, widgetId)
        prefs.edit().putString("task", "old").putInt("minutes", 45).putBoolean("forced", true)
            .putString("forced_owner", "owner").putInt("page", 0).commit()
        suspend fun pick(id: String) {
            FocusWidget.handle(context, focus, prefs, Intent("focus.pick", Uri.parse("nivo-widget://focus/owner/$id")))
        }
        pick("old")
        assertTrue(prefs.getBoolean("forced", false))
        pick("late")
        assertEquals("old", prefs.getString("task", null))
        prefs.edit().putInt("page", 0).commit()
        pick("new")
        assertEquals("new", prefs.getString("task", null))
        assertFalse(prefs.getBoolean("forced", false))
        assertNull(prefs.getString("forced_owner", null))
        assertEquals(45, prefs.getInt("minutes", 0))
    }

    /** 连续点按按最新值累加，取消或迟到的预设不改变已选时长。 */
    @Test
    fun should_keepLatestDuration_when_presetArrivesAfterCancel() = runBlocking {
        val prefs = WidgetLinks.prefs(context, WidgetTarget.FOCUS, widgetId)
        prefs.edit().putString("start_token", "old").putInt("minutes", 25).commit()
        suspend fun tap(action: String, argument: String = "") {
            val intent = Intent("focus.$action", Uri.parse("nivo-widget://focus/owner/$argument"))
            FocusWidget.handle(context, focus, prefs, intent)
        }
        repeat(3) { tap("duration.increase") }
        tap("duration.decrease")
        assertEquals(35, prefs.getInt("minutes", 0))
        assertNull(prefs.getString("start_token", null))
        tap("page", FocusWidget.DURATION_PICKER.toString())
        tap("page", "-1")
        tap("preset", "120")
        assertEquals(35, prefs.getInt("minutes", 0))
        tap("page", FocusWidget.DURATION_PICKER.toString())
        tap("preset", "180")
        tap("duration.increase")
        assertEquals(180, prefs.getInt("minutes", 0))
    }

    /** 旧卡片不能锁住已修改的任务，也不能结束另一个入口的暂停计时。 */
    @Test
    fun should_rejectLock_when_taskChangesOrAnotherTimerIsPaused() = runBlocking {
        val locks = LockStore(context, database, focus.ownerKey, focus.ownerEpoch)
        val old = create("lock")
        val edited = todos.saveTask(old.copy(title = "更新后的任务"), "lock-edit")
        suspend fun lock(task: TodoTask) = locks.start("", task.id, 300_000L, expectedTaskRevision = task.revision)
        assertEquals("stale_task_revision", runCatching { lock(old) }.exceptionOrNull()?.message)
        assertNull(focus.widgetSession())
        val row = start(edited)
        focus.command("pause", "pause-current", row.id, row.revision)
        assertEquals("active_session_exists", runCatching { lock(edited) }.exceptionOrNull()?.message)
        val current = requireNotNull(focus.widgetSession())
        assertFalse(current.isLocked)
        assertEquals("paused", current.row.status)
        assertEquals(row.id, current.row.id)
        assertTrue(locks.runs().isEmpty())
    }

    private suspend fun create(key: String) = todos.saveTask(
        TodoTask(ownerKey = focus.ownerKey, title = "专注任务", scheduledDay = LocalDate.now().toEpochDay()), key,
    )

    private suspend fun start(task: TodoTask) = FocusWidget.startForTask(
        focus, task.id, task.revision, 5, "widget-start:${task.id}:${task.revision}",
    )
}
