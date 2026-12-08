package io.github.nanomuse.hands

import io.github.nanomuse.account.AccountData
import io.github.nanomuse.account.AccountOperation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 原Hands任务卡和设置页共用的状态，不含模型密钥或原始截图。 */
data class HandsTaskSnapshot(
    val runId: String,
    val sessionId: String,
    val status: String,
    val step: Int = 0,
    val message: String = "",
    val question: String? = null,
    val result: HandsOperator.Result? = null,
)

/** 只有当前run可更新界面，迟到回调不能覆盖新任务。 */
object HandsTaskState {
    private val mutable = MutableStateFlow<HandsTaskSnapshot?>(null)
    private var account: AccountOperation? = null
    private var invalidation: AutoCloseable? = null
    val snapshot: StateFlow<HandsTaskSnapshot?> = mutable.asStateFlow()

    /** 宿主接受新任务时登记唯一状态。 */
    @Synchronized
    fun begin(runId: String, sessionId: String, operation: AccountOperation = AccountData.captureOperation()) {
        operation.requireCurrent()
        invalidation?.close()
        account = operation
        mutable.value = HandsTaskSnapshot(runId, sessionId, "preparing")
        // 已完成任务也保留失效监听，避免副屏释放后旧结果跨数据代次显示。
        invalidation = operation.onInvalidated { clearIfAccount(operation) }
    }

    /** 操作器发布当前步骤，已停止或已提交结果的状态不能被迟到回调复活。 */
    @Synchronized
    fun publish(runId: String, sessionId: String, status: String, step: Int, message: String, question: String? = null) {
        if (!hasCurrentAccount()) return
        val previous = mutable.value ?: return
        if (previous.runId != runId || previous.sessionId != sessionId) return
        // 与finish共用同步边界，异步控制失败不能在结束之后把结果覆盖成暂停。
        if (previous.status == "stopped" || previous.result != null) return
        mutable.value = previous.copy(status = status, step = step, message = message, question = question)
    }

    /** 结束仍保留结果，下一任务开始前可以再次查看。 */
    @Synchronized
    fun finish(result: HandsOperator.Result) {
        if (!hasCurrentAccount()) return
        val previous = mutable.value ?: return
        if (previous.runId != result.runId) return
        mutable.value = previous.copy(status = if (previous.status == "stopped") "stopped" else result.outcome.code,
            step = result.steps, result = result, question = null)
    }

    /** 用户停止立即在UI生效，随后等待后台清理结束。 */
    @Synchronized
    fun stopped(runId: String) {
        if (!hasCurrentAccount()) return
        mutable.value?.takeIf { it.runId == runId }?.let { mutable.value = it.copy(status = "stopped", question = null) }
    }

    private fun hasCurrentAccount(): Boolean {
        val current = account ?: return false
        if (current.isCurrent()) return true
        clearIfAccount(current)
        return false
    }

    @Synchronized
    private fun clearIfAccount(expected: AccountOperation) {
        if (account !== expected) return
        mutable.value = null
        account = null
        invalidation?.close()
        invalidation = null
    }
}
