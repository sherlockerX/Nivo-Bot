package io.github.nanomuse.hands.vscreen

/** 截图请求的可取消动态节流，使用调用方提供的单调时钟。 */
internal class ScreenCapturePacer(
    private val nowMs: () -> Long,
    private val sleepMs: (Long) -> Unit,
) {
    private var lastRequestedAt: Long? = null
    private var lastObservedAt: Long? = null

    /** 等待当前策略允许下一次请求，期间反复核验控制权和热状态。 */
    @Synchronized
    fun awaitTurn(minimumIntervalMs: () -> Long, checkReady: () -> Unit) {
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("SCREEN_CAPTURE_INTERRUPTED")
                checkReady()
                val interval = minimumIntervalMs()
                require(interval > 0) { "INVALID_CAPTURE_INTERVAL" }
                val now = nowMs()
                check(now >= 0 && now >= (lastObservedAt ?: 0L)) { "SCREEN_CLOCK_INVALID" }
                lastObservedAt = now
                val previous = lastRequestedAt
                // 只计算已过去的时间，避免把间隔相加到接近上限的时钟上造成溢出。
                val elapsed = previous?.let { now - it }
                if (elapsed == null || elapsed >= interval) {
                    lastRequestedAt = now
                    return
                }
                // 每个短等待后重新读取策略与控制权，等待期间降频或暂停立即生效。
                sleepMs(minOf(interval - elapsed, MAX_WAIT_SLICE_MS))
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        }
    }

    companion object {
        private const val MAX_WAIT_SLICE_MS = 100L
    }
}
