package io.github.nanomuse.ui.home

import com.openminis.app.scheduled.ScheduledTask

/** 侧栏只持有展示所需的摘要，不保留任务提示词。 */
internal data class ScheduleSummary(
    val total: Int,
    val enabled: Int,
    val nextTime: Long?,
    val label: String?,
)

/** 间隔任务的触发时间由闹钟决定，不能按当前时间推算；隐藏任务仅用于内部检查。 */
internal fun scheduleSummary(tasks: List<ScheduledTask>, now: Long): ScheduleSummary {
    val visible = tasks.filterNot { it.hidden }
    val enabled = visible.filter { it.enabled }
    val next = enabled.asSequence().filter { (it.intervalMinutes ?: 0) <= 0 }
        .mapNotNull { task -> task.nextTriggerMs(now)?.let { it to task.label } }
        .minByOrNull { it.first }
    return ScheduleSummary(visible.size, enabled.size, next?.first, next?.second)
}
