package io.github.nanomuse.hands.vscreen.policy

/** 副屏控制权状态，停止后仅能创建另一个运行。 */
enum class ScreenControl { IDLE, OBSERVING, RUNNING, PAUSED, HUMAN_TAKEOVER, STOPPED }

/** 纯值状态，调用方负责串行保存每次转换返回的状态。 */
data class ScreenLeaseState(
    val lease: ScreenLease? = null,
    val control: ScreenControl = ScreenControl.IDLE,
    val viewport: ScreenViewport? = null,
    val allowedPackages: Set<String> = emptySet(),
    val lastSnapshot: ScreenSnapshot? = null,
    val lastNowElapsed: Long = 0,
    val usedSnapshotIds: Set<String> = emptySet(),
) {
    /** 记录观察后才开放动作。 */
    fun recordObservation(snapshot: ScreenSnapshot, nowElapsed: Long): ScreenLeaseState {
        require(control == ScreenControl.OBSERVING || control == ScreenControl.RUNNING)
        require(ScreenPolicy.validateLease(this, snapshot.lease, nowElapsed) == null)
        // 不驱逐旧身份，否则长期运行会重新接受已使用的快照。
        require(usedSnapshotIds.size < MAX_SNAPSHOT_IDS)
        require(snapshot.id.isNotBlank() && snapshot.id !in usedSnapshotIds)
        require(snapshot.viewport == viewport)
        require(snapshot.packageName in allowedPackages)
        require(snapshot.capturedAtElapsed in lastNowElapsed..nowElapsed)
        return copy(
            lastSnapshot = snapshot,
            control = ScreenControl.RUNNING,
            lastNowElapsed = nowElapsed,
            usedSnapshotIds = usedSnapshotIds + snapshot.id,
        )
    }

    /** 暂停并撤销旧epoch。 */
    fun pause(nowElapsed: Long): ScreenLeaseState = revoke(ScreenControl.PAUSED, nowElapsed)

    /** 只处理当前代次的失败，迟到回调不能撤销后来取得的控制权。 */
    fun pauseIfEpoch(expectedEpoch: Long, nowElapsed: Long): ScreenLeaseState =
        if (lease?.epoch == expectedEpoch) pause(nowElapsed) else this

    /** 人工接管并撤销旧epoch。 */
    fun takeOver(nowElapsed: Long): ScreenLeaseState = revoke(ScreenControl.HUMAN_TAKEOVER, nowElapsed)

    /** 终止运行并撤销旧epoch。 */
    fun stop(nowElapsed: Long): ScreenLeaseState = revoke(ScreenControl.STOPPED, nowElapsed)

    /** 仅供人工继续入口调用，返回后仍须重新观察。 */
    fun resumeByHuman(nowElapsed: Long): ScreenLeaseState {
        require(control == ScreenControl.PAUSED || control == ScreenControl.HUMAN_TAKEOVER)
        val current = requireNotNull(lease)
        require(ScreenPolicy.validateLease(this, current, nowElapsed) == null)
        return revoke(ScreenControl.OBSERVING, nowElapsed)
    }

    /** 重建屏幕时提升generation，废弃旧坐标和观察。 */
    fun rebuild(newLease: ScreenLease, newViewport: ScreenViewport, nowElapsed: Long): ScreenLeaseState {
        require(control != ScreenControl.IDLE && control != ScreenControl.STOPPED)
        require(nowElapsed >= lastNowElapsed)
        val current = requireNotNull(lease)
        require(newLease.runId == current.runId && newLease.ownerId == current.ownerId)
        require(newLease.generation > current.generation && newLease.epoch > current.epoch)
        val rebuilt = start(newLease, newViewport, allowedPackages, nowElapsed)
        val nextControl = when (control) {
            ScreenControl.PAUSED, ScreenControl.HUMAN_TAKEOVER -> control
            else -> ScreenControl.OBSERVING
        }
        return rebuilt.copy(control = nextControl, usedSnapshotIds = usedSnapshotIds)
    }

    /** 每次检查输入后保存当前时钟，后续操作不得使用更早的时间。 */
    fun advanceClock(nowElapsed: Long): ScreenLeaseState {
        require(nowElapsed >= 0 && nowElapsed >= lastNowElapsed)
        return copy(lastNowElapsed = nowElapsed)
    }

    private fun revoke(nextControl: ScreenControl, nowElapsed: Long): ScreenLeaseState {
        require(nowElapsed >= 0 && nowElapsed >= lastNowElapsed)
        if (control == ScreenControl.STOPPED || control == nextControl) return advanceClock(nowElapsed)
        // 计数耗尽时直接放弃授权，避免溢出恢复为旧epoch。
        val revokedLease = lease?.takeIf { it.epoch < Long.MAX_VALUE }?.let { it.copy(epoch = it.epoch + 1) }
        return copy(
            lease = revokedLease,
            control = if (revokedLease == null) ScreenControl.STOPPED else nextControl,
            lastSnapshot = null,
            lastNowElapsed = nowElapsed,
        )
    }

    companion object {
        private const val MAX_SNAPSHOT_IDS = 4_096

        /** 创建屏幕后的初始状态允许首次观察，不要求旧快照。 */
        fun start(
            lease: ScreenLease,
            viewport: ScreenViewport,
            allowedPackages: Set<String>,
            nowElapsed: Long,
        ): ScreenLeaseState {
            require(ScreenPolicy.isValidLease(lease))
            require(ScreenPolicy.isValidViewport(viewport))
            require(nowElapsed >= 0 && nowElapsed < lease.expiresAtElapsed)
            require(allowedPackages.isNotEmpty() && allowedPackages.none { it.isBlank() })
            return ScreenLeaseState(
                lease, ScreenControl.OBSERVING, viewport, allowedPackages.toSet(), lastNowElapsed = nowElapsed,
            )
        }
    }
}
