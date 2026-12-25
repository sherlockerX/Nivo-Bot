package io.github.nanomuse.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import com.openminis.app.MainActivity
import com.openminis.app.R
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.todo.widget.TodoWidgetActions
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** 每种卡片只接受自己签发的桌面动作。 */
internal enum class WidgetTarget(val path: String, val receiver: Class<*>, val label: Int) {
    FOCUS("focus", FocusWidgetProvider::class.java, R.string.nm_focus_title),
    MOSAIC("mosaic", MosaicWidgetProvider::class.java, R.string.nm_tab_mosaic),
    COACH("coach", CoachWidgetProvider::class.java, R.string.nm_coach_profile_today),
}

/** 每次点击单独消费，避免重组重复进入编辑器或训练。 */
internal class WidgetLaunch(
    val target: WidgetTarget, val owner: String, val parts: List<String>,
    val widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
)

/** 桌面只保存不可变按钮，外部普通链接只能打开标签页。 */
internal object WidgetLinks {
    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private const val EXTRA_TICKET = "nm_widget_ticket"
    val pending = MutableStateFlow<WidgetLaunch?>(null)

    /** 组件编号独立，移除组件或切换空间时清空。 */
    fun prefs(context: Context, target: WidgetTarget, id: Int): SharedPreferences =
        context.getSharedPreferences("nm_widget_${target.path}_$id", Context.MODE_PRIVATE)

    /** 使用系统固定对话框，第三方桌面无此能力时给出手动路径。 */
    fun pin(context: Context, target: WidgetTarget) {
        val manager = AppWidgetManager.getInstance(context)
        val requested = runCatching {
            manager.isRequestPinAppWidgetSupported &&
                manager.requestPinAppWidget(ComponentName(context, target.receiver), null, null)
        }.getOrDefault(false)
        if (!requested) Toast.makeText(context, context.getString(R.string.nm_widget_manual,
            context.getString(target.label)), Toast.LENGTH_LONG).show()
    }

    /** 桌面按钮直接打开主界面，凭证仅放在显式Intent的附加字段里。 */
    fun open(context: Context, id: Int, owner: String, target: WidgetTarget, vararg parts: String): PendingIntent {
        val uri = Uri.parse("minis://views/${target.path}").buildUpon()
            .appendQueryParameter("widget", id.toString()).appendQueryParameter("owner", owner)
        parts.forEach { uri.appendQueryParameter("arg", it) }
        val prefs = prefs(context, target, id)
        val ticket = prefs.getString(EXTRA_TICKET, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(EXTRA_TICKET, it).apply()
        }
        val intent = Intent(Intent.ACTION_VIEW, uri.build(), context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_TICKET, ticket)
        return PendingIntent.getActivity(context, id, intent, FLAGS)
    }

    /** 验证并消费组件凭证；伪造链接或历史Activity Intent不能触发快捷操作。 */
    fun consume(context: Context, intent: Intent?): Boolean {
        val ticket = intent?.getStringExtra(EXTRA_TICKET) ?: return false
        val uri = intent.data ?: return false
        if (uri.scheme != "minis" || uri.authority != "views") return false
        val target = WidgetTarget.entries.firstOrNull { uri.path == "/${it.path}" } ?: return false
        val id = uri.getQueryParameter("widget")?.toIntOrNull() ?: return false
        val instance = prefs(context, target, id)
        if (instance.getString(EXTRA_TICKET, null) != ticket) return false
        val owner = uri.getQueryParameter("owner") ?: return false
        if (owner != TodoWidgetActions.ownerToken(AccountData.key(context)) ||
            runCatching { AccountData.requireAvailable() }.isFailure) return false
        intent.removeExtra(EXTRA_TICKET)
        TodoWidgetActions.destination.value = null
        pending.value = WidgetLaunch(target, owner, uri.getQueryParameters("arg"), id)
        // 凭证在进程恢复后也不能重放；刷新后桌面会拿到下一枚实例凭证。
        instance.edit().putString(EXTRA_TICKET, UUID.randomUUID().toString()).apply()
        QuickWidgets.request(context, target)
        return true
    }

    /** 组件移除时撤销仍保存在桌面PendingIntent中的单次凭证。 */
    fun clear(context: Context, target: WidgetTarget, id: Int) {
        prefs(context, target, id).edit().clear().apply()
        if (target == WidgetTarget.FOCUS) TodoWidgetActions.clearInstance(context, id)
    }

    /** Activity恢复时，显式的新组件点击仍优先于之前保存的导航栈。 */
    fun hasDeliveryTicket(intent: Intent?): Boolean =
        !intent?.getStringExtra(EXTRA_TICKET).isNullOrBlank()

    /** 重新核对当前空间，只有第一个接收点击的页面可以执行动作。 */
    fun take(context: Context, launch: WidgetLaunch): Boolean = pending.compareAndSet(launch, null) &&
        launch.owner == TodoWidgetActions.ownerToken(AccountData.key(context)) &&
        runCatching { AccountData.requireAvailable() }.isSuccess

    /** 写操作只送达应用内部的组件接收器，任务和版本参与按钮身份。 */
    fun command(context: Context, id: Int, action: String, owner: String, vararg parts: String): PendingIntent {
        val target = WidgetTarget.entries.single { action.startsWith("${it.path}.") }
        val uri = Uri.Builder().scheme("nivo-widget").authority(target.path).appendPath(owner)
        parts.forEach { uri.appendPath(it) }
        val intent = Intent(context, target.receiver).setAction(action).setData(uri.build())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        return PendingIntent.getBroadcast(context, id, intent, FLAGS)
    }
}
