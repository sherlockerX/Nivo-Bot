package io.github.nanomuse.hands.vscreen.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** 验证控制权转移、屏幕重建和首次观察不存在隐式恢复。 */
class ScreenLeaseStateTest {
    private val lease = ScreenLease("run-a", "owner-a", 7, 1, 1, 10_000)
    private val viewport = ScreenViewport(800, 1200)
    private val packageName = "sample.allowed"
    private val snapshot = ScreenSnapshot("snapshot-a", lease, viewport, packageName, 100)
    private val observing = ScreenLeaseState.start(lease, viewport, setOf(packageName), 90)
    private val running = observing.recordObservation(snapshot, 100)

    /** 创建屏幕后允许首次观察，观察本身不要求已存在快照。 */
    @Test fun should_allowFirstObservation_when_noPreviousSnapshotExists() {
        assertEquals(ScreenControl.OBSERVING, observing.control)
        assertNull(observing.lastSnapshot)
        assertEquals(ScreenControl.RUNNING, running.control)
        assertEquals(snapshot, running.lastSnapshot)
    }

    /** 初始状态无法在屏幕创建前接受动作。 */
    @Test fun should_rejectInput_when_stateHasNotStarted() {
        val input = ScreenInputRequest(lease, snapshot.id, 1, packageName, 500, "a", "tap")
        assertEquals(ScreenPolicyViolation.NO_LEASE, ScreenPolicy.validate(ScreenLeaseState(), input, 100))
        assertEquals(ScreenPolicyViolation.CONTROL_NOT_RUNNING, ScreenPolicy.validate(observing, input, 100))
    }

    /** 暂停立即递增epoch并清除最后快照。 */
    @Test fun should_revokeOldEpoch_when_userPauses() {
        val paused = running.pause(110)
        assertEquals(ScreenControl.PAUSED, paused.control)
        assertEquals(2L, paused.lease?.epoch)
        assertNull(paused.lastSnapshot)
        val input = ScreenInputRequest(lease, snapshot.id, 1, packageName, 500, "a", "tap")
        assertEquals(ScreenPolicyViolation.STALE_LEASE, ScreenPolicy.validate(paused, input, 111))
    }

    /** 接管与停止都撤销旧控制权，停止为终态。 */
    @Test fun should_revokeOldEpoch_when_userTakesOverOrStops() {
        val taken = running.takeOver(110)
        val stopped = running.stop(110)
        assertEquals(ScreenControl.HUMAN_TAKEOVER, taken.control)
        assertEquals(2L, taken.lease?.epoch)
        assertEquals(ScreenControl.STOPPED, stopped.control)
        assertEquals(2L, stopped.lease?.epoch)
        assertNull(taken.lastSnapshot)
        assertNull(stopped.lastSnapshot)
        assertThrows(IllegalArgumentException::class.java) { stopped.resumeByHuman(120) }
        assertThrows(IllegalArgumentException::class.java) {
            stopped.recordObservation(snapshot.copy(lease = stopped.lease!!), 120)
        }
    }

    /** 重复停止安全且不会复活停止状态。 */
    @Test fun should_remainStopped_when_stopIsRepeated() {
        val stopped = running.stop(110)
        assertEquals(stopped, stopped.stop(110))
        assertEquals(ScreenControl.STOPPED, stopped.pause(120).control)
        assertEquals(ScreenControl.STOPPED, stopped.takeOver(120).control)
    }

    /** 恢复后必须取得新观察，旧快照不能直接启动输入。 */
    @Test fun should_requireFreshObservation_when_humanResumes() {
        val resumed = running.pause(110).resumeByHuman(120)
        assertEquals(ScreenControl.OBSERVING, resumed.control)
        assertNull(resumed.lastSnapshot)
        assertThrows(IllegalArgumentException::class.java) {
            resumed.recordObservation(snapshot.copy(lease = resumed.lease!!, capturedAtElapsed = 125), 125)
        }
        val fresh = snapshot.copy(id = "snapshot-b", lease = resumed.lease!!, capturedAtElapsed = 125)
        assertEquals(ScreenControl.RUNNING, resumed.recordObservation(fresh, 125).control)
    }

    /** 暂停时单纯提交新截图无法取回控制权。 */
    @Test fun should_rejectObservation_when_humanHasNotResumed() {
        val paused = running.pause(110)
        assertThrows(IllegalArgumentException::class.java) {
            paused.recordObservation(snapshot.copy(id = "snapshot-b", lease = paused.lease!!), 120)
        }
    }

    /** 同编号重建要求新的generation并废弃已有观察。 */
    @Test fun should_requireNewGeneration_when_displayIdIsReused() {
        assertThrows(IllegalArgumentException::class.java) { running.rebuild(lease, viewport, 110) }
        val rebuilt = running.rebuild(lease.copy(generation = 2, epoch = 2), viewport, 110)
        assertEquals(lease.displayId, rebuilt.lease?.displayId)
        assertNotEquals(lease.generation, rebuilt.lease?.generation)
        assertEquals(ScreenControl.OBSERVING, rebuilt.control)
        assertNull(rebuilt.lastSnapshot)
        assertThrows(IllegalArgumentException::class.java) { rebuilt.recordObservation(snapshot, 120) }
    }

    /** 已停止任务不能通过重建同一个运行身份复活。 */
    @Test fun should_rejectRebuild_when_runHasStopped() {
        assertThrows(IllegalArgumentException::class.java) {
            running.stop(110).rebuild(lease.copy(generation = 2, epoch = 3), viewport, 120)
        }
    }

    /** 状态转换也使用单调时间并拒绝未来截图。 */
    @Test fun should_rejectStateChange_when_clockOrCaptureTimeIsInvalid() {
        assertThrows(IllegalArgumentException::class.java) { running.pause(99) }
        assertThrows(IllegalArgumentException::class.java) {
            observing.recordObservation(snapshot.copy(capturedAtElapsed = 101), 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            observing.recordObservation(snapshot.copy(capturedAtElapsed = 80), 100)
        }
    }

    /** 过期授权不可通过继续按钮延长。 */
    @Test fun should_rejectResume_when_leaseExpired() {
        assertThrows(IllegalArgumentException::class.java) { running.pause(110).resumeByHuman(10_000) }
    }

    /** 屏幕重建不替代人工继续操作。 */
    @Test fun should_remainPaused_when_screenIsRebuilt() {
        val paused = running.pause(110)
        val rebuilt = paused.rebuild(lease.copy(generation = 2, epoch = 3), viewport, 120)
        assertEquals(ScreenControl.PAUSED, rebuilt.control)
        assertThrows(IllegalArgumentException::class.java) {
            rebuilt.recordObservation(snapshot.copy(id = "fresh", lease = rebuilt.lease!!), 125)
        }
    }

    /** 接管结束后旧人工手势不能继续使用同一个epoch。 */
    @Test fun should_incrementEpoch_when_humanControlReturnsToModel() {
        val taken = running.takeOver(110)
        val resumed = taken.resumeByHuman(120)
        assertEquals(taken.lease!!.epoch + 1, resumed.lease!!.epoch)
        assertEquals(ScreenControl.OBSERVING, resumed.control)
    }

    /** 旧动作或心跳迟到的失败不能暂停后来取得的人工控制权。 */
    @Test fun should_preserveHumanControl_when_oldActionReportsFailure() {
        val taken = running.takeOver(110)
        assertEquals(taken, taken.pauseIfEpoch(lease.epoch, 120))
    }

    /** 暂停并继续后，旧租约的失败回调不得再次暂停任务。 */
    @Test fun should_preserveResumedRun_when_oldHeartbeatFails() {
        val resumed = running.pause(110).resumeByHuman(120)
        assertEquals(resumed, resumed.pauseIfEpoch(lease.epoch, 130))
    }

    /** 只有仍持有当前代次的失败才能撤销控制权。 */
    @Test fun should_pauseAndClearObservation_when_currentActionFails() {
        val paused = running.pauseIfEpoch(lease.epoch, 110)
        assertEquals(ScreenControl.PAUSED, paused.control)
        assertEquals(lease.epoch + 1, paused.lease!!.epoch)
        assertNull(paused.lastSnapshot)
    }

    /** 防重放记录到达上限时拒绝本run继续观察，不驱逐旧身份。 */
    @Test fun should_requireNewRun_when_snapshotIdentityBudgetIsExhausted() {
        val exhausted = running.copy(usedSnapshotIds = (0 until 4096).map { "snapshot-$it" }.toSet())
        assertThrows(IllegalArgumentException::class.java) {
            exhausted.recordObservation(snapshot.copy(id = "one-more", capturedAtElapsed = 120), 120)
        }
    }
}
