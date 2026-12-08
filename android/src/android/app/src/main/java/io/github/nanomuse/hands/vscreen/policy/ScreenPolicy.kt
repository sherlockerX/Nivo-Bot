package io.github.nanomuse.hands.vscreen.policy

/** 当前运行持有的副屏授权，所有时间均使用elapsedRealtime毫秒。 */
data class ScreenLease(
    val runId: String,
    val ownerId: String,
    val displayId: Int,
    val generation: Long,
    val epoch: Long,
    val expiresAtElapsed: Long,
)

/** 坐标对应的屏幕尺寸、旋转和修订版本。 */
data class ScreenViewport(val width: Int, val height: Int, val rotation: Int = 0, val revision: Long = 1)

/** 一次独立观察，id由调用端为每次捕获生成新的随机标识。 */
data class ScreenSnapshot(
    val id: String,
    val lease: ScreenLease,
    val viewport: ScreenViewport,
    val packageName: String,
    val capturedAtElapsed: Long,
)

/** 模型动作携带产生它的观察身份及单调时钟截止时间。 */
data class ScreenInputRequest(
    val lease: ScreenLease,
    val snapshotId: String,
    val viewportRevision: Long,
    val packageName: String,
    val deadlineElapsed: Long,
    val actionId: String,
    val payloadFingerprint: String,
    val keyCode: Int? = null,
)

/** 控制检查失败的机器可读原因，不包含用户界面文案。 */
enum class ScreenPolicyViolation {
    NO_LEASE, MAIN_DISPLAY, INVALID_LEASE, STALE_LEASE, LEASE_EXPIRED, CLOCK_REVERSED,
    DEADLINE_EXPIRED, DEADLINE_EXCEEDS_LEASE, CONTROL_NOT_RUNNING, SNAPSHOT_REQUIRED,
    STALE_SNAPSHOT, VIEWPORT_CHANGED, PACKAGE_NOT_ALLOWED, PACKAGE_CHANGED,
    UNSUPPORTED_KEY, INVALID_ACTION,
}

/** 不依赖Android的副屏输入检查。 */
object ScreenPolicy {
    private const val KEY_BACK = 4
    private const val KEY_ENTER = 66

    /** 返回首个拒绝原因，只有null代表允许。 */
    fun validate(
        state: ScreenLeaseState,
        request: ScreenInputRequest,
        nowElapsed: Long,
    ): ScreenPolicyViolation? {
        validateLease(state, request.lease, nowElapsed)?.let { return it }
        if (state.control != ScreenControl.RUNNING) return ScreenPolicyViolation.CONTROL_NOT_RUNNING
        validateDeadline(request, nowElapsed)?.let { return it }
        validateSnapshot(state, request)?.let { return it }
        if (request.actionId.isBlank() || request.payloadFingerprint.isBlank()) {
            return ScreenPolicyViolation.INVALID_ACTION
        }
        if (request.keyCode != null && !isAllowedKey(request.keyCode)) {
            return ScreenPolicyViolation.UNSUPPORTED_KEY
        }
        return null
    }

    /** 仅开放副屏返回与确认按键。 */
    fun isAllowedKey(keyCode: Int): Boolean = keyCode == KEY_BACK || keyCode == KEY_ENTER

    /** 观察和输入共用身份校验；不能仅判断传入epoch大于旧值。 */
    fun validateLease(
        state: ScreenLeaseState,
        candidate: ScreenLease,
        nowElapsed: Long,
    ): ScreenPolicyViolation? {
        val current = state.lease ?: return ScreenPolicyViolation.NO_LEASE
        if (candidate.displayId == 0 || current.displayId == 0) return ScreenPolicyViolation.MAIN_DISPLAY
        if (candidate != current) return ScreenPolicyViolation.STALE_LEASE
        if (!isValidLease(current)) return ScreenPolicyViolation.INVALID_LEASE
        if (nowElapsed < 0 || nowElapsed < state.lastNowElapsed) return ScreenPolicyViolation.CLOCK_REVERSED
        if (nowElapsed >= current.expiresAtElapsed) return ScreenPolicyViolation.LEASE_EXPIRED
        return null
    }

    /** 创建lease前检查副屏身份和有限的单调截止时间。 */
    fun isValidLease(lease: ScreenLease): Boolean =
        lease.runId.isNotBlank() && lease.ownerId.isNotBlank() && lease.displayId > 0 &&
            lease.generation > 0 && lease.epoch > 0 && lease.expiresAtElapsed > 0 &&
            lease.expiresAtElapsed < Long.MAX_VALUE

    /** 只允许有效尺寸、明确旋转和正数坐标版本。 */
    fun isValidViewport(viewport: ScreenViewport): Boolean =
        viewport.width > 0 && viewport.height > 0 && viewport.rotation in 0..3 && viewport.revision > 0

    private fun validateDeadline(request: ScreenInputRequest, nowElapsed: Long): ScreenPolicyViolation? = when {
        request.deadlineElapsed <= nowElapsed -> ScreenPolicyViolation.DEADLINE_EXPIRED
        request.deadlineElapsed > request.lease.expiresAtElapsed -> ScreenPolicyViolation.DEADLINE_EXCEEDS_LEASE
        else -> null
    }

    private fun validateSnapshot(state: ScreenLeaseState, request: ScreenInputRequest): ScreenPolicyViolation? {
        val snapshot = state.lastSnapshot ?: return ScreenPolicyViolation.SNAPSHOT_REQUIRED
        if (snapshot.id != request.snapshotId || snapshot.lease != request.lease) {
            return ScreenPolicyViolation.STALE_SNAPSHOT
        }
        if (snapshot.viewport != state.viewport || request.viewportRevision != snapshot.viewport.revision) {
            return ScreenPolicyViolation.VIEWPORT_CHANGED
        }
        if (request.packageName !in state.allowedPackages || snapshot.packageName !in state.allowedPackages) {
            return ScreenPolicyViolation.PACKAGE_NOT_ALLOWED
        }
        if (request.packageName != snapshot.packageName) return ScreenPolicyViolation.PACKAGE_CHANGED
        return null
    }
}
