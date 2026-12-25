package io.github.nanomuse.hands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** 单个副屏模型请求的取消入口。 */
internal class HandsDecisionHandle(
    private val decisionJob: Job,
    private val wakeCancelled: () -> Unit,
) {
    /** 取消协程并立即唤醒等待模型结果的运行线程。 */
    fun cancel() {
        wakeCancelled()
        decisionJob.cancel()
    }
}

/** 在网络调用忽略协程取消时，仍能有界等待并退出副屏任务。 */
internal object HandsModelCall {
    private const val HARD_DEADLINE_GRACE_MS = 5_000L

    private sealed interface Outcome<out T> {
        data class Value<T>(val result: T) : Outcome<T>
        data class Failure(val problem: Throwable) : Outcome<Nothing>
    }

    /** 在单独的IO协程中执行模型请求，允许停止、暂停和截止时间唤醒调用线程。 */
    fun <T> await(
        parentJob: Job,
        timeoutMs: Long,
        graceMs: Long = HARD_DEADLINE_GRACE_MS,
        shouldCancel: () -> Boolean = { false },
        onAttach: (HandsDecisionHandle) -> Unit = {},
        onDetach: (HandsDecisionHandle) -> Unit = {},
        block: suspend () -> T,
    ): T {
        val timeout = timeoutMs.coerceAtLeast(1L)
        val grace = graceMs.coerceAtLeast(0L)
        val decisionJob = Job(parentJob)
        val completed = CountDownLatch(1)
        val outcome = AtomicReference<Outcome<T>?>(null)
        val wakeCancelled = {
            if (outcome.compareAndSet(null, Outcome.Failure(CancellationException("副屏模型请求已取消")))) {
                completed.countDown()
            }
        }
        val handle = HandsDecisionHandle(decisionJob, wakeCancelled)
        try {
            onAttach(handle)
            // 登记后再核对控制状态，避免暂停恰好落在前一次检查和登记之间。
            if (shouldCancel() || !decisionJob.isActive) {
                throw CancellationException("副屏模型请求已取消")
            }
            CoroutineScope(Dispatchers.IO + decisionJob).launch {
                val result = try {
                    Outcome.Value(withTimeout(timeout) { block() })
                } catch (problem: Throwable) {
                    Outcome.Failure(problem)
                }
                if (outcome.compareAndSet(null, result)) completed.countDown()
            }
            val waitMs = if (timeout > Long.MAX_VALUE - grace) Long.MAX_VALUE else timeout + grace
            if (!completed.await(waitMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)) {
                val deadline = TimeoutException("副屏模型请求超过${timeout}ms仍未返回")
                if (outcome.compareAndSet(null, Outcome.Failure(deadline))) {
                    throw deadline
                }
            }
            return when (val result = outcome.get()) {
                is Outcome.Value -> result.result
                is Outcome.Failure -> throw result.problem
                null -> throw CancellationException("副屏模型请求已中断")
            }
        } catch (interrupted: InterruptedException) {
            throw CancellationException("副屏模型等待线程已中断").apply { initCause(interrupted) }
        } finally {
            decisionJob.cancel()
            onDetach(handle)
        }
    }
}
