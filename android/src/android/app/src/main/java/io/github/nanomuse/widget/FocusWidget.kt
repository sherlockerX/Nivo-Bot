package io.github.nanomuse.widget

import android.app.PendingIntent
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
import io.github.nanomuse.focus.lock.LockController
import io.github.nanomuse.focus.lock.LockPermissions
import io.github.nanomuse.focus.lock.LockRuntime
import io.github.nanomuse.focus.lock.LockStore
import io.github.nanomuse.ui.focus.FocusUi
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
    private const val FORCED = "forced"
    private const val FORCED_OWNER = "forced_owner"
    private const val PAGE = "page"
    private const val START_TOKEN = "start_token"
    const val DURATION_PICKER = -2
    const val START_LOCKED = "start-locked"

    /** 取当前会话时复用原有到期结算，不重复调度闹钟。 */
    suspend fun render(context: Context, id: Int, owner: String, intent: Intent?): RemoteViews {
        val store = FocusStore.get(context)
        check(owner == TodoWidgetActions.ownerToken(store.ownerKey))
        val prefs = WidgetLinks.prefs(context, WidgetTarget.FOCUS, id)
        if (intent != null) handle(context, store, prefs, intent)
        val active = store.widgetSession()
        val view = FocusCard(context, id, owner)
        if (active != null) {
            clearDraft(prefs)
            val row = active.row
            val guardReady = !active.isLocked || (LockRuntime.state.value?.run?.sessionId == row.id &&
                LockRuntime.remaining(context) > 0L && LockPermissions.read(context).isReady)
            return view.running(row, store.currentElapsed(row), active.isLocked, guardReady = guardReady)
        }
        val page = prefs.getInt(PAGE, -1)
        val minutes = minutes(prefs)
        if (page == DURATION_PICKER) return view.durations(minutes)
        val today = LocalDate.now().toEpochDay()
        val rows = store.transaction { store.database.todoDao().widgetTasks(store.ownerKey, today) }
        val tasks = TodoWidgetRules.select(rows, today, false).tasks
        if (page >= 0 && tasks.isNotEmpty()) return view.picker(tasks, page)
        val previous = prefs.getString(TASK, null)
        val selected = tasks.firstOrNull { it.id == previous } ?: tasks.firstOrNull()
        val token = prefs.getString(START_TOKEN, null)?.takeIf { selected?.id == previous }
            ?: UUID.randomUUID().toString()
        prefs.edit {
            if (selected?.id != previous) {
                remove(FORCED)
                remove(FORCED_OWNER)
            }
            putString(TASK, selected?.id)
            putString(START_TOKEN, token)
            remove(PAGE)
        }
        return view.ready(selected, minutes, token, isForced(prefs, owner), LockPermissions.read(context).isReady)
    }

    private fun clearDraft(prefs: SharedPreferences) {
        if (!prefs.contains(PAGE) && !prefs.contains(START_TOKEN) && !prefs.contains(FORCED)) return
        prefs.edit {
            remove(PAGE)
            remove(START_TOKEN)
            remove(FORCED)
            remove(FORCED_OWNER)
        }
    }

    private fun minutes(prefs: SharedPreferences) = FocusWidgetRules.normalizeMinutes(
        prefs.getInt(MINUTES, FocusWidgetRules.DEFAULT_MINUTES),
    )

    private fun isForced(prefs: SharedPreferences, owner: String) =
        prefs.getBoolean(FORCED, false) && prefs.getString(FORCED_OWNER, null) == owner

    /** 连点读取刚保存的时长，改变设置时立即撤销旧开始请求。 */
    internal suspend fun handle(context: Context, store: FocusStore, prefs: SharedPreferences, intent: Intent) {
        val parts = intent.data?.pathSegments?.drop(1) ?: return
        val action = intent.action ?: return
        try {
            when (action) {
                "focus.page" -> prefs.edit {
                    putInt(PAGE, parts.single().toInt())
                    remove(START_TOKEN)
                }
                "focus.pick" -> prefs.edit {
                    if (prefs.getInt(PAGE, -1) < 0) return
                    val taskId = parts.single()
                    if (taskId != prefs.getString(TASK, null)) {
                        remove(FORCED)
                        remove(FORCED_OWNER)
                    }
                    putString(TASK, taskId)
                    remove(PAGE)
                    remove(START_TOKEN)
                }
                "focus.duration.increase", "focus.duration.decrease", "focus.minutes", "focus.preset" ->
                    changeDuration(prefs, action, parts)
                "focus.lock" -> selectLock(context, store, prefs, parts)
                "focus.start" -> startOrdinary(context, store, prefs, parts)
                "focus.pause", "focus.resume" -> {
                    val operation = action.substringAfter('.')
                    store.command(operation, "widget:$operation:${parts[0]}:${parts[1]}", parts[0], parts[1].toLong())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            showError(context, failure)
        }
    }

    private fun changeDuration(prefs: SharedPreferences, action: String, parts: List<String>) {
        val current = minutes(prefs)
        val next = when (action) {
            "focus.minutes" -> FocusWidgetRules.legacyNext(current)
            "focus.preset" -> {
                if (prefs.getInt(PAGE, -1) != DURATION_PICKER) return
                parts.single().toInt().also { require(it in FocusWidgetRules.presets) }
            }
            else -> FocusWidgetRules.adjustMinutes(current, if (action == "focus.duration.increase") 1 else -1)
        }
        prefs.edit {
            putInt(MINUTES, next)
            remove(PAGE)
            if (current != next) remove(START_TOKEN)
        }
    }

    private fun selectLock(context: Context, store: FocusStore, prefs: SharedPreferences, parts: List<String>) {
        if (parts.size != 2 || parts[1] != prefs.getString(START_TOKEN, null)) return
        val enabled = parts.first().toBooleanStrict()
        if (enabled) check(LockPermissions.read(context).isReady) { "lock_permissions_required" }
        prefs.edit {
            putBoolean(FORCED, enabled)
            putString(FORCED_OWNER, if (enabled) TodoWidgetActions.ownerToken(store.ownerKey) else null)
            remove(START_TOKEN)
        }
    }

    /** 四段参数只代表旧版普通计时。强制启动必须由桌面显式打开前台页。 */
    private suspend fun startOrdinary(context: Context, store: FocusStore, prefs: SharedPreferences, parts: List<String>) {
        if (parts.size != 4 && !(parts.size == 5 && parts[4] == "false")) return
        val (id, revision, duration, token) = parts
        if (!matches(prefs, store, id, duration, token, false)) return
        val saved = startForTask(store, id, revision.toLong(), duration.toInt(), token)
        prefs.edit { remove(START_TOKEN) }
        bindBackground(context, store, saved.id)
    }

    private fun matches(prefs: SharedPreferences, store: FocusStore, taskId: String, duration: String,
        token: String, forced: Boolean): Boolean =
        token.isNotBlank() && token == prefs.getString(START_TOKEN, null) && taskId == prefs.getString(TASK, null) &&
            duration.toIntOrNull() == minutes(prefs) && forced == isForced(prefs, TodoWidgetActions.ownerToken(store.ownerKey))

    /** 前台入口只执行已验证卡片的本次选择。启动时再核对系统授权和事务内的任务版本。 */
    suspend fun startLocked(context: Context, launch: WidgetLaunch) {
        if (launch.target != WidgetTarget.FOCUS || launch.widgetId <= 0 || launch.parts.size != 5 ||
            launch.parts.first() != START_LOCKED) return
        try {
            val store = FocusStore.get(context)
            if (launch.owner != TodoWidgetActions.ownerToken(store.ownerKey)) return
            val prefs = WidgetLinks.prefs(context, WidgetTarget.FOCUS, launch.widgetId)
            val (id, revision, duration, token) = launch.parts.drop(1)
            check(matches(prefs, store, id, duration, token, true)) { "stale_task_revision" }
            prefs.edit { remove(START_TOKEN) }
            val locks = LockStore(context, store.database, store.ownerKey, store.ownerEpoch)
            LockController.startManual(context, title = "", taskId = id, durationMs = duration.toLong() * 60_000L,
                expectedTaskRevision = revision.toLong(), store = locks) { sessionId ->
                bindBackground(context, store, sessionId)
            }
            clearDraft(prefs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure.message == "lock_permissions_required") FocusUi.view.value = "lock-permissions"
            showError(context, failure)
        }
    }

    private suspend fun showError(context: Context, failure: Exception) {
        val message = when (failure.message) {
            "lock_permissions_required" -> R.string.nm_lock_not_ready
            "lock_dialer_required" -> R.string.nm_lock_dialer_required
            "stale_task_revision", "task_not_found" -> R.string.nm_todo_refresh_selection
            "active_session_exists", "focus_locked" -> R.string.nm_lock_running
            else -> R.string.nm_focus_error
        }
        withContext(Dispatchers.Main) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }

    private suspend fun bindBackground(context: Context, store: FocusStore, sessionId: String) {
        try {
            FocusBackdropStore(context, store.ownerKey, store.ownerEpoch).bind(sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 背景不可用时沿用默认图，已经提交的计时仍有效。
        }
    }

    /** 在开表的同一事务里核对原待办，拒绝已经完成、删除或改过的任务。 */
    suspend fun startForTask(store: FocusStore, taskId: String, revision: Long, minutes: Int, token: String): FocusSession =
        store.command("start", "widget:start:$token", taskId = taskId, minutes = minutes) {
            val task = checkNotNull(store.database.todoDao().task(store.ownerKey, taskId)) { "task_not_found" }
            check(task.deletedAt == null && task.status != "done" && task.revision == revision) { "stale_task_revision" }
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

    /** 每次都重设点击目标和样式，兼容桌面复用上一次运行中的视图。 */
    fun ready(task: WidgetTask?, minutes: Int, token: String, forced: Boolean, lockReady: Boolean) = base().apply {
        val setup = WidgetLinks.open(context, id, owner, WidgetTarget.FOCUS, "lock-permissions")
        val create by lazy { TodoWidgetActions.open(context, id, owner, isNew = true) }
        setTextViewText(R.id.focus_open, context.getString(R.string.nm_focus_title))
        setTextViewText(R.id.focus_task, task?.title ?: context.getString(R.string.nm_todo_new_task))
        setTextViewText(R.id.focus_switch, if (task == null) "+" else "⌄")
        setContentDescription(R.id.focus_pick, if (task == null) context.getString(R.string.nm_todo_new_task)
            else context.getString(R.string.nm_focus_choose_task) + " · " + task.title)
        setOnClickPendingIntent(R.id.focus_pick, if (task == null) create else command("page", "0"))
        setTextViewText(R.id.focus_time, context.getString(R.string.nm_focus_minutes, minutes))
        setContentDescription(R.id.focus_time, context.getString(R.string.nm_widget_duration, minutes))
        setOnClickPendingIntent(R.id.focus_time, command("page", FocusWidget.DURATION_PICKER.toString()))
        setViewVisibility(R.id.focus_duration_label, View.GONE)
        step(R.id.focus_decrease, "decrease", minutes > FocusWidgetRules.MIN_MINUTES)
        step(R.id.focus_increase, "increase", minutes < FocusWidgetRules.MAX_MINUTES)
        val state = when {
            forced && !lockReady -> R.string.nm_widget_focus_lock_attention
            forced -> R.string.nm_widget_focus_lock_on
            else -> R.string.nm_widget_focus_lock_off
        }
        // 已选锁机后若权限被撤回，仍可点锁图标取消本次选择，主按钮只引导重新授权。
        val lockAction = when {
            !lockReady && !forced -> setup
            task == null -> create
            else -> command("lock", (!forced).toString(), token)
        }
        lockState(state, forced && lockReady, lockAction, canToggle = task != null && (lockReady || forced),
            detailAction = if (task == null && lockReady) R.string.nm_todo_new_task else null)
        when {
            task == null -> primary(R.string.nm_todo_add, create)
            forced && !lockReady -> primary(R.string.nm_widget_focus_setup, setup)
            forced -> primary(R.string.nm_widget_focus_start_locked, WidgetLinks.open(context, id, owner,
                WidgetTarget.FOCUS, FocusWidget.START_LOCKED, task.id, task.revision.toString(), minutes.toString(), token))
            else -> primary(R.string.nm_focus_start, command("start", task.id, task.revision.toString(),
                minutes.toString(), token))
        }
    }

    private fun RemoteViews.step(view: Int, direction: String, isEnabled: Boolean) {
        setViewVisibility(view, View.VISIBLE)
        setOnClickPendingIntent(view, command("duration.$direction"))
        setBoolean(view, "setEnabled", isEnabled)
        setTextColor(view, context.getColor(if (isEnabled) R.color.nm_widget_blue else R.color.nm_widget_ring))
    }

    private fun RemoteViews.lockState(
        label: Int,
        isLocked: Boolean,
        action: PendingIntent,
        canToggle: Boolean = false,
        detailAction: Int? = null,
    ) {
        val state = context.getString(label)
        val description = when {
            canToggle -> {
                val next = if (isLocked || label == R.string.nm_widget_focus_lock_attention)
                    R.string.nm_widget_focus_lock_off else R.string.nm_widget_focus_lock_on
                state + " → " + context.getString(next)
            }
            detailAction != null -> state + " · " + context.getString(detailAction)
            label == R.string.nm_widget_focus_lock_off ->
                state + " · " + context.getString(R.string.nm_widget_focus_lock_setup)
            else -> state
        }
        val needsSetup = !canToggle && detailAction == null && label == R.string.nm_widget_focus_lock_off
        val visibleState = if (needsSetup) state + "\n" + context.getString(R.string.nm_widget_focus_setup) else state
        setTextViewText(R.id.focus_lock_state, visibleState)
        setContentDescription(R.id.focus_lock, description)
        setImageViewResource(R.id.focus_lock_icon, if (isLocked) R.drawable.nm_widget_lock else R.drawable.nm_widget_unlock)
        setInt(R.id.focus_lock, "setBackgroundResource", if (isLocked) R.drawable.nm_widget_lock_selected else R.drawable.nm_widget_stepper)
        val tint = when {
            label == R.string.nm_widget_focus_lock_attention -> R.color.nm_widget_late
            isLocked -> R.color.nm_widget_blue
            else -> R.color.nm_widget_muted
        }
        setTextColor(R.id.focus_lock_state, context.getColor(tint))
        setOnClickPendingIntent(R.id.focus_lock, action)
    }

    private fun RemoteViews.primary(label: Int, action: PendingIntent) {
        setTextViewText(R.id.focus_primary, context.getString(label))
        setOnClickPendingIntent(R.id.focus_primary, action)
    }

    /** 锁机账本决定可用操作，守护连接决定能否显示正在锁机。 */
    fun running(
        row: FocusSession,
        elapsed: Long,
        locked: Boolean,
        canScheduleExact: Boolean = FocusAlarm.canScheduleExact(context),
        wallTime: Long = System.currentTimeMillis(),
        guardReady: Boolean = true,
    ) = base().apply {
        val paused = row.status == "paused"
        val status = when {
            paused -> R.string.nm_focus_live_paused
            row.mode == "break" -> R.string.nm_focus_live_break
            else -> R.string.nm_focus_live_focusing
        }
        setTextViewText(R.id.focus_open, context.getString(status))
        setTextViewText(R.id.focus_task, row.title)
        setTextViewText(R.id.focus_switch, "›")
        setContentDescription(R.id.focus_pick, row.title)
        setOnClickPendingIntent(R.id.focus_pick, open)
        val label = when {
            row.mode == "stopwatch" -> R.string.nm_focus_stopwatch
            !paused && !canScheduleExact && elapsed < row.targetMs -> null
            else -> R.string.nm_widget_focus_remaining_label
        }
        setViewVisibility(R.id.focus_duration_label, if (label == null) View.GONE else View.VISIBLE)
        if (label != null) setTextViewText(R.id.focus_duration_label, context.getString(label))
        setViewVisibility(R.id.focus_decrease, View.GONE)
        setViewVisibility(R.id.focus_increase, View.GONE)
        val state = when {
            !locked -> R.string.nm_widget_focus_phone_available
            guardReady -> R.string.nm_widget_focus_lock_active
            else -> R.string.nm_widget_focus_lock_attention
        }
        lockState(state, locked && guardReady, open, detailAction = R.string.nm_widget_focus_view)
        clock(row, elapsed, canScheduleExact, wallTime)
        when {
            locked -> primary(R.string.nm_widget_focus_view, open)
            paused -> primary(R.string.nm_focus_resume, command("resume", row.id, row.revision.toString()))
            else -> primary(R.string.nm_focus_pause, command("pause", row.id, row.revision.toString()))
        }
    }

    private fun RemoteViews.clock(row: FocusSession, elapsed: Long, canScheduleExact: Boolean, wallTime: Long) {
        val countdown = row.mode != "stopwatch"
        val time = if (countdown) (row.targetMs - elapsed).coerceAtLeast(0) else elapsed
        val running = row.status == "running" && (!countdown || time > 0)
        val fixedEndTime = running && countdown && !canScheduleExact
        val displayTime = if (fixedEndTime) {
            val end = DateFormat.getTimeFormat(context).format(Date(wallTime + time))
            context.getString(R.string.nm_focus_live_ends, end)
        } else formatFocusDuration(time)
        setTextViewText(R.id.focus_time, displayTime)
        setContentDescription(R.id.focus_time, displayTime)
        setOnClickPendingIntent(R.id.focus_time, open)
        if (running && !fixedEndTime) {
            setViewVisibility(R.id.focus_time, View.GONE)
            setViewVisibility(R.id.focus_clock, View.VISIBLE)
            setChronometerCountDown(R.id.focus_clock, countdown)
            val now = SystemClock.elapsedRealtime()
            setChronometer(R.id.focus_clock, if (countdown) now + time else now - time, null, true)
        }
    }

    /** 点数字后就地选择常用时长，返回时保留已有选择。 */
    fun durations(minutes: Int) = RemoteViews(context.packageName, R.layout.nm_focus_widget_durations).apply {
        val cells = listOf(R.id.focus_preset_1, R.id.focus_preset_2, R.id.focus_preset_3,
            R.id.focus_preset_4, R.id.focus_preset_5, R.id.focus_preset_6, R.id.focus_preset_7, R.id.focus_preset_8)
        setTextViewText(R.id.focus_duration_title, context.getString(R.string.nm_widget_focus_choose_duration, minutes))
        cells.zip(FocusWidgetRules.presets).forEach { (cell, value) ->
            val selected = value == minutes
            setTextViewText(cell, value.toString())
            setContentDescription(cell, context.getString(R.string.nm_focus_minutes, value))
            setTextColor(cell, context.getColor(if (selected) R.color.nm_widget_paper else R.color.nm_widget_ink))
            setInt(cell, "setBackgroundResource", if (selected) R.drawable.nm_widget_button else R.drawable.nm_widget_stepper)
            setOnClickPendingIntent(cell, command("preset", value.toString()))
        }
        setOnClickPendingIntent(R.id.focus_cancel, command("page", "-1"))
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
