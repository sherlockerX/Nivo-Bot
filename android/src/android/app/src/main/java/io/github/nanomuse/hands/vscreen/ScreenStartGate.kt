package io.github.nanomuse.hands.vscreen

/** 不可伪造的单次启动占位；相同runId也不能复用旧对象。 */
internal class ScreenStartToken internal constructor(val sessionId: String, val runId: String)

/** controller尚未建立时也串行占位，取消后由原启动finally归还。 */
internal class ScreenStartGate {
    private var token: ScreenStartToken? = null
    private var isCancelled = false

    /** 同一时刻只接受一次启动，取消中的资源也必须先清理。 */
    @Synchronized
    fun reserve(sessionId: String, runId: String): ScreenStartToken {
        check(token == null) { "BUSY" }
        require(sessionId.isNotBlank() && runId.isNotBlank()) { "INVALID_RUN_ID" }
        return ScreenStartToken(sessionId, runId).also { token = it; isCancelled = false }
    }

    /** 创建显示、提交任务和发布预览前重验同一占位。 */
    @Synchronized
    fun requireCurrent(expected: ScreenStartToken) {
        check(token === expected && !isCancelled) { "CONTROL_CHANGED" }
    }

    /** 服务只为仍有效的启动创建前台通知。 */
    @Synchronized
    fun isCurrent(runId: String): Boolean = token?.runId == runId && !isCancelled

    /** 读取占位归属时仍包含已取消但尚未清理完的启动。 */
    @Synchronized
    fun current(): ScreenStartToken? = token

    /** run定向取消不能影响同聊天后来接受的任务。 */
    @Synchronized
    fun cancelRun(runId: String): String? = cancelMatching { it.runId == runId }

    /** 尚未登记任务状态时，聊天取消仍能撤销在途启动。 */
    @Synchronized
    fun cancelSession(sessionId: String): String? = cancelMatching { it.sessionId == sessionId }

    /** 全局关闭同时撤销还在等待前台服务的启动。 */
    @Synchronized
    fun cancelAll(): String? = cancelMatching { true }

    /** 原启动完成清理后归还槽位，迟到finally不能清理新占位。 */
    @Synchronized
    fun finish(expected: ScreenStartToken) {
        if (token !== expected) return
        token = null
        isCancelled = false
    }

    private fun cancelMatching(matches: (ScreenStartToken) -> Boolean): String? =
        token?.takeIf(matches)?.runId?.also { isCancelled = true }
}
