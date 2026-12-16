package io.github.nanomuse.todo.widget

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import com.openminis.app.R
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** 单个桌面实例的显示状态，不将待办内容写入偏好文件。 */
internal data class WidgetDisplay(val id: Int, val todayOnly: Boolean, val page: Int, val height: Int, val width: Int)

/** 只向桌面提供这一页的标题与简短状态，不提供备注、分组、标签或历史。 */
internal class TodoWidgetViews(private val context: Context, private val owner: String, private val today: Long) {
    private val dateFormat = DateTimeFormatter.ofPattern("M/d", context.resources.configuration.locales[0])

    /** 每次完整重绘，避免桌面复用上一页的任务和点击区域。 */
    fun render(display: WidgetDisplay, page: WidgetPage, total: Int, done: Int): RemoteViews {
        val id = display.id
        val compact = display.width < 250 || context.resources.configuration.fontScale > 1.3f
        return base(id).apply {
            setTextViewText(R.id.widget_title, "${context.getString(R.string.nm_todo_title)}  $total")
            setTextViewText(R.id.widget_progress, context.getString(R.string.nm_todo_widget_done, done))
            setViewVisibility(R.id.widget_progress, if (compact) View.GONE else View.VISIBLE)
            val filter = if (display.todayOnly) R.string.nm_todo_section_today else R.string.nm_todo_filter_all
            setTextViewText(R.id.widget_filter, context.getString(filter) + " ⇄")
            val target = if (display.todayOnly) R.string.nm_todo_filter_all else R.string.nm_todo_section_today
            setContentDescription(R.id.widget_filter, "${context.getString(filter)} → ${context.getString(target)}")
            setOnClickPendingIntent(R.id.widget_filter, TodoWidgetActions.command(context, id, TodoWidgetActions.FILTER, owner))
            setViewVisibility(R.id.widget_next, if (page.pages > 1) View.VISIBLE else View.GONE)
            setTextViewText(R.id.widget_next, if (compact) "›" else "${page.index + 1}/${page.pages} ›")
            setContentDescription(R.id.widget_next, context.getString(R.string.nm_todo_widget_next, page.index + 1, page.pages))
            setOnClickPendingIntent(R.id.widget_next, TodoWidgetActions.command(context, id, TodoWidgetActions.NEXT, owner))
            setViewVisibility(R.id.widget_message, if (page.rows.isEmpty()) View.VISIBLE else View.GONE)
            setTextViewText(R.id.widget_message, context.getString(if (display.todayOnly) R.string.nm_todo_widget_clear_today else R.string.nm_todo_widget_clear))
            setOnClickPendingIntent(R.id.widget_message, TodoWidgetActions.open(context, id, owner, isNew = true))
            page.rows.forEach { addView(R.id.widget_rows, row(id, it, compact)) }
        }
    }

    /** 查询失败或空间迁移期间清空旧内容，提供重试按钮。 */
    fun unavailable(id: Int): RemoteViews = base(id).apply {
        setViewVisibility(R.id.widget_filter, View.GONE)
        setViewVisibility(R.id.widget_next, View.GONE)
        setViewVisibility(R.id.widget_message, View.VISIBLE)
        setTextViewText(R.id.widget_message, context.getString(R.string.nm_todo_widget_retry))
        setOnClickPendingIntent(R.id.widget_message, TodoWidgetActions.command(context, id, TodoWidgetActions.REFRESH, ""))
    }

    private fun base(id: Int) = RemoteViews(context.packageName, R.layout.nm_todo_widget).apply {
        removeAllViews(R.id.widget_rows)
        setViewVisibility(R.id.widget_filter, View.VISIBLE)
        setTextViewText(R.id.widget_title, context.getString(R.string.nm_todo_title))
        setTextViewText(R.id.widget_progress, "")
        setOnClickPendingIntent(R.id.widget_open, TodoWidgetActions.open(context, id, owner))
        setOnClickPendingIntent(R.id.widget_add, TodoWidgetActions.open(context, id, owner, isNew = true))
    }

    private fun row(id: Int, task: WidgetTask, compact: Boolean): RemoteViews {
        val period = taskPeriod(task.status, task.scheduledDay, task.dueDay, today)
        val isActive = task.status == "in_progress"
        val label = when {
            period == TaskPeriod.OVERDUE -> context.getString(R.string.nm_todo_section_overdue)
            compact -> ""
            isActive -> context.getString(R.string.nm_todo_in_progress)
            period == TaskPeriod.TODAY -> context.getString(R.string.nm_todo_section_today)
            period == TaskPeriod.LATER -> listOfNotNull(task.scheduledDay, task.dueDay).min().let { LocalDate.ofEpochDay(it).format(dateFormat) }
            else -> ""
        }
        val color = when {
            period == TaskPeriod.OVERDUE -> R.color.nm_widget_late
            isActive -> R.color.nm_widget_blue
            else -> R.color.nm_widget_muted
        }
        return RemoteViews(context.packageName, R.layout.nm_todo_widget_row).apply {
            setTextViewText(R.id.widget_task, task.title)
            setTextViewText(R.id.widget_status, label)
            setTextColor(R.id.widget_status, context.getColor(color))
            setImageViewResource(R.id.widget_complete, if (isActive) R.drawable.nm_widget_active else R.drawable.nm_widget_check)
            setContentDescription(R.id.widget_complete, "${context.getString(R.string.nm_todo_confirm_done)}: ${task.title}")
            setOnClickPendingIntent(R.id.widget_complete, TodoWidgetActions.command(context, id, TodoWidgetActions.COMPLETE, owner, task))
            setOnClickPendingIntent(R.id.widget_detail, TodoWidgetActions.open(context, id, owner, task.id))
        }
    }
}
