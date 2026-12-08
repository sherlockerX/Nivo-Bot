package io.github.nanomuse.hands.vscreen.platform

/** 将手势时序与Android事件分开，使校验耗时和取消行为可以确定性验证。 */
internal class ScreenGestureSequence(
    private val nowMs: () -> Long,
    private val sleepMs: (Long) -> Unit,
    private val validateEvent: () -> Unit,
    private val checkLease: () -> Unit,
    private val sendEvent: (Event) -> Unit,
) {
    /** 取消是独立结束事件，不能伪装成允许完成点击的抬起。 */
    enum class Action { DOWN, MOVE, UP, CANCEL }

    /** progress只描述本次手势位置，不包含调用方的坐标或平台对象。 */
    data class Event(val action: Action, val downTime: Long, val progress: Float)

    /** 完整校验结束后才开始手势；校验与注入耗时消耗同一份固定时长。 */
    fun perform(durationMs: Long, isMoving: Boolean) {
        requireScreenRule(ScreenServiceRules.duration(durationMs))
        validateEvent()
        checkLease()
        val downTime = nowMs()
        if (downTime < 0) throw ScreenFailure("ACTION_STATUS_UNKNOWN")
        Run(durationMs, downTime).perform(isMoving)
    }

    /** 每次执行独占触摸状态，异常或超时始终尝试结束同一触摸流。 */
    private inner class Run(private val durationMs: Long, private val downTime: Long) {
        private var lastObservedAt = downTime
        private var progress = 0f
        private var hasDown = false
        private var hasCompleted = false

        fun perform(isMoving: Boolean) {
            try {
                hasDown = true
                sendEvent(Event(Action.DOWN, downTime, progress))
                if (isMoving) moveToEnd() else awaitOffset(durationMs)
                validateEvent()
                checkLease()
                elapsed()
                progress = 1f
                sendEvent(Event(Action.UP, downTime, progress))
                hasCompleted = true
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } finally {
                if (hasDown && !hasCompleted) runCatching {
                    sendEvent(Event(Action.CANCEL, downTime, progress))
                }
            }
        }

        private fun moveToEnd() {
            var nextOffset = minOf(EVENT_INTERVAL_MS, durationMs)
            while (progress < 1f) {
                awaitOffset(nextOffset)
                validateEvent()
                checkLease()
                progress = (elapsed().toFloat() / durationMs).coerceAtMost(1f)
                sendEvent(Event(Action.MOVE, downTime, progress))
                // 按实际时间跳过已错过的中间步，终点仍由最后一个MOVE明确交付。
                nextOffset = minOf(durationMs, (elapsed() / EVENT_INTERVAL_MS + 1) * EVENT_INTERVAL_MS)
            }
        }

        private fun awaitOffset(offsetMs: Long) {
            var stalledWaits = 0
            while (true) {
                checkLease()
                val before = elapsed()
                val remaining = offsetMs - before
                if (remaining <= 0) return
                sleepMs(minOf(remaining, EVENT_INTERVAL_MS))
                val after = elapsed()
                // 正常uptime会随sleep前进；异常时钟或失效等待器不得造成无限循环。
                stalledWaits = if (after <= before) stalledWaits + 1 else 0
                if (stalledWaits >= MAX_STALLED_WAITS) throw ScreenFailure("ACTION_STATUS_UNKNOWN")
            }
        }

        private fun elapsed(): Long {
            val current = nowMs()
            if (current < lastObservedAt) throw ScreenFailure("ACTION_STATUS_UNKNOWN")
            lastObservedAt = current
            val elapsed = current - downTime
            if (elapsed > durationMs + MAX_LATENESS_MS) throw ScreenFailure("ACTION_STATUS_UNKNOWN")
            return elapsed
        }
    }

    private companion object {
        const val EVENT_INTERVAL_MS = 16L
        const val MAX_LATENESS_MS = 100L
        const val MAX_STALLED_WAITS = 3
    }
}
