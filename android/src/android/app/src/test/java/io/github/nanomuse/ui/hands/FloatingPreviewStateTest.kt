package io.github.nanomuse.ui.hands

import org.junit.Assert.*
import org.junit.Test

/** 复制中的旧画面不能在缩小、关闭或换任务之后重新显示。 */
class FloatingPreviewStateTest {
    @Test fun should_rejectOldFrame_when_collapsedAndExpandedAgain() {
        val state = FloatingPreviewState()
        state.bind("first")
        val old = state.token()
        state.changeMode(PreviewWindowMode.COLLAPSED)
        state.changeMode(PreviewWindowMode.NORMAL)
        assertFalse(state.accepts(old))
        assertTrue(state.accepts(state.token()))
    }

    @Test fun should_rejectOldFrame_when_runChanges() {
        val state = FloatingPreviewState()
        state.bind("first")
        val old = state.token()
        state.bind("second")
        assertFalse(state.accepts(old))
    }

    @Test fun should_rejectFrame_when_windowIsClosed() {
        val state = FloatingPreviewState()
        state.bind("first")
        val old = state.token()
        state.bind(null)
        assertFalse(state.accepts(old))
    }

    @Test fun should_preserveMinimization_when_sameRunIsObservedAgain() {
        val state = FloatingPreviewState()
        state.bind("first")
        state.changeMode(PreviewWindowMode.COLLAPSED)
        state.bind("first")
        assertEquals(PreviewWindowMode.COLLAPSED, state.mode)
        assertFalse(state.accepts(state.token()))
    }

    @Test fun should_resetWindowSize_when_newRunStarts() {
        val state = FloatingPreviewState()
        state.bind("first")
        state.changeMode(PreviewWindowMode.COLLAPSED)
        state.bind("second")
        assertEquals(PreviewWindowMode.NORMAL, state.mode)
        assertTrue(state.accepts(state.token()))
    }
}
