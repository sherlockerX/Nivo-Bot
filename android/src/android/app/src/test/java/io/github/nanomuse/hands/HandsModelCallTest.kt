package io.github.nanomuse.hands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 验证副屏模型调用的正常返回、即时取消和硬截止。 */
class HandsModelCallTest {
    /** 在登记请求时发生暂停，不能向服务商发送已失效的请求。 */
    @Test
    fun should_skipRequest_when_pausedDuringRegistration() {
        val paused = AtomicBoolean(false)
        val started = CountDownLatch(1)
        val active = AtomicReference<HandsDecisionHandle?>(null)
        val parent = Job()
        try {
            HandsModelCall.await(
                parentJob = parent,
                timeoutMs = 2_000L,
                onAttach = { active.set(it); paused.set(true) },
                shouldCancel = {
                    // 给错误地提前启动的协程留出执行机会。
                    started.await(300, TimeUnit.MILLISECONDS)
                    paused.get()
                },
                onDetach = { active.compareAndSet(it, null) },
            ) { started.countDown() }
            fail("暂停后仍发出了请求")
        } catch (_: CancellationException) {
            assertEquals(1L, started.count)
            assertNull(active.get())
            assertTrue(parent.isActive)
        } finally {
            parent.cancel()
        }
    }

    /** 正常完成会返回模型文本并解除活动请求登记。 */
    @Test
    fun shouldReturnReplyAndDetachHandle_whenModelCallCompletes() {
        val parent = Job()
        val active = AtomicReference<HandsDecisionHandle?>(null)
        val reply = HandsModelCall.await(
            parentJob = parent,
            timeoutMs = 2_000L,
            onAttach = active::set,
            onDetach = { active.compareAndSet(it, null) },
        ) { "完成" }

        assertEquals("完成", reply)
        assertNull(active.get())
    }

    /** 底层阻塞调用忽略协程取消时，停止仍会唤醒任务线程。 */
    @Test
    fun shouldUnblockCaller_whenActiveHandleIsCancelled() {
        val parent = Job()
        val active = AtomicReference<HandsDecisionHandle?>(null)
        val started = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        val cancelWorker = Thread {
            if (started.await(2, TimeUnit.SECONDS)) active.get()?.cancel()
        }
        cancelWorker.start()
        val startedAt = System.nanoTime()
        try {
            HandsModelCall.await<String>(
                parentJob = parent,
                timeoutMs = 5_000L,
                graceMs = 2_000L,
                onAttach = active::set,
                onDetach = { active.compareAndSet(it, null) },
            ) {
                started.countDown()
                releaseWorker.await()
                "迟到的回答"
            }
            fail("预期取消当前请求")
        } catch (_: CancellationException) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertTrue("取消耗时${elapsedMs}ms", elapsedMs < 1_500L)
        } finally {
            releaseWorker.countDown()
            cancelWorker.join(2_000L)
        }
        assertNull(active.get())
    }

    /** 底层调用不响应超时取消时，硬截止仍会释放等待线程。 */
    @Test
    fun shouldStopWaiting_whenBlockingModelCallExceedsHardDeadline() {
        val parent = Job()
        val releaseWorker = CountDownLatch(1)
        val startedAt = System.nanoTime()
        try {
            HandsModelCall.await<String>(
                parentJob = parent,
                timeoutMs = 120L,
                graceMs = 120L,
            ) {
                releaseWorker.await()
                "永远不会按时返回"
            }
            fail("预期触发请求截止时间")
        } catch (_: TimeoutException) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertTrue("截止时间耗时${elapsedMs}ms", elapsedMs < 1_500L)
        } finally {
            releaseWorker.countDown()
        }
    }
}
