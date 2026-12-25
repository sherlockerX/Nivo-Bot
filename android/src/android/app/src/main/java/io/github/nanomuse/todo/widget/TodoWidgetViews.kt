package io.github.nanomuse.todo.widget

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import com.openminis.app.R
import io.github.nanomuse.todo.todoPriorityLabel
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** 单个桌面实例的显示状态，不将待办内容写入偏好文件。 */
internal data class WidgetDisplay(val id: Int, val todayOnly: Boolean, val page: Int, val height: Int, val width: Int)

/** 只向桌面提供这一页的标题与简短状态，不提供备注、分组、标签或历史。 */
internal class TodoWidgetViews(private val context: Context, private val owner: String, private val today: Long) {
    private val currentYear = LocalDate.ofEpochDay(today).year
    private val dateFormat = DateTimeFormatter.ofPattern("M/d", context.resources.configuration.locales[0])
    private val yearFormat = DateTimeFormatter.ofPattern("yyyy/M/d", context.resources.configuration.locales[0])

    /** 每次完整重绘，避免桌面复用上一页的任务和点击区域。 */
    fun render(display: WidgetDisplay, page: WidgetPage, total: Int, done: Int): RemoteViews {
        val id = display.id
        val compact = display.width < 250 || context.resources.configuration.fontScale > 1.3f
        return base(id).apply {
            setTextViewText(R.id.widget_title, "${context.getString(R.string.nm_todo_title)}  $total")
            setTextViewText(R.id.widget_progress, context.getString(R.string.nm_todo_widget_done, done))
            setViewVisibility(R.id.widget_progress, if (compact) View.GONE else View.VISIBLE)
            val filter = if (display.todayOnly) R.string.nm_todo_section_today else R.string.nm_todo_filter_all
            setTextViewText(R.id.widget_filter, context.getString(filter) + if (compact) "" else " ⇄")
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
            page.rows.forEach { addView(R.id.widget_rows, row(id, it)) }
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

    private fun dateLabel(task: WidgetTask): String {
        val day = task.dueDay ?: task.scheduledDay ?: return context.getString(R.string.nm_todo_section_no_date)
        val date = LocalDate.ofEpochDay(day)
        val formatted = date.format(if (date.year == currentYear) dateFormat else yearFormat)
        return when {
            task.dueDay == null -> context.getString(R.string.nm_todo_scheduled_value, formatted)
            day < today -> context.getString(R.string.nm_todo_section_overdue) + " · " + formatted
            else -> context.getString(R.string.nm_todo_due_value, formatted)
        }
    }

    private fun row(id: Int, task: WidgetTask): RemoteViews {
        val priority = context.getString(todoPriorityLabel(task.isImportant, task.isUrgent))
        val priorityColor = when {
            task.isUrgent -> R.color.nm_widget_late
            task.isImportant -> R.color.nm_widget_blue
            else -> R.color.nm_widget_muted
        }
        val dueColor = when {
            task.dueDay == null -> R.color.nm_widget_muted
            task.dueDay < today -> R.color.nm_widget_late
            task.dueDay == today -> R.color.nm_widget_blue
            else -> R.color.nm_widget_muted
        }
        val isActive = task.status == "in_progress"
        val date = dateLabel(task)
        val progress = if (isActive) context.getString(R.string.nm_todo_in_progress) else null
        return RemoteViews(context.packageName, R.layout.nm_todo_widget_row).apply {
            setTextViewText(R.id.widget_task, task.title)
            setTextViewText(R.id.widget_priority, priority)
            setTextColor(R.id.widget_priority, context.getColor(priorityColor))
            setTextViewText(R.id.widget_status, date)
            setTextColor(R.id.widget_status, context.getColor(dueColor))
            setContentDescription(R.id.widget_detail, listOfNotNull(task.title, progress, priority, date).joinToString(" · "))
            setImageViewResource(R.id.widget_complete, if (isActive) R.drawable.nm_widget_active else R.drawable.nm_widget_check)
            setContentDescription(R.id.widget_complete, "${context.getString(R.string.nm_todo_confirm_done)}: ${task.title}")
            setOnClickPendingIntent(R.id.widget_complete, TodoWidgetActions.command(context, id, TodoWidgetActions.COMPLETE, owner, task))
            setOnClickPendingIntent(R.id.widget_detail, TodoWidgetActions.open(context, id, owner, task.id))
        }
    }
}
