package io.github.nanomuse.hands.vscreen.platform

/** 为副屏建立输入法隔离，只有实际读回隐藏策略才允许启动应用。 */
internal class ScreenImeIsolation(
    private val writePolicy: (Int, Int) -> Unit,
    private val readPolicy: (Int) -> Int,
    private val waitForPolicy: () -> Unit,
) {
    /** 主屏和无效屏幕始终拒绝，系统缓存传播仅作有界等待。 */
    fun configure(displayId: Int): Boolean {
        if (displayId <= 0) return false
        writePolicy(displayId, HIDE)
        repeat(READ_ATTEMPTS) { attempt ->
            if (isIsolated(displayId)) return true
            if (attempt < READ_ATTEMPTS - 1) waitForPolicy()
        }
        return false
    }

    /** 动作前仅核对当前策略，失效时不擅自修改系统设置。 */
    fun isIsolated(displayId: Int): Boolean = displayId > 0 && readPolicy(displayId) == HIDE

    private companion object {
        // Android的DISPLAY_IME_POLICY_HIDE值稳定为2；不依赖Android类以便验证门禁。
        const val HIDE = 2
        const val READ_ATTEMPTS = 3
    }
}
