package io.github.nanomuse.ui.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 验证内部故障转换为界面类别，并且不会把英文日志误当成用户答案。 */
class HandsErrorTextTest {
    /** 系统状态读取失败必须与已触发热保护区分，不能误称手机过热。 */
    @Test
    fun should_explainUnavailableThermalStatus_withoutClaimingOverheat() {
        assertEquals("THERMAL_UNAVAILABLE", HandsErrorText.kind("THERMAL_STATUS_UNAVAILABLE").name)
        assertEquals("THERMAL_STATUS_UNAVAILABLE", HandsErrorText.code("THERMAL_STATUS_UNAVAILABLE"))
        assertEquals(HandsErrorKind.THERMAL, HandsErrorText.kind("THERMAL_PAUSED"))
    }

    @Test
    fun should_explainServiceStartup_when_bindingTimesOut() {
        assertEquals("SERVICE_START", HandsErrorText.kind("SERVICE_BIND_TIMEOUT").name)
        assertEquals("SERVICE_BIND_TIMEOUT", HandsErrorText.code("SERVICE_BIND_TIMEOUT"))
        assertEquals("SERVICE_START", HandsErrorText.kind("SERVICE_BIND_FAILED").name)
    }

    @Test
    fun `main display contention is explained even inside an exception message`() {
        assertEquals(HandsErrorKind.APP_WITH_USER,
            HandsErrorText.kind("java.lang.IllegalStateException: APP_WITH_USER"))
    }

    @Test
    fun `device blockers keep their actionable categories`() {
        val cases = mapOf(
            "SHIZUKU_REQUIRED" to HandsErrorKind.SHIZUKU,
            "INPUT_BLOCKED_SCREEN_OFF" to HandsErrorKind.SCREEN_OFF,
            "THERMAL_PAUSED" to HandsErrorKind.THERMAL,
            "APP_NOT_AUTHORIZED" to HandsErrorKind.APP_AUTHORIZATION,
            "APP_AUTHORIZATION_REQUIRED" to HandsErrorKind.APP_AUTHORIZATION,
            "ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY" to HandsErrorKind.UNSUPPORTED,
            "USER_ACTION_REQUIRED" to HandsErrorKind.USER_ACTION,
            "focus_locked" to HandsErrorKind.FOCUS_LOCKED,
        )
        cases.forEach { (code, expected) -> assertEquals(code, expected, HandsErrorText.kind(code)) }
    }

    @Test
    fun `unsupported variants share a user facing explanation`() {
        listOf("UNSUPPORTED_APP", "INPUT_UNSUPPORTED", "INDEPENDENT_FOCUS_UNAVAILABLE", "IME_ISOLATION_UNAVAILABLE", "DESTROY_CONTENT_UNAVAILABLE").forEach {
            assertEquals(HandsErrorKind.UNSUPPORTED, HandsErrorText.kind(it))
        }
    }

    @Test
    fun `unrecognized failure text has no raw detail exposure`() {
        assertEquals(HandsErrorKind.GENERIC, HandsErrorText.kind("Network failed with private diagnostic text"))
        assertNull(HandsErrorText.code("Network failed with private diagnostic text"))
        assertEquals("DISPLAY_CLOSED", HandsErrorText.code("DISPLAY_CLOSED: long technical detail"))
    }

    @Test
    fun `stopped or superseded success cannot display a completed answer`() {
        listOf("stopped", "paused", "running", "failed", "needs_user").forEach {
            assertNull(HandsErrorText.completedAnswer(it, "Earlier completed answer"))
        }
        assertEquals("Verified result", HandsErrorText.completedAnswer("done", "Verified result"))
        assertNull(HandsErrorText.completedAnswer("done", "  "))
    }
}
