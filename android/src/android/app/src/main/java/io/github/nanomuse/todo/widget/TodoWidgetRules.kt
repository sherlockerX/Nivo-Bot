package io.github.nanomuse.todo.widget

/** 只读取桌面清单需要的列，避免把备注、历史、标签等装进桌面进程。 */
data class WidgetTask(
    val id: String, val title: String, val status: String, val scheduledDay: Long?, val dueDay: Long?,
    val completedDay: Long?, val isImportant: Boolean, val isUrgent: Boolean, val revision: Long, val updatedAt: Long,
)

/** 清单和组件共用的日期分段；过了计划日但截止日未到仍属于今天。 */
internal enum class TaskPeriod { OVERDUE, TODAY, LATER, NO_DATE, DONE }

/** 用本地日历日判断归属，不根据毫秒差推断跨日。 */
internal fun taskPeriod(status: String, scheduled: Long?, due: Long?, today: Long): TaskPeriod = when {
    status == "done" -> TaskPeriod.DONE
    due != null && due < today -> TaskPeriod.OVERDUE
    due == today || (scheduled != null && scheduled <= today) -> TaskPeriod.TODAY
    due != null || scheduled != null -> TaskPeriod.LATER
    else -> TaskPeriod.NO_DATE
}

/** 任务计数和清单来自同一次本地查询。 */
internal data class WidgetSelection(val tasks: List<WidgetTask>, val completedToday: Int)

/** 末页翻回第一页，调整组件尺寸或删除末项后不保留空页。 */
internal data class WidgetPage(val rows: List<WidgetTask>, val index: Int, val pages: Int) {
    val next: Int get() = (index + 1) % pages
}

/** 无需启动应用界面即可完成的桌面排序和分页。 */
internal object TodoWidgetRules {
    private const val HEADER_AND_INSETS = 60
    private const val ROW_HEIGHT = 48

    /** 控制单次更新的视图数和触摸高度。 */
    fun capacity(heightDp: Int): Int = ((heightDp - HEADER_AND_INSETS) / ROW_HEIGHT).coerceIn(1, 8)

    /** 未设日期的进行中任务紧随今日任务；同一分段内优先显示紧急和重要项。 */
    fun select(rows: List<WidgetTask>, today: Long, todayOnly: Boolean): WidgetSelection {
        val tasks = rows.filter { rank(it, today) <= if (todayOnly) 1 else 4 }
            .sortedWith(compareBy<WidgetTask> { rank(it, today) }
                .thenByDescending { it.isUrgent }.thenByDescending { it.isImportant }
                .thenBy { it.dueDay ?: Long.MAX_VALUE }.thenBy { it.scheduledDay ?: Long.MAX_VALUE }
                .thenByDescending { it.updatedAt }.thenBy { it.id })
        return WidgetSelection(tasks, rows.count { it.status == "done" && it.completedDay == today })
    }

    private fun rank(task: WidgetTask, today: Long): Int = when (taskPeriod(task.status, task.scheduledDay, task.dueDay, today)) {
        TaskPeriod.OVERDUE -> 0
        TaskPeriod.TODAY -> 1
        TaskPeriod.NO_DATE -> if (task.status == "in_progress") 2 else 3
        TaskPeriod.LATER -> 4
        TaskPeriod.DONE -> 5
    }

    /** 限定页码后才计算下标，避免桌面恢复过期页码时越界。 */
    fun page(rows: List<WidgetTask>, capacity: Int, requested: Int): WidgetPage {
        val pages = ((rows.size + capacity - 1) / capacity).coerceAtLeast(1)
        val index = requested.coerceIn(0, pages - 1)
        return WidgetPage(rows.drop(index * capacity).take(capacity), index, pages)
    }
}
