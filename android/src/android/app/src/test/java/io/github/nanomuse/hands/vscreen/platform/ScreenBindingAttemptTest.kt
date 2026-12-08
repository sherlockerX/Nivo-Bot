package io.github.nanomuse.hands.vscreen.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 覆盖后台绑定的固定截止、取消唤醒、迟到回调和SDK清理顺序。 */
class ScreenBindingAttemptTest {
    @Test
    fun should_acceptSlowStartup_when_callbackArrivesBeforeDeadline() {
        val attempt = attempt()
        assertTrue(attempt.beginDispatch(1_000))
        assertTrue(attempt.acceptConnected(30_999))
        assertEquals(null, attempt.awaitConnection { 31_001 })
        assertTrue(attempt.isConnected())
    }

    @Test
    fun should_rejectCallback_when_deadlineHasArrived() {
        val attempt = attempt()
        assertTrue(attempt.beginDispatch(1_000))
        assertFalse(attempt.acceptConnected(31_000))
        assertEquals("TIMEOUT", attempt.awaitConnection { 31_000 })
    }

    @Test
    fun should_rejectQueuedStart_when_mainThreadWasDelayedPastDeadline() {
        val attempt = attempt()
        assertFalse(attempt.beginDispatch(31_001))
        assertEquals("TIMEOUT", attempt.awaitConnection { 31_001 })
    }

    @Test
    fun should_rejectQueuedStart_when_clientWasClosedFirst() {
        val attempt = attempt()
        attempt.cancel("CLIENT_CLOSED")
        assertFalse(attempt.beginDispatch(1_100))
        assertFalse(attempt.acceptConnected(1_200))
        assertEquals("CLIENT_CLOSED", attempt.awaitConnection { 1_300 })
    }

    @Test
    fun should_keepRetryAlive_when_oldCallbackArrivesAfterCancellation() {
        val previous = attempt()
        assertTrue(previous.beginDispatch(1_000))
        previous.cancel("TIMEOUT")
        val current = attempt()
        assertNotEquals(previous.tag, current.tag)
        assertTrue(current.beginDispatch(1_200))
        assertFalse(previous.acceptConnected(1_300))
        previous.cancel("SERVICE_DISCONNECTED")
        assertTrue(current.acceptConnected(1_400))
        assertEquals(null, current.awaitConnection { 1_500 })
        assertEquals("TIMEOUT", previous.awaitConnection { 1_500 })
    }

    @Test
    fun should_wakeWaiter_when_cancelledWithoutWaitingForDeadline() {
        val attempt = attempt()
        val started = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val outcome = AtomicReference<String?>()
        val worker = Thread {
            started.countDown()
            outcome.set(attempt.awaitConnection { 1_000 })
            completed.countDown()
        }
        worker.start()
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS))
            awaitWaiting(worker)
            attempt.cancel("CLIENT_CLOSED")
            assertTrue(completed.await(1, TimeUnit.SECONDS))
            assertEquals("CLIENT_CLOSED", outcome.get())
        } finally {
            worker.interrupt()
            worker.join(1_000)
        }
    }

    @Test
    fun should_cancelAndPreserveInterruption_when_waiterIsInterrupted() {
        val attempt = attempt()
        val started = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val preserved = AtomicBoolean(false)
        val worker = Thread {
            started.countDown()
            try {
                attempt.awaitConnection { 1_000 }
            } catch (_: InterruptedException) {
                preserved.set(Thread.currentThread().isInterrupted)
            } finally {
                completed.countDown()
            }
        }
        worker.start()
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS))
            awaitWaiting(worker)
            worker.interrupt()
            assertTrue(completed.await(1, TimeUnit.SECONDS))
            assertTrue(preserved.get())
            assertFalse(attempt.beginDispatch(1_100))
            assertFalse(attempt.acceptConnected(1_200))
        } finally {
            worker.interrupt()
            worker.join(1_000)
        }
    }

    @Test
    fun should_preventReadyPublication_when_closedAfterConnection() {
        val attempt = attempt()
        assertTrue(attempt.beginDispatch(1_000))
        assertTrue(attempt.acceptConnected(1_100))
        attempt.cancel("CLIENT_CLOSED")
        assertFalse(attempt.isConnected())
        assertEquals("CLIENT_CLOSED", attempt.awaitConnection { 1_200 })
    }

    @Test
    fun should_destroyService_when_detachingCallbackThrows() {
        val calls = mutableListOf<String>()
        val outcome = attempt().cleanup(
            detach = { calls += "detach"; throw IllegalStateException("remote unavailable") },
            destroy = { calls += "destroy" },
        )
        assertTrue(outcome.isFailure)
        assertEquals(listOf("detach", "destroy"), calls)
    }

    @Test
    fun should_cleanupOnlyOnce_when_disconnectAndDeathBothArrive() {
        val attempt = attempt()
        val calls = mutableListOf<String>()
        repeat(2) {
            attempt.cleanup(detach = { calls += "detach" }, destroy = { calls += "destroy" })
        }
        assertEquals(listOf("detach", "destroy"), calls)
    }

    @Test
    fun should_cleanupOnlyOnce_when_concurrentCleanupArrivesDuringDetach() {
        val attempt = attempt()
        val detaching = CountDownLatch(1)
        val allowDetach = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        val detachedCount = AtomicInteger()
        val destroyedCount = AtomicInteger()
        val first = Thread {
            attempt.cleanup(
                detach = {
                    detachedCount.incrementAndGet()
                    detaching.countDown()
                    allowDetach.await()
                },
                destroy = { destroyedCount.incrementAndGet() },
            )
        }
        val second = Thread {
            attempt.cleanup(
                detach = { detachedCount.incrementAndGet() },
                destroy = { destroyedCount.incrementAndGet() },
            )
            secondDone.countDown()
        }
        first.start()
        try {
            assertTrue(detaching.await(1, TimeUnit.SECONDS))
            second.start()
            assertTrue(secondDone.await(1, TimeUnit.SECONDS))
            assertEquals(1, detachedCount.get())
            assertEquals(0, destroyedCount.get())
        } finally {
            allowDetach.countDown()
            first.join(1_000)
            second.join(1_000)
        }
        assertEquals(1, detachedCount.get())
        assertEquals(1, destroyedCount.get())
    }

    @Test
    fun should_rejectStart_when_monotonicClockMovesBackwards() {
        val attempt = attempt()
        assertFalse(attempt.beginDispatch(999))
        assertEquals("TIMEOUT", attempt.awaitConnection { 999 })
    }

    @Test
    fun should_timeoutWaiter_when_noCallbackArrives() {
        val startedAt = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
        val attempt = ScreenBindingAttempt(startedAt, 20, "TIMEOUT")
        assertEquals("TIMEOUT", attempt.awaitConnection {
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
        })
        assertFalse(attempt.acceptConnected(startedAt + 21))
    }

    private fun attempt() = ScreenBindingAttempt(1_000, 30_000, "TIMEOUT")

    private fun awaitWaiting(worker: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
        while (worker.state != Thread.State.WAITING && worker.state != Thread.State.TIMED_WAITING) {
            if (System.nanoTime() >= deadline) throw AssertionError("等待线程未进入阻塞等待")
            Thread.yield()
        }
    }
}
