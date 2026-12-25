package io.github.nanomuse.status

import org.junit.Assert.*
import org.junit.Test

/** 验证系统计时和任务时间换算，避免再次把文字放进厂商缩小的图片里。 */
class TaskIconPolicyTest {
    /** iQOO旧版可能同时开启了系统计时和实时更新，升级时优先让计时回到右边。 */
    @Test fun should_preferRightTimer_when_upgradingOriginOs() {
        for ((brand, manufacturer) in listOf("iQOO" to "BBK", "vivo" to "vivo", "Other" to "VIVO")) {
            for (oldTimer in listOf(false, true)) {
                val layout = TaskIconPolicy.initialLayout(brand, manufacturer, oldTimer)
                assertFalse(layout.usesSystemTimer(live = true))
                assertFalse(layout.usesSystemTimer(live = false))
            }
        }
    }

    /** 保留其他设备的兼容选项，只有自动模式跟随实时更新。 */
    @Test fun should_honorExplicitLayout_when_liveUpdatesChange() {
        val automatic = TaskIconPolicy.initialLayout("Other", "Other", false)
        assertTrue(automatic.usesSystemTimer(live = true))
        assertFalse(automatic.usesSystemTimer(live = false))
        assertTrue(TaskIconPolicy.initialLayout("Other", "Other", true).usesSystemTimer(live = false))
        assertFalse(TaskTimerLayout.RIGHT.usesSystemTimer(live = true))
        assertTrue(TaskTimerLayout.SYSTEM.usesSystemTimer(live = true))
        assertTrue(TaskTimerLayout.SYSTEM.usesSystemTimer(live = false))
    }

    /** 系统计时使用墙钟起点。改时间或换工具后重新构建，已经过的时长不能重置。 */
    @Test fun should_preserveDuration_when_systemClockChanges() {
        assertEquals(978_000L, TaskIconPolicy.wallStart(5_000L, 27_000L, 1_000_000L))
        assertEquals(378_000L, TaskIconPolicy.wallStart(5_000L, 32_000L, 405_000L))
        assertEquals(1_000_000L, TaskIconPolicy.wallStart(27_100L, 27_000L, 1_000_000L))
    }

    /** 只有实时更新的多任务文字列表需要按秒重绘。 */
    @Test fun should_leaveTimingToSystem_when_singleOrOrdinary() {
        assertFalse(TaskIconPolicy.needsListRefresh(0, true))
        assertFalse(TaskIconPolicy.needsListRefresh(1, true))
        assertFalse(TaskIconPolicy.needsListRefresh(3, false))
        assertTrue(TaskIconPolicy.needsListRefresh(2, true))
    }

    /** 对齐本轮开始后的整秒，长时间息屏再亮屏也不累加漏掉的节拍。 */
    @Test fun should_alignNextUpdateToRun_when_wakingOrSwitchingTool() {
        assertEquals(1000L, TaskIconPolicy.nextDelay(2_500L, 2_500L))
        assertEquals(100L, TaskIconPolicy.nextDelay(2_500L, 3_400L))
        assertEquals(750L, TaskIconPolicy.nextDelay(2_500L, 3_602_750L))
    }
}
