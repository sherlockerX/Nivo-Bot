package io.github.nanomuse.hands.vscreen

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/** 启动占位覆盖尚无controller、取消与旧finally的交错。 */
class ScreenStartGateTest {
    @Test
    fun should_rejectSecondStart_when_firstHasNoControllerYet() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        assertFailure("BUSY") { gate.reserve("chat-b", "run-b") }
        gate.requireCurrent(first)
    }

    @Test
    fun should_rejectCreation_when_sessionCancelledDuringForegroundWait() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        assertEquals("run-a", gate.cancelSession("chat-a"))
        assertFailure("CONTROL_CHANGED") { gate.requireCurrent(first) }
    }

    @Test
    fun should_keepSlotUntilFinally_when_cancelledStartIsStillUnwinding() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        gate.cancelRun("run-a")
        assertFailure("BUSY") { gate.reserve("chat-a", "run-b") }
        gate.finish(first)
        gate.requireCurrent(gate.reserve("chat-a", "run-b"))
    }

    @Test
    fun should_preserveNewStart_when_oldFinallyArrivesLate() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        gate.finish(first)
        val next = gate.reserve("chat-a", "run-b")
        gate.finish(first)
        gate.requireCurrent(next)
    }

    @Test
    fun should_preserveOtherSession_when_unrelatedSessionIsCancelled() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        assertNull(gate.cancelSession("chat-b"))
        gate.requireCurrent(first)
    }

    @Test
    fun should_preserveNewRun_when_oldCleanupUsesCapturedRunId() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        gate.finish(first)
        val next = gate.reserve("chat-a", "run-b")
        assertNull(gate.cancelRun("run-a"))
        gate.requireCurrent(next)
    }

    @Test
    fun should_cancelPendingTask_when_accountInvalidatesBeforeTaskStateExists() {
        val gate = ScreenStartGate()
        val first = gate.reserve("chat-a", "run-a")
        assertEquals("run-a", gate.cancelAll())
        assertFailure("CONTROL_CHANGED") { gate.requireCurrent(first) }
    }

    @Test
    fun should_acceptOnlyOneReservation_when_toolsArriveTogether() {
        val gate = ScreenStartGate()
        val begin = CountDownLatch(1)
        val done = CountDownLatch(2)
        val accepted = AtomicInteger()
        val rejected = AtomicInteger()
        repeat(2) { index ->
            Thread {
                begin.await()
                runCatching { gate.reserve("chat-$index", "run-$index") }
                    .onSuccess { accepted.incrementAndGet() }
                    .onFailure { rejected.incrementAndGet() }
                done.countDown()
            }.start()
        }
        begin.countDown()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertEquals(1, accepted.get())
        assertEquals(1, rejected.get())
    }

    private fun assertFailure(message: String, block: () -> Unit) {
        val problem = runCatching(block).exceptionOrNull()
        assertTrue(problem is IllegalStateException)
        assertEquals(message, problem?.message)
    }
}
