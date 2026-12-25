package io.github.nanomuse.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.room.InvalidationTracker
import com.openminis.app.R
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.coach.CoachCommandService
import io.github.nanomuse.mosaic.MosaicDatabase
import io.github.nanomuse.todo.widget.TodoWidgetActions
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** 每类组件使用独立的系统入口，广播处理结束前完成回写。 */
internal abstract class QuickWidgetProvider(private val target: WidgetTarget) : AppWidgetProvider() {
    /** 系统尺寸变化和桌面按钮共享同一刷新通道。 */
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        QuickWidgets.receive(context.applicationContext, target, intent) { result.finish() }
    }
}

/** 桌面专注计时入口。 */
internal class FocusWidgetProvider : QuickWidgetProvider(WidgetTarget.FOCUS)

/** 每日碎片快速记录入口。 */
internal class MosaicWidgetProvider : QuickWidgetProvider(WidgetTarget.MOSAIC)

/** 今日训练入口。 */
internal class CoachWidgetProvider : QuickWidgetProvider(WidgetTarget.COACH)

/** 只更新已固定的组件，单类串行处理，避免旧查询覆盖新操作。 */
internal object QuickWidgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val locks = WidgetTarget.entries.associateWith { Mutex() }
    private val scheduled = WidgetTarget.entries.associateWith { AtomicBoolean() }
    private var coachJob: Job? = null

    /** Room提交后再读取，兼容聊天工具、页面和通知写入。 */
    fun observe(context: Context, database: MosaicDatabase) {
        scope.launch {
            database.invalidationTracker.addObserver(object : InvalidationTracker.Observer(
                "focus_sessions", "focus_lock_runs", "todo_tasks", "entries"
            ) {
                override fun onInvalidated(tables: Set<String>) {
                    if ("entries" in tables) request(context, WidgetTarget.MOSAIC)
                    if (tables.any { it != "entries" }) request(context, WidgetTarget.FOCUS)
                }
            })
            request(context, WidgetTarget.FOCUS)
            request(context, WidgetTarget.MOSAIC)
        }
    }

    /** 教练档案保存在文件中，只订阅当前空间的已提交状态。 */
    @Synchronized fun observeCoach(context: Context, service: CoachCommandService) {
        coachJob?.cancel()
        coachJob = scope.launch { service.state.collect { request(context, WidgetTarget.COACH) } }
    }

    /** 恢复本地空间后重新查询三个模块。 */
    fun refreshAll(context: Context) = WidgetTarget.entries.forEach { request(context, it) }

    /** 同一次保存产生的多张表变更只触发一次刷新。 */
    fun request(context: Context, target: WidgetTarget) {
        val pending = scheduled.getValue(target)
        if (!pending.compareAndSet(false, true)) return
        scope.launch {
            delay(120)
            pending.set(false)
            update(context, target, null)
        }
    }

    /** 按钮的操作和视图都在广播有效期内提交。 */
    fun receive(context: Context, target: WidgetTarget, intent: Intent, finish: () -> Unit) {
        scope.launch {
            try {
                withTimeoutOrNull(8_000L) { update(context, target, intent) } ?: request(context, target)
            } finally {
                finish()
            }
        }
    }

    /** 启动请求来自用户点击打开的前台页面，与同一张卡的时长和开关操作串行。 */
    fun startLocked(context: Context, requestFromWidget: WidgetLaunch) {
        val app = context.applicationContext
        scope.launch {
            try {
                locks.getValue(WidgetTarget.FOCUS).withLock {
                    FocusWidget.startLocked(app, requestFromWidget)
                }
            } finally {
                request(app, WidgetTarget.FOCUS)
            }
        }
    }

    /** 在闹钟广播仍有效时同步回写专注卡片，避免延迟刷新被系统回收。 */
    suspend fun refreshFocusNow(context: Context) {
        withTimeoutOrNull(5_000L) { update(context.applicationContext, WidgetTarget.FOCUS, null) }
    }

    private suspend fun update(context: Context, target: WidgetTarget, intent: Intent?) = locks.getValue(target).withLock {
        val manager = AppWidgetManager.getInstance(context)
        val clicked = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1) ?: -1
        if (intent?.action == AppWidgetManager.ACTION_APPWIDGET_DELETED) {
            WidgetLinks.clear(context, target, clicked)
        }
        val ids = manager.getAppWidgetIds(ComponentName(context, target.receiver))
        if (ids.isEmpty()) return@withLock
        val epoch = AccountData.epoch.value
        val key = AccountData.key(context)
        val owner = TodoWidgetActions.ownerToken(key)
        val command = intent?.takeIf { clicked in ids && it.data?.pathSegments?.firstOrNull() == owner &&
            it.action?.startsWith("${target.path}.") == true }
        // 先执行被点中的操作，再用同一会话更新桌面上其他专注组件。
        for (id in ids.sortedByDescending { it == clicked }) {
            try {
                AccountData.requireAvailable()
                val action = command?.takeIf { id == clicked }
                val view = when (target) {
                    WidgetTarget.FOCUS -> FocusWidget.render(context, id, owner, action)
                    WidgetTarget.COACH -> CoachWidget.render(context, id, owner, action)
                    WidgetTarget.MOSAIC -> MosaicWidget.render(context, id, owner)
                }
                AccountData.withTodoOwnerMutation(key, epoch) { manager.updateAppWidget(id, view) }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (epoch == AccountData.epoch.value) fallback(context, manager, target, id)
            }
        }
    }

    private fun fallback(context: Context, manager: AppWidgetManager, target: WidgetTarget, id: Int) {
        val retry = RemoteViews(context.packageName, R.layout.nm_widget_retry).apply {
            setTextViewText(R.id.quick_retry, context.getString(target.label) + " · " + context.getString(R.string.nm_focus_retry))
            setOnClickPendingIntent(R.id.quick_retry, WidgetLinks.command(context, id, "${target.path}.refresh", "retry"))
        }
        runCatching { manager.updateAppWidget(id, retry) }
    }

    /** 迁移前撤下标题、计时和课程，旧操作不再交给页面。 */
    fun clear(context: Context) {
        WidgetLinks.pending.value = null
        coachJob?.cancel()
        val manager = AppWidgetManager.getInstance(context)
        for (target in WidgetTarget.entries) {
            for (id in manager.getAppWidgetIds(ComponentName(context, target.receiver))) {
                WidgetLinks.clear(context, target, id)
                fallback(context, manager, target, id)
            }
        }
    }
}
