package io.github.nanomuse.hands.vscreen

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证实际截图交接使用的资源所有权；只替换耗时转换，不依赖Android位图。 */
class ScreenCaptureRequestTest {
    /** 成功交付后输入只关闭一次，结果由调用方持有，不被请求回收。 */
    @Test
    fun should_transferOutput_when_conversionCompletesBeforeDeadline() {
        val input = Resource()
        val output = Resource()
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { it.run() }, Resource::close)
        request.submit(input) { output }
        assertEquals(output, request.await(1))
        request.close()
        assertEquals(1, input.closed.get())
        assertEquals(0, output.closed.get())
        output.close()
    }

    /** 转换器繁忙时不能将持有平台缓冲的任务静默丢弃。 */
    @Test
    fun should_closeInput_when_executorRejectsConversion() {
        val input = Resource()
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { throw RejectedExecutionException() }, Resource::close)
        request.submit(input) { error("Rejected conversion must not run") }
        assertFailure("FRAME_BUSY") { request.await(1) }
        assertEquals(1, input.closed.get())
    }

    /** 截图在超时后才返回时立即关闭输入，不能再发起昂贵转换。 */
    @Test
    fun should_closeLateInput_when_waitAlreadyTimedOut() {
        val input = Resource()
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { error("Late input must not be submitted") }, Resource::close)
        assertFailure("FRAME_TIMEOUT") { request.await(0) }
        request.submit(input) { error("Late input must not be converted") }
        assertEquals(1, input.closed.get())
    }

    /** 已交给转换器但还未执行的任务，超时后只释放缓冲。 */
    @Test
    fun should_skipConversion_when_timeoutPrecedesWorkerStart() {
        val input = Resource()
        var queued: Runnable? = null
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { queued = it }, Resource::close)
        request.submit(input) { error("Expired request must not be converted") }
        assertFailure("FRAME_TIMEOUT") { request.await(0) }
        checkNotNull(queued).run()
        assertEquals(1, input.closed.get())
    }

    /** native复制无法强行中断，超时后完成的副本仍必须回收，且等待方及时返回。 */
    @Test
    fun should_disposeLateOutput_when_timeoutOccursDuringConversion() {
        val input = Resource()
        val output = Resource()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var worker: Thread? = null
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { worker = thread { it.run() } }, Resource::close)
        request.submit(input) {
            started.countDown()
            check(release.await(2, TimeUnit.SECONDS))
            output
        }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertFailure("FRAME_TIMEOUT") { request.await(0) }
        } finally {
            release.countDown()
            worker?.join(2_000)
        }
        assertEquals(1, input.closed.get())
        assertEquals(1, output.closed.get())
    }

    /** 重复成功回调的第二份缓冲仍要关闭，但不能覆盖首份结果。 */
    @Test
    fun should_closeDuplicateInput_when_resultAlreadyArrived() {
        val first = Resource()
        val duplicate = Resource()
        val output = Resource()
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { it.run() }, Resource::close)
        request.submit(first) { output }
        request.submit(duplicate) { error("Duplicate input must not be converted") }
        assertEquals(output, request.await(1))
        assertEquals(1, first.closed.get())
        assertEquals(1, duplicate.closed.get())
    }

    /** 转换异常必须释放平台缓冲，并向等待方报告明确的格式失败。 */
    @Test
    fun should_closeInput_when_conversionThrows() {
        val input = Resource()
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { it.run() }, Resource::close)
        request.submit(input) { throw IllegalArgumentException("Unsupported format") }
        assertFailure("FRAME_FORMAT_UNSUPPORTED") { request.await(1) }
        assertEquals(1, input.closed.get())
    }

    /** 发布后、领取前取消，结果由请求负责回收。 */
    @Test
    fun should_disposeUnclaimedOutput_when_ownerClosesRequest() {
        val input = Resource()
        val output = Resource()
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { it.run() }, Resource::close)
        request.submit(input) { output }
        request.close()
        request.close()
        assertEquals(1, input.closed.get())
        assertEquals(1, output.closed.get())
    }

    /** 平台失败可与转换并发，迟到成功不能覆盖首个失败。 */
    @Test
    fun should_preserveFailure_when_conversionWasAcceptedEarlier() {
        val input = Resource()
        var queued: Runnable? = null
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { queued = it }, Resource::close)
        request.submit(input) { error("Failed request must not be converted") }
        request.fail("FRAME_UNAVAILABLE_1")
        checkNotNull(queued).run()
        assertFailure("FRAME_UNAVAILABLE_1") { request.await(1) }
        assertEquals(1, input.closed.get())
    }

    /** 等待线程被停止时也要移交关闭职责，迟到的native结果不能泄漏。 */
    @Test
    fun should_preserveInterruptAndDispose_when_waiterIsInterrupted() {
        val input = Resource()
        val output = Resource()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var worker: Thread? = null
        val request = ScreenCaptureRequest<Resource, Resource>(Executor { worker = thread { it.run() } }, Resource::close)
        request.submit(input) {
            started.countDown()
            check(release.await(2, TimeUnit.SECONDS))
            output
        }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            Thread.currentThread().interrupt()
            val failure = runCatching { request.await(1_000) }.exceptionOrNull()
            assertTrue(failure is InterruptedException)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
            release.countDown()
            worker?.join(2_000)
        }
        assertEquals(1, input.closed.get())
        assertEquals(1, output.closed.get())
    }
    private fun assertFailure(code: String, action: () -> Unit) {
        val failure = runCatching(action).exceptionOrNull()
        assertEquals(code, failure?.message)
    }

    /** 计数资源用于检测重复关闭和遗漏，不模拟交接状态本身。 */
    private class Resource : AutoCloseable {
        val closed = AtomicInteger()
        override fun close() { closed.incrementAndGet() }
    }
}