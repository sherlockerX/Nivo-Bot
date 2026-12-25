package io.github.nanomuse.widget

/** 专注桌面组件的时长边界与步进规则。 */
internal object FocusWidgetRules {
    const val DEFAULT_MINUTES = 25
    const val MIN_MINUTES = 5
    const val MAX_MINUTES = 180
    const val STEP_MINUTES = 5

    val presets = listOf(5, 15, 25, 45, 60, 90, 120, MAX_MINUTES)

    /** 旧卡片只有四档，兼容系统升级前暂存的旧按钮。 */
    fun legacyNext(minutes: Int): Int = when (minutes) {
        5 -> 25
        25 -> 45
        45 -> 60
        60 -> 5
        else -> normalizeMinutes(minutes)
    }

    /** 将旧设置或损坏值还原为可用时长。 */
    fun normalizeMinutes(minutes: Int): Int {
        val bounded = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)
        return if (bounded % STEP_MINUTES == 0) bounded else DEFAULT_MINUTES
    }

    /** 每次点击只增减5分钟，并在5至180分钟间停止，不环绕跳回另一端。 */
    fun adjustMinutes(minutes: Int, direction: Int): Int {
        require(direction == -1 || direction == 1)
        return (normalizeMinutes(minutes) + direction * STEP_MINUTES).coerceIn(MIN_MINUTES, MAX_MINUTES)
    }
}
