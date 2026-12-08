package io.github.nanomuse.hands.task

import java.util.UUID

/** 目录名不表示先后，时间来自checkpoint或trace文件的真实修改时间。 */
data class RunSummaryAge(val runId: String, val modifiedAtMillis: Long)

/** 摘要的纯保留规则，当前运行占用一个保留名额且永不进入删除列表。 */
object RunRetention {
    const val MAX_RUNS = 200

    /** 仅选择规范UUID中超出上限的旧运行，未知名称保持原样。 */
    fun expired(runs: List<RunSummaryAge>, activeRunId: String, keepRuns: Int = MAX_RUNS): Set<String> {
        require(keepRuns in 1..MAX_RUNS)
        val candidates = runs.filter { isRunId(it.runId) }.distinctBy { it.runId }
        val reserved = if (candidates.any { it.runId == activeRunId }) 1 else 0
        return candidates.filter { it.runId != activeRunId }
            .sortedWith(compareByDescending<RunSummaryAge> { it.modifiedAtMillis }.thenBy { it.runId })
            .drop(keepRuns - reserved).map { it.runId }.toSet()
    }

    /** 拒绝路径片段和UUID缩写，兼容规范UUID的大小写。 */
    fun isRunId(runId: String): Boolean = runCatching {
        runId.length == 36 && UUID.fromString(runId).toString().equals(runId, ignoreCase = true)
    }.getOrDefault(false)
}
