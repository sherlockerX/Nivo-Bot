package io.github.nanomuse.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** 在滚动识别之前暂停自动跟随。标题和正文可能同时被不同手指按住。 */
@Stable
internal class ChatReadGesture {
    var isBodyPressed by mutableStateOf(false)
        private set
    private var isHeaderPressed by mutableStateOf(false)
    val isPressed get() = isBodyPressed || isHeaderPressed

    /** 只观察按下和释放，不消耗事件，点击、长按选择及侧滑仍交给原控件。 */
    fun observe(isHeader: Boolean = false): Modifier = Modifier.pointerInput(this, isHeader) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            setPressed(isHeader, true)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                // 窗口切换、系统取消或节点移除时也必须恢复自动跟随。
                setPressed(isHeader, false)
            }
        }
    }

    private fun setPressed(isHeader: Boolean, pressed: Boolean) {
        if (isHeader) isHeaderPressed = pressed else isBodyPressed = pressed
    }
}
