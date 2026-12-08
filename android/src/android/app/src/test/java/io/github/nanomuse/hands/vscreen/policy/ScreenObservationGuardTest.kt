package io.github.nanomuse.hands.vscreen.policy

import org.junit.Assert.*
import org.junit.Test

/** 相同包内换任务、审批后换页面和过期画面不能继续使用旧坐标。 */
class ScreenObservationGuardTest {
    private fun stamp(task: Int = 7, component: String = "sample/Screen", at: Long = 100L) =
        ObservedScreenStamp(task, component, 720, 1280, at, IntArray(100) { 0xffeeeeee.toInt() })

    @Test fun should_accept_when_same_page_is_current() {
        assertTrue(ScreenObservationGuard.matches(stamp(), stamp(at = 120), 120))
    }

    @Test fun should_reject_when_same_package_changes_task() {
        assertFalse(ScreenObservationGuard.matches(stamp(), stamp(task = 8), 120))
    }

    @Test fun should_reject_when_component_or_viewport_changes() {
        assertFalse(ScreenObservationGuard.matches(stamp(), stamp(component = "sample/Other"), 120))
        assertFalse(ScreenObservationGuard.matches(stamp(), stamp().copy(width = 1280), 120))
    }

    @Test fun should_reject_when_page_changes_inside_same_activity() {
        val changed = stamp().copy(colors = IntArray(100) { 0xff222222.toInt() })
        assertFalse(ScreenObservationGuard.matches(stamp(), changed, 120))
    }

    @Test fun should_allow_when_only_small_cursor_region_changes() {
        val changed = stamp().colors.copyOf().apply { this[0] = 0xff000000.toInt() }
        assertTrue(ScreenObservationGuard.matches(stamp(), stamp().copy(colors = changed), 120))
    }

    @Test fun should_reject_when_old_or_future_observation_is_used() {
        assertFalse(ScreenObservationGuard.matches(stamp(), stamp(at = 200_000), 200_000))
        assertFalse(ScreenObservationGuard.matches(stamp(at = 500), stamp(at = 500), 120))
    }

    @Test fun should_reject_when_signature_is_empty_or_mismatched() {
        assertFalse(ScreenObservationGuard.matches(stamp(), stamp().copy(colors = intArrayOf()), 120))
        assertFalse(ScreenObservationGuard.matches(stamp(), stamp().copy(colors = intArrayOf(1)), 120))
    }
}
