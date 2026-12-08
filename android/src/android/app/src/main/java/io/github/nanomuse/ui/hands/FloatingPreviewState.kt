package io.github.nanomuse.ui.hands

/** 小窗三种尺寸，不改变副屏本身的分辨率或控制权。 */
internal enum class PreviewWindowMode { NORMAL, LARGE, COLLAPSED }

/** 位图读取开始时的窗口归属，拒绝关闭或换任务后的迟到画面。 */
internal data class PreviewWindowToken(val runId: String?, val generation: Long)

/** 只由主线程使用，窗口尺寸变化与异步位图发布共用同一代次。 */
internal class FloatingPreviewState {
    private var runId: String? = null
    private var generation = 0L
    var mode = PreviewWindowMode.NORMAL
        private set

    /** 重新观察同一任务不展开用户已缩小的窗口。 */
    fun bind(nextRunId: String?) {
        if (runId == nextRunId) return
        runId = nextRunId
        mode = PreviewWindowMode.NORMAL
        generation++
    }

    /** 尺寸切换使在途画面失效，避免缩小后又出现旧图。 */
    fun changeMode(next: PreviewWindowMode) {
        if (mode == next) return
        mode = next
        generation++
    }

    /** 锁屏、撤权等暂时隐藏也须撤销仍在复制中的帧。 */
    fun invalidateFrames() { generation++ }

    /** 捕获发起读取时的任务及窗口代次。 */
    fun token() = PreviewWindowToken(runId, generation)

    /** 只允许当前展开窗口接收同一任务的画面。 */
    fun accepts(token: PreviewWindowToken): Boolean = runId != null &&
        token == token() && mode != PreviewWindowMode.COLLAPSED
}
