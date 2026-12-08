package io.github.nanomuse.hands.vscreen

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** 管理异步截图输入与输出的单次所有权，不把超时、重复或迟到资源留给调用方。 */
internal class ScreenCaptureRequest<Input : AutoCloseable, Output : Any>(
    private val executor: Executor,
    private val disposeOutput: (Output) -> Unit,
) : AutoCloseable {
    private val monitor = Any()
    private val done = CountDownLatch(1)
    private var isWaiting = true
    private var hasSubmission = false
    private var isComplete = false
    private var output: Output? = null
    private var failureCode = "FRAME_TIMEOUT"

    /** 提交即移交输入资源；繁忙或迟到时直接关闭，不排队积压平台缓冲。 */
    fun submit(input: Input, convert: (Input) -> Output) {
        val accepted = synchronized(monitor) {
            if (!isWaiting || hasSubmission || isComplete) false else {
                hasSubmission = true
                true
            }
        }
        if (!accepted) {
            input.close()
            return
        }
        try {
            executor.execute { convertAndComplete(input, convert) }
        } catch (_: RejectedExecutionException) {
            input.close()
            fail("FRAME_BUSY")
        }
    }

    /** 平台失败与成功共享完成状态，只有首个完成结果可交付。 */
    fun fail(code: String) {
        synchronized(monitor) {
            if (isWaiting && !isComplete) {
                failureCode = code
                isComplete = true
            }
        }
        done.countDown()
    }

    /** 等待包括排队与转换；超时后不取消正在使用缓冲的native调用。 */
    fun await(timeoutMs: Long): Output = try {
        check(done.await(timeoutMs, TimeUnit.MILLISECONDS)) { "FRAME_TIMEOUT" }
        synchronized(monitor) {
            val result = output ?: error(failureCode)
            output = null
            isWaiting = false
            result
        }
    } catch (problem: InterruptedException) {
        Thread.currentThread().interrupt()
        throw problem
    } finally {
        close()
    }

    /** 结束等待只回收已发布副本；转换中的输入仍由工作线程独占并在finally中关闭。 */
    override fun close() {
        val abandoned = synchronized(monitor) {
            isWaiting = false
            output.also { output = null }
        }
        abandoned?.let(disposeOutput)
        done.countDown()
    }

    private fun convertAndComplete(input: Input, convert: (Input) -> Output) {
        var converted: Output? = null
        var code = "FRAME_FORMAT_UNSUPPORTED"
        try {
            val shouldConvert = synchronized(monitor) { isWaiting && !isComplete }
            if (shouldConvert) converted = convert(input)
        } catch (_: Exception) {
            code = "FRAME_FORMAT_UNSUPPORTED"
        } finally {
            try { input.close() } finally { complete(converted, code) }
        }
    }

    private fun complete(value: Output?, code: String) {
        val transferred = synchronized(monitor) {
            if (!isWaiting || isComplete) false else {
                output = value
                failureCode = code
                isComplete = true
                true
            }
        }
        if (!transferred) value?.let(disposeOutput)
        done.countDown()
    }
}