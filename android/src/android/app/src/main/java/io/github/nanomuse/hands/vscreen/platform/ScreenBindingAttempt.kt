package io.github.nanomuse.hands.vscreen.platform

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 单次后台绑定的纯Kotlin状态，取消与固定截止都不可由迟到回调撤销。 */
internal class ScreenBindingAttempt(
    private val startedAtMs: Long,
    private val timeoutMs: Long,
    private val timeoutCode: String,
) {
    private enum class Phase { QUEUED, BINDING, CONNECTED, CANCELLED }

    /** 每次绑定使用独立SDK缓存键，失败清理不能影响下一次尝试。 */
    val tag: String = UUID.randomUUID().toString()
    private val connected = CountDownLatch(1)
    private var phase = Phase.QUEUED
    private var failureCode: String? = null
    private var hasCleaned = false

    init {
        require(startedAtMs >= 0 && timeoutMs > 0)
    }

    /** 主线程执行绑定前再核验排队时间，过期或取消后不再启动服务。 */
    @Synchronized
    fun beginDispatch(nowMs: Long): Boolean {
        if (phase != Phase.QUEUED || !hasTimeRemaining(nowMs)) return false
        phase = Phase.BINDING
        return true
    }

    /** 回调只可接续本次未取消的绑定，成功后唤醒等待线程。 */
    @Synchronized
    fun acceptConnected(nowMs: Long): Boolean {
        if (phase != Phase.BINDING || !hasTimeRemaining(nowMs)) return false
        phase = Phase.CONNECTED
        connected.countDown()
        return true
    }

    /** 握手完成后仍要核验连接，避免取消后的迟到握手发布可用状态。 */
    @Synchronized
    fun isConnected(): Boolean = phase == Phase.CONNECTED

    /** 记录首次失败并唤醒等待线程，重复断开不替换原失败原因。 */
    @Synchronized
    fun cancel(code: String) {
        if (phase == Phase.CANCELLED) return
        phase = Phase.CANCELLED
        failureCode = code
        connected.countDown()
    }

    /** 工作线程等待固定截止或取消，不因主线程延迟重新延长等待时间。 */
    fun awaitConnection(nowMs: () -> Long): String? {
        try {
            while (true) {
                val remaining = synchronized(this) {
                    if (phase == Phase.CANCELLED) return failureCode
                    if (phase == Phase.CONNECTED) return null
                    val now = nowMs()
                    if (!hasTimeRemaining(now)) return failureCode
                    timeoutMs - (now - startedAtMs)
                }
                connected.await(remaining, TimeUnit.MILLISECONDS)
            }
        } catch (failure: InterruptedException) {
            cancel("SERVICE_DISCONNECTED")
            Thread.currentThread().interrupt()
            throw failure
        }
    }

    /** 先注销SDK回调再销毁服务，注销失败仍销毁，重复清理只执行一次。 */
    fun cleanup(detach: () -> Unit, destroy: () -> Unit): Result<Unit> {
        synchronized(this) {
            if (hasCleaned) return Result.success(Unit)
            hasCleaned = true
        }
        val detached = runCatching(detach)
        val destroyed = runCatching(destroy)
        val failure = detached.exceptionOrNull() ?: return destroyed
        destroyed.exceptionOrNull()?.let { failure.addSuppressed(it) }
        return Result.failure(failure)
    }

    /** 仅返回绑定耗时供本机诊断，不包含任务或应用内容。 */
    fun elapsedMs(nowMs: Long): Long = (nowMs - startedAtMs).coerceAtLeast(0)

    private fun hasTimeRemaining(nowMs: Long): Boolean {
        if (nowMs < startedAtMs || nowMs - startedAtMs >= timeoutMs) {
            cancel(timeoutCode)
            return false
        }
        return true
    }
}
