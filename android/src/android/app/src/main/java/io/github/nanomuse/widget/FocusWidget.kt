package io.github.nanomuse.widget

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.edit
import com.openminis.app.R
import io.github.nanomuse.focus.FocusAlarm
import io.github.nanomuse.focus.FocusBackdropStore
import io.github.nanomuse.focus.FocusSession
import io.github.nanomuse.focus.FocusStore
import io.github.nanomuse.todo.widget.TodoWidgetActions
import io.github.nanomuse.todo.widget.TodoWidgetRules
import io.github.nanomuse.todo.widget.WidgetTask
import io.github.nanomuse.ui.focus.formatFocusDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Date
import java.util.UUID

/** 组件只负责选项和点击，专注事实和锁机限制由原有事务统一处理。 */
internal object FocusWidget {
    private const val TASK = "task"
    private const val MINUTES = "minutes"
    private const val PAGE = "page"
    private const val START_TOKEN = "start_token"
    private val presets = listOf(5, 25, 45, 60)

    /** 取当前会话时复用原有到期结算，不重复调度闹钟。 */
    suspend fun render(context: Context, id: Int, owner: String, intent: Intent?): RemoteViews {
        val store = FocusStore.get(context)
        check(owner == TodoWidgetActions.ownerToken(store.ownerKey))
        val prefs = WidgetLinks.prefs(context, WidgetTarget.FOCUS, id)
        if (intent != null) handle(context, store, prefs, intent)
        val active = store.widgetSession()
        val view = FocusCard(context, id, owner)
        if (active != null) {
            prefs.edit { remove(PAGE); remove(START_TOKEN) }
            val locked = store.transaction { store.database.lockDao().activeForSession(store.ownerKey, active.id) != null }
            return view.running(active, store.currentElapsed(active), locked)
        }
        val today = LocalDate.now().toEpochDay()
        val rows = store.transaction { store.database.todoDao().widgetTasks(store.ownerKey, today) }
        val tasks = TodoWidgetRules.select(rows, today, false).tasks
        val page = prefs.getInt(PAGE, -1)
        if (page >= 0 && tasks.isNotEmpty()) return view.picker(tasks, page)
        val selected = tasks.firstOrNull { it.id == prefs.getString(TASK, null) } ?: tasks.firstOrNull()
        val minutes = prefs.getInt(MINUTES, 25).takeIf { it in presets } ?: 25
        val token = prefs.getString(START_TOKEN, null) ?: UUID.randomUUID().toString()
        prefs.edit { putString(TASK, selected?.id); putString(START_TOKEN, token); remove(PAGE) }
        return view.ready(selected, minutes, token)
    }

    /** 同类组件的点击已由QuickWidgets串行化，连点只读取该组件最新的选择。 */
    internal suspend fun handle(context: Context, store: FocusStore, prefs: SharedPreferences, intent: Intent) {
        val parts = intent.data?.pathSegments?.drop(1) ?: return
        try {
            when (intent.action) {
                "focus.page" -> prefs.edit { putInt(PAGE, parts.single().toInt()) }
                "focus.pick" -> prefs.edit { putString(TASK, parts.single()); remove(PAGE); remove(START_TOKEN) }
                "focus.minutes" -> prefs.edit {
                    val selected = prefs.getInt(MINUTES, 25).takeIf { it in presets } ?: 25
                    val index = presets.indexOf(selected)
                    putInt(MINUTES, presets[(index + 1) % presets.size])
                    remove(START_TOKEN)
                }
                "focus.start" -> start(context, store, prefs, parts)
                "focus.pause", "focus.resume" -> {
                    val action = intent.action.orEmpty().substringAfter('.')
                    store.command(action, "widget:$action:${parts[0]}:${parts[1]}", parts[0], parts[1].toLong())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val message = if (intent.action == "focus.start") R.string.nm_todo_refresh_selection else R.string.nm_focus_error
            withContext(Dispatchers.Main) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private suspend fun start(context: Context, store: FocusStore, prefs: SharedPreferences, parts: List<String>) {
        val (taskId, revision, duration, token) = parts
        if (token != prefs.getString(START_TOKEN, null)) return
        check(taskId == prefs.getString(TASK, null) && duration.toInt() in presets)
        val saved = startForTask(store, taskId, revision.toLong(), duration.toInt(), token)
        prefs.edit { remove(START_TOKEN) }
        try {
            FocusBackdropStore(context, store.ownerKey, store.ownerEpoch).bind(saved.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 背景不可用时沿用专注页默认图，已提交的计时仍有效。
        }
    }

    /** 在开表的同一事务里核对原待办，拒绝已经完成、删除或改过的任务。 */
    suspend fun startForTask(store: FocusStore, taskId: String, revision: Long, minutes: Int, token: String): FocusSession =
        store.command("start", "widget:start:$token", taskId = taskId, minutes = minutes) {
            val task = checkNotNull(store.database.todoDao().task(store.ownerKey, taskId))
            check(task.deletedAt == null && task.status != "done" && task.revision == revision)
        }
}

/** 计时由桌面宿主绘制，暂停显示静态数字，避免后台轮询。 */
internal class FocusCard(private val context: Context, private val id: Int, private val owner: String) {
    private val open = WidgetLinks.open(context, id, owner, WidgetTarget.FOCUS)
    private fun command(action: String, vararg parts: String) = WidgetLinks.command(context, id, "focus.$action", owner, *parts)

    private fun base() = RemoteViews(context.packageName, R.layout.nm_focus_widget).apply {
        setOnClickPendingIntent(R.id.focus_open, open)
        setOnClickPendingIntent(R.id.focus_clock, open)
        setViewVisibility(R.id.focus_clock, View.GONE)
        setViewVisibility(R.id.focus_time, View.VISIBLE)
        setChronometer(R.id.focus_clock, 0, null, false)
    }

    /** 组件没有可用待办时，直接进入当天的新建编辑器。 */
    fun ready(task: WidgetTask?, minutes: Int, token: String) = base().apply {
        val newTask = TodoWidgetActions.open(context, id, owner, isNew = true)
        setTextViewText(R.id.focus_open, context.getString(R.string.nm_focus_title))
        setTextViewText(R.id.focus_task, task?.title ?: context.getString(R.string.nm_todo_no_tasks))
        setTextViewText(R.id.focus_switch, if (task == null) "+" else "⌄")
        setContentDescription(R.id.focus_pick, context.getString(if (task == null) R.string.nm_todo_new_task else R.string.nm_focus_choose_task))
        setOnClickPendingIntent(R.id.focus_pick, if (task == null) newTask else command("page", "0"))
        setTextViewText(R.id.focus_time, formatFocusDuration(minutes * 60_000L))
        setContentDescription(R.id.focus_time, context.getString(R.string.nm_widget_duration, minutes))
        setOnClickPendingIntent(R.id.focus_time, command("minutes", minutes.toString()))
        setViewVisibility(R.id.focus_duration_hint, View.VISIBLE)
        setContentDescription(R.id.focus_duration_hint, context.getString(R.string.nm_widget_duration, minutes))
        setOnClickPendingIntent(R.id.focus_duration_hint, command("minutes", minutes.toString()))
        setTextViewText(R.id.focus_primary, context.getString(if (task == null) R.string.nm_todo_add else R.string.nm_focus_start))
        setOnClickPendingIntent(R.id.focus_primary, if (task == null) newTask else
            command("start", task.id, task.revision.toString(), minutes.toString(), token))
    }

    /** 运行和暂停共用会话ID与原修订号，锁机只提供查看入口。 */
    fun running(
        row: FocusSession,
        elapsed: Long,
        locked: Boolean,
        canScheduleExact: Boolean = FocusAlarm.canScheduleExact(context),
        wallTime: Long = System.currentTimeMillis(),
    ) = base().apply {
        val paused = row.status == "paused"
        val countdown = row.mode != "stopwatch"
        val time = if (countdown) (row.targetMs - elapsed).coerceAtLeast(0) else elapsed
        val fixedEndTime = !paused && countdown && !canScheduleExact && time > 0L
        val shouldRunClock = !paused && !fixedEndTime && (row.mode == "stopwatch" || time > 0L)
        val status = when {
            locked -> R.string.nm_lock_title
            paused -> R.string.nm_focus_live_paused
            row.mode == "break" -> R.string.nm_focus_live_break
            else -> R.string.nm_focus_live_focusing
        }
        setTextViewText(R.id.focus_open, context.getString(status))
        setTextViewText(R.id.focus_task, row.title)
        setTextViewText(R.id.focus_switch, "›")
        setContentDescription(R.id.focus_pick, row.title)
        setOnClickPendingIntent(R.id.focus_pick, open)
        val displayTime = if (fixedEndTime) {
            context.getString(
                R.string.nm_focus_live_ends,
                DateFormat.getTimeFormat(context).format(Date(wallTime + time)),
            )
        } else formatFocusDuration(time)
        setTextViewText(R.id.focus_time, displayTime)
        setContentDescription(R.id.focus_time, displayTime)
        setViewVisibility(R.id.focus_duration_hint, View.GONE)
        setOnClickPendingIntent(R.id.focus_time, open)
        if (shouldRunClock) {
            setViewVisibility(R.id.focus_time, View.GONE)
            setViewVisibility(R.id.focus_clock, View.VISIBLE)
            setChronometerCountDown(R.id.focus_clock, countdown)
            val now = SystemClock.elapsedRealtime()
            setChronometer(R.id.focus_clock, if (countdown) now + time else now - time, null, true)
        }
        val label = when {
            locked -> R.string.nm_images_view_details
            paused -> R.string.nm_focus_resume
            else -> R.string.nm_focus_pause
        }
        setTextViewText(R.id.focus_primary, context.getString(label))
        setOnClickPendingIntent(R.id.focus_primary, if (locked) open else
            command(if (paused) "resume" else "pause", row.id, row.revision.toString()))
    }

    /** 在桌面原位置展开待办，点击页码循环翻页。 */
    fun picker(tasks: List<WidgetTask>, index: Int): RemoteViews {
        val page = TodoWidgetRules.page(tasks, 2, index)
        return RemoteViews(context.packageName, R.layout.nm_focus_widget_picker).apply {
            setOnClickPendingIntent(R.id.focus_cancel, command("page", "-1"))
            setTextViewText(R.id.focus_next, "${page.index + 1}/${page.pages} ›")
            setViewVisibility(R.id.focus_next, if (page.pages > 1) View.VISIBLE else View.GONE)
            setOnClickPendingIntent(R.id.focus_next, command("page", page.next.toString()))
            setContentDescription(R.id.focus_next, context.getString(R.string.nm_todo_widget_next, page.index + 1, page.pages))
            setViewVisibility(R.id.focus_second, if (page.rows.size > 1) View.VISIBLE else View.INVISIBLE)
            page.rows.forEachIndexed { position, task ->
                val cell = if (position == 0) R.id.focus_first else R.id.focus_second
                setTextViewText(cell, task.title)
                setOnClickPendingIntent(cell, command("pick", task.id))
            }
        }
    }
}
