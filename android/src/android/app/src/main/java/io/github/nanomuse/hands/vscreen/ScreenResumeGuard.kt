package io.github.nanomuse.hands.vscreen

/** 恢复失败必须撤销本次控制代次，不能由后续心跳悄悄完成恢复。 */
internal object ScreenResumeGuard {
    /** 调用方持有租约锁并已核验暂停状态，只有全部阶段成功才允许发布恢复。 */
    fun resume(
        expectedEpoch: Long,
        prepare: () -> Unit,
        resumeControl: () -> Long,
        renew: () -> Unit,
        rollback: (Long, String) -> Unit,
    ) {
        var currentEpoch = expectedEpoch
        try {
            prepare()
            currentEpoch = resumeControl()
            renew()
        } catch (problem: Exception) {
            try {
                rollback(currentEpoch, problem.message ?: "CONTROL_FAILED")
            } catch (rollbackProblem: Exception) {
                if (rollbackProblem !== problem) problem.addSuppressed(rollbackProblem)
            }
            throw problem
        }
    }
}
