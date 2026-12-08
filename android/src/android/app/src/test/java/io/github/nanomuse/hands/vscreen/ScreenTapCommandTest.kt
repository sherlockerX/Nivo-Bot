package io.github.nanomuse.hands.vscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 旧CLI的双击必须是单个连续手势，参数冲突不能留下半次点击。 */
class ScreenTapCommandTest {
    @Test
    fun should_dispatchOneDoubleGesture_when_doubleRequested() {
        val actions = mutableListOf<String>()
        ScreenTapCommand(isDouble = true).execute(
            singleTap = { actions += "single:$it" }, doubleTap = { actions += "double" })
        assertEquals(listOf("double"), actions)
    }

    @Test
    fun should_rejectBeforeAnyInput_when_doubleAndLongCombined() {
        assertNoInput(ScreenTapCommand(isDouble = true, isLong = true), "INVALID_TAP_OPTIONS")
    }

    @Test
    fun should_rejectBeforeAnyInput_when_doubleHasExplicitDuration() {
        listOf("60", "80", "invalid", null).forEach { duration ->
            assertNoInput(ScreenTapCommand(isDouble = true, durationValue = duration, hasDuration = true),
                "INVALID_TAP_OPTIONS")
        }
    }

    @Test
    fun should_preserveShortTap_when_noOptionsSpecified() {
        assertSingle(ScreenTapCommand(), 60L)
    }

    @Test
    fun should_preserveLongPress_when_longRequested() {
        assertSingle(ScreenTapCommand(isLong = true), 1_000L)
    }

    @Test
    fun should_preserveDurationBounds_when_singleTapHasExplicitDuration() {
        assertSingle(ScreenTapCommand(durationValue = "1"), 1L)
        assertSingle(ScreenTapCommand(isLong = true, durationValue = "2000"), 2_000L)
    }

    @Test
    fun should_rejectBeforeAnyInput_when_durationIsMalformedOrOutOfRange() {
        listOf(null, "", "abc", "0", "-1", "2001", "9223372036854775808").forEach { duration ->
            assertNoInput(ScreenTapCommand(durationValue = duration, hasDuration = true), "INVALID_DURATION")
        }
    }

    private fun assertSingle(command: ScreenTapCommand, expectedDuration: Long) {
        val actions = mutableListOf<String>()
        command.execute(singleTap = { actions += "single:$it" }, doubleTap = { actions += "double" })
        assertEquals(listOf("single:$expectedDuration"), actions)
    }

    private fun assertNoInput(command: ScreenTapCommand, expectedError: String) {
        val actions = mutableListOf<String>()
        try {
            command.execute(singleTap = { actions += "single:$it" }, doubleTap = { actions += "double" })
            fail("无效参数不能执行手势：$command")
        } catch (failure: IllegalArgumentException) {
            assertEquals(expectedError, failure.message)
        }
        assertTrue("参数失败前不得发送任何点击：$actions", actions.isEmpty())
    }
}
