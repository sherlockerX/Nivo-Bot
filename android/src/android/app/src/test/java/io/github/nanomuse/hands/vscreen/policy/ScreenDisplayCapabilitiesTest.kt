package io.github.nanomuse.hands.vscreen.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证探测按能力而非厂商或较新版本号放行，任何隔离能力缺失都不能产生降级屏幕。 */
class ScreenDisplayCapabilitiesTest {
    private val requested = mapOf(
        "VIRTUAL_DISPLAY_FLAG_PUBLIC" to 1,
        "VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY" to 8,
        "VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH" to 64,
        "VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL" to 256,
        "VIRTUAL_DISPLAY_FLAG_TRUSTED" to 1024,
        "VIRTUAL_DISPLAY_FLAG_OWN_FOCUS" to 16384,
        "VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED" to 65536,
    )
    private val actual = mapOf(
        "FLAG_TRUSTED" to 128,
        "FLAG_OWN_FOCUS" to 16384,
        "FLAG_STEAL_TOP_FOCUS_DISABLED" to 65536,
    )

    /** API30起才具备本链路必需的按显示器无障碍截图能力，之后继续逐项核验。 */
    @Test
    fun should_allowCapabilityProbe_when_platformSupportsDisplayScreenshots() {
        assertFalse(ScreenDisplayCapabilities.canProbe(29))
        listOf(30, 31, 33, 34, 36).forEach { assertTrue(ScreenDisplayCapabilities.canProbe(it)) }
    }

    /** 所有请求能力必须同时具备，不能仅因设备版本较新就省略探测。 */
    @Test
    fun should_requestAllIsolationFlags_when_everyFieldExists() {
        val result = ScreenDisplayCapabilities.requestedFlags(requested::get)
        assertNull(result.failureCode)
        assertEquals(requested.values.fold(0) { mask, flag -> mask or flag }, result.flags)
    }

    /** 请求字段缺失时不返回不完整位掩码，杜绝共享焦点或主屏镜像回退。 */
    @Test
    fun should_refuseCreation_when_anyRequiredFieldIsMissing() {
        requested.keys.forEach { missing ->
            val result = ScreenDisplayCapabilities.requestedFlags((requested - missing)::get)
            val expected = when (missing) {
                "VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH" -> "INPUT_UNSUPPORTED"
                "VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL" -> "DESTROY_CONTENT_UNAVAILABLE"
                else -> "INDEPENDENT_FOCUS_UNAVAILABLE"
            }
            assertEquals(missing, expected, result.failureCode)
            assertEquals(missing, 0, result.flags)
        }
    }

    /** 字段存在但没有有效位或与其他能力复用时，不能视为已获得该能力。 */
    @Test
    fun should_refuseCreation_when_platformReturnsInvalidOrAliasedFlags() {
        listOf(0, -1, 3, 1).forEach { invalid ->
            val flags = requested + ("VIRTUAL_DISPLAY_FLAG_OWN_FOCUS" to invalid)
            val result = ScreenDisplayCapabilities.requestedFlags(flags::get)
            assertEquals("INDEPENDENT_FOCUS_UNAVAILABLE", result.failureCode)
            assertEquals(0, result.flags)
        }
    }

    /** 创建标志与系统实际显示标志不同，必须使用后者确认能力。 */
    @Test
    fun should_checkActualDisplayFlags_when_creationWasAccepted() {
        val actualMask = actual.values.fold(0) { mask, flag -> mask or flag }
        assertNull(ScreenDisplayCapabilities.focusFailure(actualMask, actual::get))
        assertEquals("INDEPENDENT_FOCUS_UNAVAILABLE",
            ScreenDisplayCapabilities.focusFailure(requested.values.fold(0) { mask, flag -> mask or flag }, actual::get))
    }

    /** 任一焦点能力被系统移除，之后的动作必须被拒绝。 */
    @Test
    fun should_refuseInput_when_anyActualFocusFlagDisappears() {
        val actualMask = actual.values.fold(0) { mask, flag -> mask or flag }
        actual.values.forEach { missing ->
            assertEquals("INDEPENDENT_FOCUS_UNAVAILABLE",
                ScreenDisplayCapabilities.focusFailure(actualMask and missing.inv(), actual::get))
        }
    }

    /** 无法读出真实能力时不能假定与请求值相同。 */
    @Test
    fun should_refuseInput_when_actualFlagDefinitionsAreUnavailable() {
        val actualMask = actual.values.fold(0) { mask, flag -> mask or flag }
        actual.keys.forEach { missing ->
            assertEquals("INDEPENDENT_FOCUS_UNAVAILABLE",
                ScreenDisplayCapabilities.focusFailure(actualMask, (actual - missing)::get))
        }
    }

    /** 系统可以携带其他显示能力，额外标志不影响已验证的隔离能力。 */
    @Test
    fun should_preserveExtraFlags_when_allRequiredFocusFlagsRemain() {
        val actualMask = actual.values.fold(0) { mask, flag -> mask or flag }
        assertNull(ScreenDisplayCapabilities.focusFailure(actualMask or 2, actual::get))
    }
}
