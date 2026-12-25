package io.github.nanomuse.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 每个正在执行的会话使用独立的单调时钟和简短请求文本。 */
data class ConversationRun(val sessionId: String, val startedAt: Long, val brief: String) {
    /** 按码点截断，保留用户原文中的分隔符。 */
    fun preview(fallback: String): String {
        val source = brief.ifBlank { fallback }
        return if (source.codePointCount(0, source.length) <= 18) source
        else source.substring(0, source.offsetByCodePoints(0, 18)) + "…"
    }
}

/** 整轮任务的结果与最后一次工具调用的结果相互独立。 */
enum class TaskOutcome { DONE, FAILED, STOPPED }

/** 在移除任务时冻结用时，后台查询标题不再影响计时。 */
data class TaskResult(val sessionId: String, val durationMs: Long, val outcome: TaskOutcome, val preview: String)

/** 一次构建只能看到运行列表或最近的终态，避免计时和按钮来自不同轮次。 */
data class TaskNotice(val running: List<ConversationRun>, val result: TaskResult?)

/** 管理进程内任务计时和真正未读的完成状态。 */
class ConversationRunLedger {
    private val active = MutableStateFlow<Map<String, ConversationRun>>(emptyMap())
    val runs: StateFlow<Map<String, ConversationRun>> = active
    private val completed = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val outcomes: StateFlow<Map<String, Boolean>> = completed
    private val viewing = mutableSetOf<String>()
    private var lastResult: TaskResult? = null

    /** 标记当前可见会话。 */
    @Synchronized fun setViewing(id: String, visible: Boolean) {
        if (visible) {
            viewing.add(id)
            completed.value = completed.value - id
        } else viewing.remove(id)
    }
    /** 开始任务，重复登记不重置已有计时。 */
    @Synchronized fun start(id: String, now: Long, brief: String) {
        if (id in active.value) return
        lastResult = null
        completed.value = completed.value - id
        active.value = active.value + (id to ConversationRun(id, now, brief.replace(Regex("\\s+"), " ").trim()))
    }
    /** 完成任务，只为尚未查看的成功或失败结果保留状态点。 */
    @Synchronized fun finish(
        id: String, isError: Boolean, now: Long, isCancelled: Boolean = false, chatOutcome: TaskOutcome? = null,
    ): TaskResult? {
        val run = active.value[id] ?: return null
        val outcome = when {
            isCancelled -> TaskOutcome.STOPPED
            chatOutcome != null -> chatOutcome
            isError -> TaskOutcome.FAILED
            else -> TaskOutcome.DONE
        }
        val result = TaskResult(id, (now - run.startedAt).coerceAtLeast(0), outcome, run.preview(""))
        if (active.value.size == 1) lastResult = result
        active.value = active.value - id
        if (outcome != TaskOutcome.STOPPED && id !in viewing) {
            completed.value = (completed.value - id + (id to (outcome == TaskOutcome.DONE))).entries.toList().takeLast(256).associate { it.toPair() }
        }
        return result
    }

    /** 首页没有独立路由，短暂保留终态；独立对话只展示自己的结果。 */
    @Synchronized fun notice(present: Set<String>): TaskNotice = TaskNotice(
        active.value.values.sortedBy { it.startedAt }, lastResult?.takeIf { present.isEmpty() || it.sessionId in present },
    )

    /** 只有同一轮仍是最后结果，才允许延迟回调收起它。 */
    @Synchronized fun expire(result: TaskResult): Boolean {
        if (lastResult !== result || active.value.isNotEmpty()) return false
        lastResult = null
        return true
    }

    /** 离开会话后再次打开不展示历史终态。 */
    @Synchronized fun clearResult(id: String? = null) {
        if (id == null || lastResult?.sessionId == id) lastResult = null
    }
    /** 按开始时间输出每个任务的摘要和用时。 */
    fun lines(now: Long, fallback: String): List<String> = active.value.values.sortedBy { it.startedAt }.map { run ->
        "${run.preview(fallback)} · ${elapsed(now - run.startedAt)}"
    }

    companion object {
        /** 单调时钟差值转为可读的用时，不受系统校时影响。 */
        fun elapsed(duration: Long): String {
            val seconds = duration.coerceAtLeast(0) / 1000
            return if (seconds < 3600) String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
            else String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    }
}
