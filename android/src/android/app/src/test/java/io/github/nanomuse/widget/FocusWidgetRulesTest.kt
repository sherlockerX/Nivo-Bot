package io.github.nanomuse.widget

import org.junit.Assert.assertEquals
import org.junit.Test

/** 专注组件的时长操作保持单调步进，不在边界循环跳转。 */
class FocusWidgetRulesTest {
    @Test
    fun should_adjustInFiveMinuteSteps_and_stopAtBoundaries() {
        assertEquals(25, FocusWidgetRules.normalizeMinutes(25))
        assertEquals(FocusWidgetRules.MIN_MINUTES, FocusWidgetRules.normalizeMinutes(0))
        assertEquals(FocusWidgetRules.MAX_MINUTES, FocusWidgetRules.normalizeMinutes(999))
        assertEquals(30, FocusWidgetRules.adjustMinutes(25, 1))
        assertEquals(20, FocusWidgetRules.adjustMinutes(25, -1))
        assertEquals(FocusWidgetRules.MIN_MINUTES, FocusWidgetRules.adjustMinutes(5, -1))
        assertEquals(FocusWidgetRules.MAX_MINUTES, FocusWidgetRules.adjustMinutes(180, 1))
    }
}
