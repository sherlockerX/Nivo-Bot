package io.github.nanomuse.todo.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.openminis.app.MainActivity
import com.openminis.app.R
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.widget.QuickWidgets
import io.github.nanomuse.widget.WidgetTarget
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** 桌面只发送打开页面的请求，状态写入走单独的私有广播。 */
internal data class WidgetDestination(val owner: String, val taskId: String?, val isNew: Boolean)

/** 组件按钮绑定原任务和修订号，复用同一格时旧按钮也不能命中新任务。 */
internal object TodoWidgetActions {
    const val COMPLETE = "io.github.nanomuse.todo.widget.COMPLETE"
    const val FILTER = "io.github.nanomuse.todo.widget.FILTER"
    const val NEXT = "io.github.nanomuse.todo.widget.NEXT"
    const val REFRESH = "io.github.nanomuse.todo.widget.REFRESH"
    private const val LINK = "minis://views/todo"
    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private const val DELIVERY_TICKET = "nm_todo_widget_ticket"
    val destination = MutableStateFlow<WidgetDestination?>(null)

    /** 不把账号原文放进桌面持有的Intent。 */
    fun ownerToken(owner: String): String = UUID.nameUUIDFromBytes(owner.toByteArray()).toString()

    /** 不支持直接固定的桌面仍可通过系统小组件列表添加。 */
    fun pin(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, TodoWidgetProvider::class.java)
        val requested = runCatching {
            manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(component, null, null)
        }.getOrDefault(false)
        if (!requested) Toast.makeText(context, R.string.nm_todo_widget_manual, Toast.LENGTH_LONG).show()
    }

    /** 直接打开主界面，兼容已有任务栈和冷启动。 */
    fun open(context: Context, id: Int, owner: String, taskId: String? = null, isNew: Boolean = false): PendingIntent {
        val ticket = context.getSharedPreferences("nm_todo_widget_$id", Context.MODE_PRIVATE)
            .getString(DELIVERY_TICKET, null) ?: UUID.randomUUID().toString().also {
                context.getSharedPreferences("nm_todo_widget_$id", Context.MODE_PRIVATE).edit()
                    .putString(DELIVERY_TICKET, it).apply()
            }
        val uri = Uri.parse(LINK).buildUpon().appendQueryParameter("owner", owner)
            .appendQueryParameter("target", if (isNew) "new" else if (taskId != null) "detail" else "list")
            .appendQueryParameter("widget", id.toString())
        if (taskId != null) uri.appendQueryParameter("task", taskId)
        val intent = Intent(Intent.ACTION_VIEW, uri.build(), context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(DELIVERY_TICKET, ticket)
        return PendingIntent.getActivity(context, id, intent, FLAGS)
    }

    /** 仅首次交付时读取目标，应用重建使用编辑器已有的保存状态。 */
    fun consume(context: Context, intent: Intent?): Boolean {
        val uri = intent?.data
        if (uri?.isHierarchical != true || uri.buildUpon().clearQuery().build().toString() != LINK) return false
        val id = uri.getQueryParameter("widget")?.toIntOrNull() ?: return false
        val prefs = context.getSharedPreferences("nm_todo_widget_$id", Context.MODE_PRIVATE)
        val ticket = intent.getStringExtra(DELIVERY_TICKET) ?: return false
        if (prefs.getString(DELIVERY_TICKET, null) != ticket) return false
        val owner = uri.getQueryParameter("owner") ?: return false
        if (owner != ownerToken(AccountData.key(context)) || runCatching { AccountData.requireAvailable() }.isFailure) return false
        val target = uri.getQueryParameter("target")
        val taskId = uri.getQueryParameter("task")?.takeIf { target == "detail" && it.isNotBlank() }
        io.github.nanomuse.widget.WidgetLinks.pending.value = null
        destination.value = WidgetDestination(owner, taskId, target == "new")
        intent.removeExtra(DELIVERY_TICKET)
        prefs.edit().putString(DELIVERY_TICKET, UUID.randomUUID().toString()).apply()
        TodoWidgetRefresh.request(context)
        // 空状态的“添加待办”按钮来自专注组件，轮换凭证后要刷新它本身。
        QuickWidgets.request(context, WidgetTarget.FOCUS)
        return true
    }

    /** 待办组件移除时使已经发出的编辑入口失效。 */
    fun clearInstance(context: Context, id: Int) {
        context.getSharedPreferences("nm_todo_widget_$id", Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** 按组件、动作、所属空间和原修订号区分不可变按钮。 */
    fun command(context: Context, id: Int, action: String, owner: String, task: WidgetTask? = null): PendingIntent {
        val data = Uri.Builder().scheme("nivo-widget").authority("todo").appendPath(owner)
        if (task != null) data.appendPath(task.id).appendPath(task.revision.toString())
        val intent = Intent(context, TodoWidgetProvider::class.java).setAction(action).setData(data.build())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        return PendingIntent.getBroadcast(context, id, intent, FLAGS)
    }

    /** 只发出完成命令，重复点按复用同一个操作结果，不会反向重开。 */
    suspend fun complete(store: TodoStore, path: List<String>) {
        require(path.size == 3 && path[0] == ownerToken(store.ownerKey))
        val revision = path[2].toLong()
        store.changeStatus(path[1], "done", revision, "widget:done:${path[1]}:$revision")
    }
}
