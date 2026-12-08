package io.github.nanomuse.hands.task

/** 单次任务的纯值预算、子目标和检查点，进程重启不自动恢复。 */
data class RunProgress(
    val goal: String,
    val startedAtElapsed: Long,
    val budgetMs: Long = 30 * 60_000L,
    val lastElapsed: Long = startedAtElapsed,
    val steps: Int = 0,
    val subgoals: List<String> = listOf(goal),
    val checkpoints: List<String> = emptyList(),
    val consecutiveModelFailures: Int = 0,
    val clarifications: List<String> = emptyList(),
) {
    init {
        require(goal.isNotBlank() && startedAtElapsed >= 0)
        require(budgetMs in 1..30 * 60_000L)
    }

    /** 总预算包括模型、审批和人工等待。 */
    fun remainingMillis(nowElapsed: Long): Long {
        require(nowElapsed >= lastElapsed && nowElapsed >= startedAtElapsed)
        return (budgetMs - (nowElapsed - startedAtElapsed)).coerceAtLeast(0)
    }

    /** 剩余预算必须大于零。 */
    fun canContinue(nowElapsed: Long): Boolean = remainingMillis(nowElapsed) > 0

    /** 写入有界计划。 */
    fun withPlan(plan: List<String>): RunProgress = copy(
        subgoals = plan.map { it.trim().take(240) }.filter { it.isNotBlank() }.distinct().take(8)
            .ifEmpty { listOf(goal.take(240)) },
    )

    /** 步骤完成后保留摘要检查点。 */
    fun checkpoint(summary: String, nowElapsed: Long): RunProgress {
        remainingMillis(nowElapsed)
        return copy(steps = steps + 1, lastElapsed = nowElapsed,
            checkpoints = (checkpoints + summary.take(240)).takeLast(12))
    }

    /** 网络失败仅累计连续次数。 */
    fun modelFailed(nowElapsed: Long): RunProgress {
        remainingMillis(nowElapsed)
        return copy(lastElapsed = nowElapsed, consecutiveModelFailures = consecutiveModelFailures + 1)
    }

    /** 任一次成功请求都会重置网络失败计数。 */
    fun modelSucceeded(nowElapsed: Long): RunProgress {
        remainingMillis(nowElapsed)
        return copy(lastElapsed = nowElapsed, consecutiveModelFailures = 0)
    }

    /** 用户澄清独立于滚动历史保存。 */
    fun clarify(answer: String, nowElapsed: Long): RunProgress {
        remainingMillis(nowElapsed)
        if (answer.isBlank()) return this
        return copy(lastElapsed = nowElapsed,
            clarifications = (clarifications + answer.trim().take(2_000)).takeLast(8))
    }

    companion object {
        /** 只有独立核验确认且至少有一条非空证据才允许完成。 */
        fun isCompletionConfirmed(confirmed: Boolean, evidence: List<String>): Boolean =
            confirmed && evidence.any { it.isNotBlank() }
    }
}
