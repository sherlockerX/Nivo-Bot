package io.github.nanomuse.hands.vscreen.platform

/** 不依赖Android的服务边界校验，用于在触及系统前拒绝失效动作。 */
internal object ScreenServiceRules {
    const val MAX_LEASE_MS = 5_000L
    const val MAX_GESTURE_MS = 3_000L

    /** 校验调用指向本服务本代创建的副屏。 */
    fun target(actual: Int, requested: Int, generation: Long, requestedGeneration: Long): String? = when {
        actual <= 0 || requested <= 0 || actual != requested -> "DISPLAY_TARGET_UNCONFIRMED"
        generation <= 0 || generation != requestedGeneration -> "CONTROL_CHANGED"
        else -> null
    }

    /** 精确匹配控制代际，并拒绝租约外的迟到动作。 */
    fun input(epoch: Long, requestedEpoch: Long, expires: Long, deadline: Long, now: Long, isAllowed: Boolean): String? = when {
        epoch <= 0 || epoch != requestedEpoch -> "CONTROL_CHANGED"
        !isAllowed -> "USER_STOPPED"
        now < 0 || now >= expires -> "LEASE_EXPIRED"
        now >= deadline -> "ACTION_EXPIRED"
        deadline > expires -> "INVALID_ACTION"
        else -> null
    }

    /** 续约不能复活已撤销或过期的epoch；显式新控制代际可以重新取得租约。 */
    fun renew(epoch: Long, requestedEpoch: Long, expires: Long, deadline: Long, now: Long, isAllowed: Boolean): String? = when {
        requestedEpoch <= 0 || requestedEpoch < epoch -> "CONTROL_CHANGED"
        now < 0 || deadline <= now || deadline - now > MAX_LEASE_MS -> "INVALID_LEASE"
        requestedEpoch == epoch && !isAllowed -> "CONTROL_CHANGED"
        requestedEpoch == epoch && now >= expires -> "LEASE_EXPIRED"
        else -> null
    }

    /** 迟到撤销只能影响其原控制代际，未知epoch不能撤销刚恢复的新租约。 */
    fun canRevoke(epoch: Long, requestedEpoch: Long): Boolean =
        requestedEpoch > 0 && epoch == requestedEpoch

    /** 旧RPC超时不能清除后续人工恢复得到的本地租约。 */
    fun shouldInvalidateLocal(generation: Long, requestedGeneration: Long, epoch: Long, requestedEpoch: Long): Boolean =
        generation == requestedGeneration && epoch <= requestedEpoch

    /** 坐标必须位于本次观察使用的副屏像素范围内。 */
    fun point(x: Int, y: Int, width: Int, height: Int): String? =
        if (x !in 0 until width || y !in 0 until height) "INVALID_ACTION" else null

    /** 单次手势有界，取消信号在手势内部逐段检查。 */
    fun duration(duration: Long): String? =
        if (duration !in 1..MAX_GESTURE_MS) "INVALID_ACTION" else null

    /** 仅允许操作已经观察过的包，并拒绝与用户主屏的同包争用。 */
    fun top(expected: String?, actual: String?, isOnMain: Boolean): String? = when {
        expected.isNullOrBlank() || expected != actual -> "REREAD_REQUIRED"
        isOnMain -> "APP_WITH_USER"
        else -> null
    }

    /** 限制Surface内存预算，拒绝零尺寸、溢出和极端密度。 */
    fun size(width: Int, height: Int, density: Int): String? = when {
        width !in 240..2160 || height !in 240..4096 -> "INVALID_DISPLAY_CONFIG"
        width.toLong() * height > 8_294_400L -> "INVALID_DISPLAY_CONFIG"
        density !in 120..640 -> "INVALID_DISPLAY_CONFIG"
        else -> null
    }

    /** 首期只开放能定向发送的返回与回车，避免全局系统按键。 */
    fun key(keyCode: Int): String? =
        if (keyCode == 4 || keyCode == 66) null else "ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY"

    /** 动作绑定创建时的观察身份，禁止旧动作借用新租约。 */
    fun expectation(generation: Long, expectedGeneration: Long, epoch: Long, expectedEpoch: Long): String? =
        if (generation <= 0 || generation != expectedGeneration || epoch <= 0 || epoch != expectedEpoch) "CONTROL_CHANGED" else null

    /** 同包内页面切换或任务重建也会使旧动作失效。 */
    fun observation(expectedTask: Int, actualTask: Int, expectedComponent: String?, actualComponent: String?): String? =
        if (expectedTask != actualTask || expectedComponent != actualComponent) "REREAD_REQUIRED" else null
}

/** 可供宿主直接映射到用户提示的固定协议错误码。 */
class ScreenFailure(val code: String, message: String = code, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/** 将纯规则的拒绝结果转换为结构化错误。 */
internal fun requireScreenRule(error: String?) {
    if (error != null) throw ScreenFailure(error)
}
