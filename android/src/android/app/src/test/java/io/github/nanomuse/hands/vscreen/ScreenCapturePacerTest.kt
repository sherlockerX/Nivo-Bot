package io.github.nanomuse.hands.vscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 截图等待必须响应动态热状态、控制取消与单调时钟异常，不能提前占用下一次请求。 */
class ScreenCapturePacerTest {
    @Test
    fun should_requestImmediately_when_firstCaptureStartsAtZero() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        var checks = 0

        pacer.awaitTurn({ 400 }) { checks++ }

        assertEquals(0L, clock.now)
        assertTrue(clock.sleeps.isEmpty())
        assertEquals(1, checks)
    }

    @Test
    fun should_allowDistinctRequests_when_eachIntervalHasElapsed() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        val requestedAt = mutableListOf<Long>()

        repeat(3) {
            pacer.awaitTurn({ 400 }) { }
            requestedAt += clock.now
        }

        assertEquals(listOf(0L, 400L, 800L), requestedAt)
    }

    @Test
    fun should_recheckReadinessAtMostEveryHundredMilliseconds_when_waiting() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }
        val checkedAt = mutableListOf<Long>()

        pacer.awaitTurn({ 450 }) { checkedAt += clock.now }

        assertEquals(listOf(100L, 100L, 100L, 100L, 50L), clock.sleeps)
        assertEquals(listOf(0L, 100L, 200L, 300L, 400L, 450L), checkedAt)
    }

    @Test
    fun should_extendWait_when_thermalPolicyRaisesIntervalDuringWait() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }
        var interval = 400L

        pacer.awaitTurn({ interval }) {
            if (clock.now >= 100) interval = 1_000
        }

        assertEquals(1_000L, clock.now)
        assertEquals(10, clock.sleeps.size)
    }

    @Test
    fun should_useRecoveredInterval_when_thermalPolicyFallsDuringWait() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 1_000 }) { }
        var interval = 1_000L

        pacer.awaitTurn({ interval }) {
            if (clock.now >= 100) interval = 400
        }

        assertEquals(400L, clock.now)
    }

    @Test
    fun should_keepFirstRequestAvailable_when_readinessRejectsBeforeStarting() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        val cancelled = IllegalStateException("CONTROL_CHANGED")

        val failure = assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 400 }) { throw cancelled }
        }
        assertSame(cancelled, failure)
        pacer.awaitTurn({ 400 }) { }

        assertEquals(0L, clock.now)
        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun should_notAdvanceLastRequest_when_controlIsCancelledDuringWait() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }

        val failure = assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 400 }) {
                check(clock.now < 200) { "CONTROL_CHANGED" }
            }
        }
        assertEquals("CONTROL_CHANGED", failure.message)
        assertEquals(200L, clock.now)
        pacer.awaitTurn({ 400 }) { }

        assertEquals(400L, clock.now)
    }

    @Test
    fun should_rejectWithoutAnotherSleep_when_criticalThermalStateAppearsDuringWait() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }

        val failure = assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 1_000 }) {
                check(clock.now < 100) { "THERMAL_PAUSED" }
            }
        }

        assertEquals("THERMAL_PAUSED", failure.message)
        assertEquals(listOf(100L), clock.sleeps)
        pacer.awaitTurn({ 400 }) { }
        assertEquals(400L, clock.now)
    }

    @Test
    fun should_checkReadinessBeforeIssuing_when_intervalHasJustCompleted() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }
        clock.now = 400

        assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 400 }) { error("THERMAL_PAUSED") }
        }
        pacer.awaitTurn({ 400 }) { }

        assertEquals(400L, clock.now)
        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun should_rejectNonPositiveIntervals_when_requesting() {
        listOf(0L, -1L).forEach { interval ->
            val clock = FakeClock()
            val pacer = clock.pacer()

            assertThrows(IllegalArgumentException::class.java) {
                pacer.awaitTurn({ interval }) { }
            }
            pacer.awaitTurn({ 400 }) { }

            assertTrue(clock.sleeps.isEmpty())
        }
    }

    @Test
    fun should_rejectAndPreserveLastRequest_when_intervalBecomesInvalidDuringWait() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }

        assertThrows(IllegalArgumentException::class.java) {
            pacer.awaitTurn({ if (clock.now < 100) 400L else 0L }) { }
        }
        assertEquals(100L, clock.now)
        pacer.awaitTurn({ 400 }) { }

        assertEquals(400L, clock.now)
    }

    @Test
    fun should_rejectBackwardsClock_when_timeRegressesBetweenRequests() {
        val clock = FakeClock(1_000)
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }
        clock.now = 999

        assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 400 }) { }
        }
        clock.now = 1_400
        pacer.awaitTurn({ 400 }) { }

        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun should_rejectBackwardsClock_when_timeRegressesDuringWaitAboveLastRequest() {
        var now = 0L
        var sleepCount = 0
        val pacer = ScreenCapturePacer({ now }) { duration ->
            sleepCount++
            now = if (sleepCount == 2) 50 else now + duration
        }
        pacer.awaitTurn({ 400 }) { }

        assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 400 }) { }
        }
        assertEquals(50L, now)
        assertEquals(2, sleepCount)
        now = 400
        pacer.awaitTurn({ 400 }) { }
        assertEquals(2, sleepCount)
    }

    @Test
    fun should_rejectNegativeClock_when_firstRequestStarts() {
        val clock = FakeClock(-1)
        val pacer = clock.pacer()

        assertThrows(IllegalStateException::class.java) {
            pacer.awaitTurn({ 400 }) { }
        }
        clock.now = 0
        pacer.awaitTurn({ 400 }) { }

        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun should_avoidDeadlineOverflow_when_clockApproachesMaximumValue() {
        val clock = FakeClock(Long.MAX_VALUE - 400)
        val pacer = clock.pacer()
        pacer.awaitTurn({ 400 }) { }

        pacer.awaitTurn({ 400 }) { }

        assertEquals(Long.MAX_VALUE, clock.now)
        assertEquals(listOf(100L, 100L, 100L, 100L), clock.sleeps)
    }

    @Test
    fun should_rejectFirstRequest_when_workerIsAlreadyInterrupted() {
        val clock = FakeClock()
        val pacer = clock.pacer()
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedException::class.java) {
                pacer.awaitTurn({ 400 }) { }
            }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }

        pacer.awaitTurn({ 400 }) { }
        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun should_preserveInterruptionAndLastRequest_when_sleepIsInterrupted() {
        var now = 0L
        var interruptNextSleep = true
        val pacer = ScreenCapturePacer({ now }) { duration ->
            if (interruptNextSleep) throw InterruptedException("cancelled")
            now += duration
        }
        pacer.awaitTurn({ 400 }) { }
        try {
            assertThrows(InterruptedException::class.java) {
                pacer.awaitTurn({ 400 }) { }
            }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        interruptNextSleep = false
        pacer.awaitTurn({ 400 }) { }

        assertEquals(400L, now)
    }

    /** 用受控单调时钟记录每段等待，测试不依赖真实休眠或Android运行时。 */
    private class FakeClock(var now: Long = 0L) {
        val sleeps = mutableListOf<Long>()

        /** 每次休眠只推进注入的时钟，使等待边界可精确断言。 */
        fun pacer() = ScreenCapturePacer({ now }) { duration ->
            sleeps += duration
            now += duration
        }
    }
}
