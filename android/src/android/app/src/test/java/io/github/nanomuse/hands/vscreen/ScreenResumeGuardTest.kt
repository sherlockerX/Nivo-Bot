package io.github.nanomuse.hands.vscreen

import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import io.github.nanomuse.hands.vscreen.policy.ScreenLease
import io.github.nanomuse.hands.vscreen.policy.ScreenLeaseState
import io.github.nanomuse.hands.vscreen.policy.ScreenSnapshot
import io.github.nanomuse.hands.vscreen.policy.ScreenViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** 恢复任一阶段失败都回到暂停，不能留下未续租的运行状态。 */
class ScreenResumeGuardTest {
    /** 准备阶段尚未切换控制代次，按原代次回滚。 */
    @Test
    fun should_rollbackPreviousEpoch_when_prepareFails() {
        val problem = IllegalStateException("THERMAL_PAUSED")
        val rolledBack = mutableListOf<Pair<Long, String>>()
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(7, prepare = { throw problem },
                resumeControl = { error("不得切换控制权") }, renew = { error("不得续租") },
                rollback = { epoch, reason -> rolledBack += epoch to reason })
        }
        assertSame(problem, actual)
        assertEquals(listOf(7L to "THERMAL_PAUSED"), rolledBack)
    }

    /** 已切换后热状态再次阻塞，必须撤销新代次。 */
    @Test
    fun should_rollbackNewEpoch_when_secondThermalCheckFails() {
        val problem = IllegalStateException("THERMAL_PAUSED")
        val rolledBack = mutableListOf<Pair<Long, String>>()
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(7, prepare = {}, resumeControl = { 8 }, renew = { throw problem },
                rollback = { epoch, reason -> rolledBack += epoch to reason })
        }
        assertSame(problem, actual)
        assertEquals(listOf(8L to "THERMAL_PAUSED"), rolledBack)
    }

    /** 续租远端失败同样撤销新代次，不能等待心跳自动恢复。 */
    @Test
    fun should_rollbackNewEpoch_when_leaseRequestFails() {
        val problem = IllegalStateException("SERVICE_DISCONNECTED")
        val rolledBack = mutableListOf<Pair<Long, String>>()
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(2, prepare = {}, resumeControl = { 3 }, renew = { throw problem },
                rollback = { epoch, reason -> rolledBack += epoch to reason })
        }
        assertSame(problem, actual)
        assertEquals(listOf(3L to "SERVICE_DISCONNECTED"), rolledBack)
    }

    /** 三个阶段成功才可让调用方发布恢复，不执行回滚。 */
    @Test
    fun should_completeInOrderWithoutRollback_when_everyPhaseSucceeds() {
        val calls = mutableListOf<String>()
        ScreenResumeGuard.resume(2, prepare = { calls += "prepare" },
            resumeControl = { calls += "resume"; 3 }, renew = { calls += "renew" },
            rollback = { _, _ -> calls += "rollback" })
        assertEquals(listOf("prepare", "resume", "renew"), calls)
    }

    /** 回滚本身失败只作为附加诊断，不能替换最先发生的错误。 */
    @Test
    fun should_preserveOriginalFailure_when_rollbackAlsoFails() {
        val problem = IllegalStateException("THERMAL_STATUS_UNAVAILABLE")
        val rollbackProblem = IllegalArgumentException("CONTROL_CHANGED")
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(2, prepare = {}, resumeControl = { 3 }, renew = { throw problem },
                rollback = { _, _ -> throw rollbackProblem })
        }
        assertSame(problem, actual)
        assertEquals(listOf(rollbackProblem), actual.suppressed.toList())
    }

    /** 没有错误正文时提供固定原因，控制转换尚未成功则保留原代次。 */
    @Test
    fun should_useFixedFallback_when_controlTransitionHasNoFailureMessage() {
        val problem = IllegalStateException()
        val rolledBack = mutableListOf<Pair<Long, String>>()
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(2, prepare = {}, resumeControl = { throw problem }, renew = {},
                rollback = { epoch, reason -> rolledBack += epoch to reason })
        }
        assertSame(problem, actual)
        assertEquals(listOf(2L to "CONTROL_FAILED"), rolledBack)
    }

    /** 重抛同一个异常对象不能触发自我附加异常错误。 */
    @Test
    fun should_preserveOriginalFailure_when_rollbackRethrowsSameInstance() {
        val problem = IllegalStateException("CONTROL_CHANGED")
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(2, prepare = { throw problem }, resumeControl = { 3 }, renew = {},
                rollback = { _, _ -> throw problem })
        }
        assertSame(problem, actual)
        assertEquals(0, actual.suppressed.size)
    }

    /** 人工接管后的热检查失败必须暂停新代次，并废弃接管前的观察。 */
    @Test
    fun should_pauseNewTakeoverAndClearObservation_when_renewThermalCheckFails() {
        var state = runningState()
        val problem = IllegalStateException("THERMAL_PAUSED")
        val rolledBack = mutableListOf<Pair<Long, String>>()
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(
                expectedEpoch = checkNotNull(state.lease).epoch,
                prepare = {},
                resumeControl = {
                    state = state.takeOver(110)
                    checkNotNull(state.lease).epoch
                },
                renew = { throw problem },
                rollback = { epoch, reason ->
                    rolledBack += epoch to reason
                    state = state.pauseIfEpoch(epoch, 120)
                },
            )
        }
        assertSame(problem, actual)
        assertEquals(listOf(2L to "THERMAL_PAUSED"), rolledBack)
        assertEquals(ScreenControl.PAUSED, state.control)
        assertEquals(3L, checkNotNull(state.lease).epoch)
        assertNull(state.lastSnapshot)
    }

    /** 接管准备失败也必须暂停原运行，不能让旧观察继续授权AI输入。 */
    @Test
    fun should_pauseOriginalRunningState_when_takeoverPreparationFails() {
        var state = runningState()
        val problem = IllegalStateException("THERMAL_STATUS_UNAVAILABLE")
        val rolledBack = mutableListOf<Pair<Long, String>>()
        val actual = assertThrows(IllegalStateException::class.java) {
            ScreenResumeGuard.resume(
                expectedEpoch = checkNotNull(state.lease).epoch,
                prepare = { throw problem },
                resumeControl = { error("准备失败后不得接管") },
                renew = { error("准备失败后不得续租") },
                rollback = { epoch, reason ->
                    rolledBack += epoch to reason
                    state = state.pauseIfEpoch(epoch, 110)
                },
            )
        }
        assertSame(problem, actual)
        assertEquals(listOf(1L to "THERMAL_STATUS_UNAVAILABLE"), rolledBack)
        assertEquals(ScreenControl.PAUSED, state.control)
        assertEquals(2L, checkNotNull(state.lease).epoch)
        assertNull(state.lastSnapshot)
    }

    /** 成功接管保留人工控制与新代次，旧的AI观察不得随控制权一同保留。 */
    @Test
    fun should_keepHumanTakeoverWithNewEpoch_when_takeoverSucceeds() {
        var state = runningState()
        val calls = mutableListOf<String>()
        ScreenResumeGuard.resume(
            expectedEpoch = checkNotNull(state.lease).epoch,
            prepare = { calls += "prepare" },
            resumeControl = {
                calls += "takeover"
                state = state.takeOver(110)
                checkNotNull(state.lease).epoch
            },
            renew = { calls += "renew:${checkNotNull(state.lease).epoch}" },
            rollback = { _, _ -> error("成功接管不应回滚") },
        )
        assertEquals(listOf("prepare", "takeover", "renew:2"), calls)
        assertEquals(ScreenControl.HUMAN_TAKEOVER, state.control)
        assertEquals(2L, checkNotNull(state.lease).epoch)
        assertNull(state.lastSnapshot)
    }

    private fun runningState(): ScreenLeaseState {
        val lease = ScreenLease("run-a", "owner-a", 7, 1, 1, 10_000)
        val viewport = ScreenViewport(800, 1200)
        val packageName = "sample.allowed"
        val snapshot = ScreenSnapshot("snapshot-a", lease, viewport, packageName, 100)
        return ScreenLeaseState.start(lease, viewport, setOf(packageName), 90)
            .recordObservation(snapshot, 100)
    }
}
