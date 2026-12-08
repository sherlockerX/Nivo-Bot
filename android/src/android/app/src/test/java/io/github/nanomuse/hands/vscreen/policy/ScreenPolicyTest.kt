package io.github.nanomuse.hands.vscreen.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证所有模型输入都绑定当前副屏、授权和观察结果。 */
class ScreenPolicyTest {
    private val lease = ScreenLease("run-a", "owner-a", 7, 1, 1, 10_000)
    private val viewport = ScreenViewport(800, 1200)
    private val packageName = "sample.allowed"
    private val snapshot = ScreenSnapshot("snapshot-a", lease, viewport, packageName, 100)
    private val observing = ScreenLeaseState.start(lease, viewport, setOf(packageName), 90)
    private val running = observing.recordObservation(snapshot, 100)
    private val request = ScreenInputRequest(
        lease, snapshot.id, viewport.revision, packageName, 500, "action-a", "tap:10:20",
    )

    /** 完整匹配的输入可以执行。 */
    @Test fun should_allowInput_when_currentSnapshotAndLeaseMatch() {
        assertNull(ScreenPolicy.validate(running, request, 110))
    }

    /** 恰好到期即失效，不给超时动作宽限。 */
    @Test fun should_rejectLease_when_expiryReached() {
        assertEquals(ScreenPolicyViolation.LEASE_EXPIRED, ScreenPolicy.validate(running, request, 10_000))
    }

    /** 未来epoch与旧epoch都不属于当前控制授权。 */
    @Test fun should_rejectLease_when_epochIsPastOrFuture() {
        for (epoch in listOf(0L, 2L)) {
            assertEquals(ScreenPolicyViolation.STALE_LEASE,
                ScreenPolicy.validate(running, request.copy(lease = lease.copy(epoch = epoch)), 110))
        }
    }

    /** 显示器编号复用不能继承旧屏幕的输入。 */
    @Test fun should_rejectLease_when_generationDoesNotMatchExactly() {
        for (generation in listOf(0L, 2L)) {
            assertEquals(ScreenPolicyViolation.STALE_LEASE,
                ScreenPolicy.validate(running, request.copy(lease = lease.copy(generation = generation)), 110))
        }
    }

    /** 主屏输入在任何控制状态下都被拒绝。 */
    @Test fun should_rejectInput_when_targetIsMainDisplay() {
        assertEquals(ScreenPolicyViolation.MAIN_DISPLAY,
            ScreenPolicy.validate(running, request.copy(lease = lease.copy(displayId = 0)), 110))
        assertThrows(IllegalArgumentException::class.java) {
            ScreenLeaseState.start(lease.copy(displayId = 0), viewport, setOf(packageName), 90)
        }
    }

    /** 同一显示器也不能跨任务或所有者操作。 */
    @Test fun should_rejectLease_when_runOrOwnerOrDisplayDiffers() {
        val foreignLeases = listOf(lease.copy(runId = "run-b"), lease.copy(ownerId = "owner-b"),
            lease.copy(displayId = 8), lease.copy(expiresAtElapsed = 20_000))
        foreignLeases.forEach { foreign ->
            assertEquals(ScreenPolicyViolation.STALE_LEASE,
                ScreenPolicy.validate(running, request.copy(lease = foreign), 110))
        }
    }

    /** 单调时钟倒退会拒绝输入，避免墙钟变化延长授权。 */
    @Test fun should_rejectInput_when_elapsedClockMovesBackward() {
        assertEquals(ScreenPolicyViolation.CLOCK_REVERSED, ScreenPolicy.validate(running, request, 99))
    }

    /** 动作截止时间既不能过期，也不能超出lease。 */
    @Test fun should_rejectDeadline_when_expiredOrOutsideLease() {
        assertEquals(ScreenPolicyViolation.DEADLINE_EXPIRED,
            ScreenPolicy.validate(running, request.copy(deadlineElapsed = 110), 110))
        assertEquals(ScreenPolicyViolation.DEADLINE_EXCEEDS_LEASE,
            ScreenPolicy.validate(running, request.copy(deadlineElapsed = 10_001), 110))
    }

    /** 旧观察结果不因lease未变化而继续有效。 */
    @Test fun should_rejectInput_when_snapshotWasReplaced() {
        val refreshed = running.recordObservation(snapshot.copy(id = "snapshot-b", capturedAtElapsed = 105), 105)
        assertEquals(ScreenPolicyViolation.STALE_SNAPSHOT, ScreenPolicy.validate(refreshed, request, 110))
    }

    /** 不同viewport修订不能复用同一组坐标。 */
    @Test fun should_rejectInput_when_viewportRevisionDiffers() {
        assertEquals(ScreenPolicyViolation.VIEWPORT_CHANGED,
            ScreenPolicy.validate(running, request.copy(viewportRevision = 2), 110))
    }

    /** 快照本身也必须绑定当前显示器和实际viewport。 */
    @Test fun should_rejectObservation_when_displayOrViewportDiffers() {
        assertThrows(IllegalArgumentException::class.java) {
            observing.recordObservation(snapshot.copy(lease = lease.copy(displayId = 9)), 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            observing.recordObservation(snapshot.copy(viewport = viewport.copy(width = 801)), 100)
        }
    }

    /** 授权集合和当前前台应用都参与输入校验。 */
    @Test fun should_rejectInput_when_packageIsUnauthorizedOrChanged() {
        assertEquals(ScreenPolicyViolation.PACKAGE_NOT_ALLOWED,
            ScreenPolicy.validate(running, request.copy(packageName = "sample.other"), 110))
        val twoPackages = ScreenLeaseState.start(lease, viewport, setOf(packageName, "sample.other"), 90)
            .recordObservation(snapshot, 100)
        assertEquals(ScreenPolicyViolation.PACKAGE_CHANGED,
            ScreenPolicy.validate(twoPackages, request.copy(packageName = "sample.other"), 110))
    }

    /** 只允许明确列出的副屏按键。 */
    @Test fun should_restrictKeys_when_systemNavigationIsRequested() {
        for (keyCode in listOf(4, 66)) assertTrue(ScreenPolicy.isAllowedKey(keyCode))
        for (keyCode in listOf(3, 26, 82, 83, 187, 221, 223, 224, -1, Int.MAX_VALUE)) {
            assertFalse(ScreenPolicy.isAllowedKey(keyCode))
            assertEquals(ScreenPolicyViolation.UNSUPPORTED_KEY,
                ScreenPolicy.validate(running, request.copy(keyCode = keyCode), 110))
        }
    }

    /** 动作必须提供可追踪的幂等身份。 */
    @Test fun should_rejectInput_when_actionIdentityIsEmpty() {
        assertEquals(ScreenPolicyViolation.INVALID_ACTION,
            ScreenPolicy.validate(running, request.copy(actionId = ""), 110))
        assertEquals(ScreenPolicyViolation.INVALID_ACTION,
            ScreenPolicy.validate(running, request.copy(payloadFingerprint = " "), 110))
    }
}
