package io.github.nanomuse.ui.home

import com.openminis.app.scheduled.ScheduledRepeatMode
import com.openminis.app.scheduled.ScheduledTask
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

/** 用本地日历验证跨日和非用户计划的展示规则。 */
class ScheduleSummaryTest {
    private val day = Calendar.getInstance().apply { clear(); set(2026, 11, 17, 9, 0) }
    private val morning = ScheduledTask(label = "晨报", timeOfDayHour = 8, timeOfDayMinute = 0,
        repeatMode = ScheduledRepeatMode.DAILY, prompt = "测试")

    /** 计数包含已关闭的任务；内部检查、估算触发和已关闭任务不能冒充下一次计划。 */
    @Test fun should_showNextDay_when_earlierTasksAreIneligible() {
        val later = morning.copy(timeOfDayHour = 10)
        val tasks = listOf(later.copy(hidden = true), later.copy(enabled = false),
            later.copy(intervalMinutes = 10), morning)
        val tomorrow = (day.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 8) }
        assertEquals(ScheduleSummary(3, 2, tomorrow.timeInMillis, "晨报"), scheduleSummary(tasks, day.timeInMillis))
    }

    /** 只含暂停或间隔任务时不能显示虚假的触发时间。 */
    @Test fun should_omitTime_when_noFixedSchedule() {
        val tasks = listOf(morning.copy(enabled = false), morning.copy(intervalMinutes = 20))
        assertEquals(ScheduleSummary(2, 1, null, null), scheduleSummary(tasks, day.timeInMillis))
    }
}
