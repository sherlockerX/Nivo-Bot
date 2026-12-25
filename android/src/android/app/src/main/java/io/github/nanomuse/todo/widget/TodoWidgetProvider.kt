package io.github.nanomuse.todo.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.edit
import androidx.room.InvalidationTracker
import com.openminis.app.R
import io.github.nanomuse.mosaic.MosaicDatabase
import io.github.nanomuse.todo.TodoConflictException
import io.github.nanomuse.todo.TodoStore
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

/** 桌面广播按次持有进程，读取和写入都在后台完成。 */
class TodoWidgetProvider : AppWidgetProvider() {
    /** 系统事件与组件按钮统一排队，避免刷新覆盖刚提交的状态。 */
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        TodoWidgetRefresh.receive(context.applicationContext, intent) { result.finish() }
    }
}

/** 每个组件只保存筛选与页码。移除时清理，系统恢复时迁移到新编号。 */
private class WidgetInstances(private val context: Context, private val manager: AppWidgetManager) {
    private val prefs = context.getSharedPreferences("nm_todo_widgets", Context.MODE_PRIVATE)
    private var nextId: Int? = null

    fun handleLifecycle(intent: Intent) {
        val old = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS) ?: intArrayOf()
        val restored = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf()
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_DISABLED -> prefs.edit { clear() }
            AppWidgetManager.ACTION_APPWIDGET_DELETED -> remove(intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
            AppWidgetManager.ACTION_APPWIDGET_RESTORED -> old.zip(restored).forEach { (before, after) ->
                prefs.edit { putBoolean("today:$after", prefs.getBoolean("today:$before", false)) }
                if (before != after) remove(before)
            }
        }
    }

    private fun remove(id: Int) {
        prefs.edit { remove("today:$id"); remove("page:$id") }
        TodoWidgetActions.clearInstance(context, id)
    }

    suspend fun handleAction(id: Int, intent: Intent, store: TodoStore) {
        val path = intent.data?.pathSegments ?: return
        if (path.firstOrNull() != TodoWidgetActions.ownerToken(store.ownerKey)) return
        when (intent.action) {
            TodoWidgetActions.FILTER -> prefs.edit {
                putBoolean("today:$id", !prefs.getBoolean("today:$id", false))
                remove("page:$id")
            }
            TodoWidgetActions.NEXT -> nextId = id
            TodoWidgetActions.COMPLETE -> try {
                TodoWidgetActions.complete(store, path)
            } catch (_: TodoConflictException) {
                withContext(Dispatchers.Main) { Toast.makeText(context, R.string.nm_todo_refresh_selection, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    /** Android将横屏的最小高度与竖屏的最大高度一并交付，桌面旋转时由系统选择视图。 */
    private fun displays(id: Int): Pair<WidgetDisplay, WidgetDisplay> {
        val options = manager.getAppWidgetOptions(id)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
        val base = WidgetDisplay(id, prefs.getBoolean("today:$id", false), prefs.getInt("page:$id", 0), height, width)
        val portrait = base.copy(height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height).coerceAtLeast(height))
        val landscape = base.copy(width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width).coerceAtLeast(width))
        return portrait to landscape
    }

    /** 多个组件共用一个快照，发布前再核对身份，不持锁执行排序。 */
    suspend fun publish(ids: IntArray, store: TodoStore) {
        val today = LocalDate.now().toEpochDay()
        val tasks = store.withOwner { store.dao.widgetTasks(store.ownerKey, today) }
        val views = TodoWidgetViews(context, TodoWidgetActions.ownerToken(store.ownerKey), today)
        val selections = mutableMapOf<Boolean, WidgetSelection>()
        for (id in ids) {
            val (portrait, landscape) = displays(id)
            val display = if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) landscape else portrait
            val selection = selections.getOrPut(display.todayOnly) { TodoWidgetRules.select(tasks, today, display.todayOnly) }
            val capacity = TodoWidgetRules.capacity(display.height)
            val current = TodoWidgetRules.page(selection.tasks, capacity, display.page)
            val index = if (id == nextId) current.next else current.index
            fun layout(size: WidgetDisplay): RemoteViews {
                val page = TodoWidgetRules.page(selection.tasks, TodoWidgetRules.capacity(size.height), index)
                return views.render(size, page, selection.tasks.size, selection.completedToday)
            }
            val rendered = if (portrait == landscape) layout(display) else RemoteViews(layout(landscape), layout(portrait))
            store.withOwner { manager.updateAppWidget(id, rendered) }
            if (index != display.page) prefs.edit { putInt("page:$id", index) }
        }
    }
}

/** 同一批任务只查一次，手动编辑、聊天和每日碎片提交后共享刷新。 */
internal object TodoWidgetRefresh {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val pending = AtomicBoolean(false)

    /** 跨模块写入都以Room提交为准，合并批量导入产生的多次通知。 */
    fun observe(context: Context, database: MosaicDatabase) {
        scope.launch {
            database.invalidationTracker.addObserver(object : InvalidationTracker.Observer("todo_tasks") {
                override fun onInvalidated(tables: Set<String>) = request(context)
            })
            request(context)
        }
    }

    /** 在数据库写入结束后读，避免在事务回调里争用账号锁。 */
    fun request(context: Context) {
        if (!pending.compareAndSet(false, true)) return
        scope.launch {
            delay(150)
            pending.set(false)
            update(context, Intent())
        }
    }

    /** 限制等待时间，确保桌面广播能结束。 */
    fun receive(context: Context, intent: Intent, finish: () -> Unit) {
        scope.launch {
            try { withTimeoutOrNull(8_000L) { update(context, intent) } }
            finally { finish() }
        }
    }

    private suspend fun update(context: Context, intent: Intent) = mutex.withLock {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, TodoWidgetProvider::class.java))
        val widgets = WidgetInstances(context, manager)
        widgets.handleLifecycle(intent)
        if (ids.isEmpty()) return@withLock
        try {
            val store = TodoStore.get(context)
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
            if (id in ids) widgets.handleAction(id, intent, store)
            widgets.publish(ids, store)
        } catch (error: Exception) {
            if (error is CancellationException && !currentCoroutineContext().isActive) throw error
            clear(context)
        }
    }

    /** 身份切换时立即清掉桌面缓存，不等待下一次定时刷新。 */
    fun clear(context: Context) {
        TodoWidgetActions.destination.value = null
        val manager = AppWidgetManager.getInstance(context)
        val views = TodoWidgetViews(context, "", LocalDate.now().toEpochDay())
        manager.getAppWidgetIds(ComponentName(context, TodoWidgetProvider::class.java)).forEach { id ->
            TodoWidgetActions.clearInstance(context, id)
            runCatching { manager.updateAppWidget(id, views.unavailable(id)) }
        }
    }
}
