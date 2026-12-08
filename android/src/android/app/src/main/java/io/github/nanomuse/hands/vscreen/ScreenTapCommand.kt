package io.github.nanomuse.hands.vscreen

/** 与Android无关的点击分发，明确区分一次点击、长按和连续双击。 */
internal data class ScreenTapCommand(
    val isDouble: Boolean = false,
    val isLong: Boolean = false,
    val durationValue: String? = null,
    val hasDuration: Boolean = durationValue != null,
) {
    /** 参数验证完成前不执行输入；连续双击由控制器作为一个动作处理。 */
    fun execute(singleTap: (Long) -> Unit, doubleTap: () -> Unit) {
        if (isDouble) {
            require(!isLong && !hasDuration) { "INVALID_TAP_OPTIONS" }
            doubleTap()
            return
        }
        val duration = if (hasDuration) {
            requireNotNull(durationValue?.toLongOrNull()) { "INVALID_DURATION" }
        } else if (isLong) 1_000L else 60L
        require(duration in 1..2_000) { "INVALID_DURATION" }
        singleTap(duration)
    }
}
