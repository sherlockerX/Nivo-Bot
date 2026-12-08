package io.github.nanomuse.hands.vscreen.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 资源时限独立于输入租约，宿主仍存活但不运行也不能无限保留显示。 */
class ResourceDeadlineTest {
    @Test
    fun should_keepDisplayBeforeDeadline_when_hostIsPaused() {
        val lifetime = ResourceDeadline.start(10_000)
        assertFalse(lifetime.isExpired(10_000))
        assertFalse(lifetime.isExpired(14_001))
        assertFalse(lifetime.isExpired(1_809_999))
    }

    @Test
    fun should_expireAtThirtyMinutes_when_hostBinderRemainsAlive() {
        val lifetime = ResourceDeadline.start(10_000)
        assertEquals(1_810_000L, lifetime.expiresAtElapsed)
        assertTrue(lifetime.isExpired(1_810_000))
        assertTrue(lifetime.isExpired(1_810_001))
    }

    @Test
    fun should_keepOriginalDeadline_when_inputLeaseWouldRenew() {
        val lifetime = ResourceDeadline.start(10_000)
        repeat(1_800) { elapsedSeconds ->
            assertFalse(lifetime.isExpired(10_000L + elapsedSeconds * 1_000L))
        }
        assertEquals(1_810_000L, lifetime.expiresAtElapsed)
        assertTrue(lifetime.isExpired(1_810_000))
    }

    @Test
    fun should_rejectEarlierClock_when_monotonicOriginHasChanged() {
        val lifetime = ResourceDeadline.start(10_000)
        assertTrue(lifetime.isExpired(9_999))
        assertTrue(lifetime.isExpired(-1))
    }

    @Test
    fun should_expireWithoutOverflow_when_elapsedTimeIsNearLongLimit() {
        val lifetime = ResourceDeadline.start(Long.MAX_VALUE - 10)
        assertEquals(Long.MAX_VALUE, lifetime.expiresAtElapsed)
        assertFalse(lifetime.isExpired(Long.MAX_VALUE - 1))
        assertTrue(lifetime.isExpired(Long.MAX_VALUE))
    }

    @Test(expected = IllegalArgumentException::class)
    fun should_rejectNegativeStart_when_resourceIsCreated() {
        ResourceDeadline.start(-1)
    }
}
