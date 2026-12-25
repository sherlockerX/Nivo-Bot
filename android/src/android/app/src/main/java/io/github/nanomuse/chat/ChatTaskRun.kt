package io.github.nanomuse.chat

/** 一次聊天执行的独立凭据，同时是停止回调。旧协程结束时不能结算后来的重试。 */
internal class ChatTaskRun(val sessionId: String, private val stop: () -> Unit) : () -> Unit {
    private var hasText = false
    private var hasFailed = false
    var finalText: String? = null
        private set

    /** 由通知的停止按钮调用。 */
    override fun invoke() = stop()

    /** 排队新消息、工具后的下一次请求及模型重试均从空结果开始。 */
    fun beginAttempt() {
        finalText = null
        hasText = false
        hasFailed = false
    }

    /** 只看正文增量，推理、工具摘要与错误提示不计入输出。 */
    fun noteText(delta: String) {
        if (!hasText && delta.isNotBlank()) hasText = true
    }

    /** 允许兼容接口只给出流结束事件；不能把连接断开当成正常结束。 */
    fun endReply(reason: String?, isTerminated: Boolean, text: String, hasPendingTools: Boolean) {
        val terminalReason = if (isTerminated) reason ?: "stop" else null
        finalText = text.takeIf { isFinalReplyReady(terminalReason, it, hasPendingTools) }
        hasText = text.isNotBlank() && !hasPendingTools
        hasFailed = hasText && finalText == null
    }

    /** 保存失败事实，具体错误仍由对话气泡记录。 */
    fun fail() {
        hasFailed = true
        finalText = null
    }

    /** 无有效输出统一显示停止；保留已有部分正文时的失败提示。 */
    fun outcome(): TaskOutcome = when {
        hasFailed && hasText -> TaskOutcome.FAILED
        !hasFailed && finalText != null -> TaskOutcome.DONE
        else -> TaskOutcome.STOPPED
    }
}
