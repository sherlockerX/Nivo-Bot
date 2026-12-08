package io.github.nanomuse.hands.vscreen.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证特权服务在执行Android调用之前的拒绝规则。 */
class ScreenServiceRulesTest {
    @Test
    fun should_rejectMainAndForeignDisplay_when_targetDoesNotMatch() {
        assertEquals("DISPLAY_TARGET_UNCONFIRMED", ScreenServiceRules.target(0, 0, 1, 1))
        assertEquals("DISPLAY_TARGET_UNCONFIRMED", ScreenServiceRules.target(8, 9, 1, 1))
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.target(8, 8, 2, 1))
        assertNull(ScreenServiceRules.target(8, 8, 2, 2))
    }

    @Test
    fun should_requireExactEpochAndLiveDeadline_when_inputArrives() {
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.input(3, 4, 500, 450, 100, true))
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.input(3, 2, 500, 450, 100, true))
        assertEquals("USER_STOPPED", ScreenServiceRules.input(3, 3, 500, 450, 100, false))
        assertEquals("LEASE_EXPIRED", ScreenServiceRules.input(3, 3, 100, 100, 100, true))
        assertEquals("ACTION_EXPIRED", ScreenServiceRules.input(3, 3, 500, 100, 100, true))
        assertEquals("INVALID_ACTION", ScreenServiceRules.input(3, 3, 500, 501, 100, true))
        assertNull(ScreenServiceRules.input(3, 3, 500, 450, 100, true))
    }

    @Test
    fun should_rejectExpiredRenewal_when_sameEpochIsReused() {
        assertEquals("LEASE_EXPIRED", ScreenServiceRules.renew(4, 4, 100, 600, 100, true))
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.renew(4, 3, 500, 600, 100, true))
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.renew(4, 4, 500, 600, 100, false))
        assertEquals("INVALID_LEASE", ScreenServiceRules.renew(4, 5, 100, 5_101, 100, true))
        assertNull(ScreenServiceRules.renew(4, 5, 100, 600, 100, false))
    }

    @Test
    fun should_rejectUnsafeCoordinatesAndDurations_when_gestureIsParsed() {
        assertEquals("INVALID_ACTION", ScreenServiceRules.point(-1, 4, 720, 1280))
        assertEquals("INVALID_ACTION", ScreenServiceRules.point(720, 4, 720, 1280))
        assertNull(ScreenServiceRules.point(719, 1279, 720, 1280))
        assertEquals("INVALID_ACTION", ScreenServiceRules.duration(0))
        assertEquals("INVALID_ACTION", ScreenServiceRules.duration(3_001))
        assertNull(ScreenServiceRules.duration(1_500))
    }

    @Test
    fun should_requireObservedTargetAndDeclineMainScreenConflict_when_actionStarts() {
        assertEquals("REREAD_REQUIRED", ScreenServiceRules.top(null, "a.b", false))
        assertEquals("REREAD_REQUIRED", ScreenServiceRules.top("a.b", "a.c", false))
        assertEquals("APP_WITH_USER", ScreenServiceRules.top("a.b", "a.b", true))
        assertNull(ScreenServiceRules.top("a.b", "a.b", false))
    }

    @Test
    fun should_rejectUnboundedSurfacesAndGlobalKeys_when_requestIsParsed() {
        assertEquals("INVALID_DISPLAY_CONFIG", ScreenServiceRules.size(10_000, 10_000, 320))
        assertEquals("INVALID_DISPLAY_CONFIG", ScreenServiceRules.size(720, 1280, 0))
        assertNull(ScreenServiceRules.size(720, 1280, 320))
        assertEquals("ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY", ScreenServiceRules.key(3))
        assertEquals("ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY", ScreenServiceRules.key(26))
        assertNull(ScreenServiceRules.key(4))
        assertNull(ScreenServiceRules.key(66))
    }

    @Test
    fun should_refuseOldExpectation_when_controlOrObservationHasChanged() {
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.expectation(8, 8, 4, 3))
        assertEquals("CONTROL_CHANGED", ScreenServiceRules.expectation(8, 7, 4, 4))
        assertNull(ScreenServiceRules.expectation(8, 8, 4, 4))
        assertEquals("REREAD_REQUIRED", ScreenServiceRules.observation(3, 4, "a.b/.Main", "a.b/.Main"))
        assertEquals("REREAD_REQUIRED", ScreenServiceRules.observation(3, 3, "a.b/.Main", "a.b/.Pay"))
        assertNull(ScreenServiceRules.observation(-1, -1, null, null))
        assertNull(ScreenServiceRules.observation(3, 3, "a.b/.Main", "a.b/.Main"))
    }

    @Test
    fun should_preserveResumedLease_when_oldOrUnknownRevocationArrives() {
        assertTrue(ScreenServiceRules.canRevoke(3, 3))
        assertFalse(ScreenServiceRules.canRevoke(4, 3))
        assertFalse(ScreenServiceRules.canRevoke(4, 0))
        assertFalse(ScreenServiceRules.canRevoke(0, 0))
        assertFalse(ScreenServiceRules.canRevoke(4, 5))
        val isNewLeaseAllowed = !ScreenServiceRules.canRevoke(4, 3)
        assertNull(ScreenServiceRules.input(4, 4, 500, 450, 100, isNewLeaseAllowed))
    }

    @Test
    fun should_preserveNewLocalControl_when_oldRpcTimesOut() {
        assertFalse(ScreenServiceRules.shouldInvalidateLocal(8, 7, 3, 3))
        assertFalse(ScreenServiceRules.shouldInvalidateLocal(8, 8, 4, 3))
        assertTrue(ScreenServiceRules.shouldInvalidateLocal(8, 8, 3, 3))
        assertTrue(ScreenServiceRules.shouldInvalidateLocal(8, 8, 3, 4))
    }
}
