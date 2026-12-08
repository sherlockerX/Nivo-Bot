package io.github.nanomuse.hands.vscreen.policy

/** 屏幕观察包含真实任务、组件、尺寸和小型像素签名，不保留原图。 */
data class ObservedScreenStamp(
    val taskId: Int,
    val component: String,
    val width: Int,
    val height: Int,
    val capturedAtElapsed: Long,
    val colors: IntArray,
)

/** 动作前重新观察后的纯匹配规则。 */
object ScreenObservationGuard {
    /** 页面变化时必须重新推理及审批，不能用旧坐标继续。 */
    fun matches(previous: ObservedScreenStamp, current: ObservedScreenStamp, nowElapsed: Long): Boolean {
        if (previous.taskId != current.taskId || previous.component != current.component) return false
        if (previous.width != current.width || previous.height != current.height) return false
        if (previous.capturedAtElapsed !in 0..nowElapsed || current.capturedAtElapsed !in previous.capturedAtElapsed..nowElapsed) return false
        if (nowElapsed - previous.capturedAtElapsed > 120_000) return false
        if (previous.colors.isEmpty() || previous.colors.size != current.colors.size) return false
        // 允许光标闪烁等小范围变化；页面明显变化时丢弃旧推理，不能据此宣称内容完全相同。
        val changed = previous.colors.indices.count { index ->
            channelDifference(previous.colors[index], current.colors[index]) > 36
        }
        return changed.toDouble() / previous.colors.size <= 0.04
    }

    private fun channelDifference(first: Int, second: Int): Int = listOf(0, 8, 16).maxOf { shift ->
        kotlin.math.abs(((first ushr shift) and 255) - ((second ushr shift) and 255))
    }
}
