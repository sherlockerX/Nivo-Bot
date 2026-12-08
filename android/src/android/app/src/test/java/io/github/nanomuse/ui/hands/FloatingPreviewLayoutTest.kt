package io.github.nanomuse.ui.hands

import org.junit.Assert.*
import org.junit.Test

/** 在小屏、横屏和键盘挤压后，所有操作按钮都必须留在可见区域。 */
class FloatingPreviewLayoutTest {
    @Test fun should_preserveInsetPreviewAspect_when_screenHasEnoughHeight() {
        val frame = FloatingPreviewLayout.place(PreviewBounds(0, 0, 400, 1000), 1f,
            PreviewWindowMode.NORMAL, null)
        assertEquals((frame.width - 16) * 16 / 9, frame.previewHeight)
        assertEquals(116, frame.height - frame.previewHeight)
    }

    @Test fun should_collapse_when_threeAccessibleActionsCannotFit() {
        val frame = FloatingPreviewLayout.place(PreviewBounds(0, 0, 180, 800), 1f,
            PreviewWindowMode.NORMAL, null)
        assertTrue(frame.isCollapsed)
    }

    @Test fun should_useKeyboardWindow_when_overlayImeInsetsAreMissing() {
        val visible = FloatingPreviewLayout.avoidKeyboard(PreviewBounds(0, 24, 400, 800), 0,
            PreviewBounds(0, 500, 400, 800))
        val frame = FloatingPreviewLayout.place(visible, 1f, PreviewWindowMode.LARGE, PreviewPosition(300, 700))
        assertEquals(500, visible.bottom)
        assertTrue(frame.y + frame.height < 500)
    }

    @Test fun should_useInsets_when_keyboardWindowIsUnavailable() {
        assertEquals(500, FloatingPreviewLayout.avoidKeyboard(PreviewBounds(0, 24, 400, 800), 300, null).bottom)
    }

    @Test fun should_ignoreEmptyOrOutsideKeyboard_when_metadataIsInvalid() {
        val bounds = PreviewBounds(0, 24, 400, 800)
        assertEquals(bounds, FloatingPreviewLayout.avoidKeyboard(bounds, 0, PreviewBounds(0, 0, 0, 0)))
        assertEquals(bounds, FloatingPreviewLayout.avoidKeyboard(bounds, 0, PreviewBounds(500, 100, 700, 600)))
    }

    @Test fun should_restoreFullHeight_when_keyboardCloses() {
        val bounds = PreviewBounds(0, 24, 400, 800)
        val keyboard = FloatingPreviewLayout.avoidKeyboard(bounds, 0, PreviewBounds(0, 500, 400, 800))
        val small = FloatingPreviewLayout.place(keyboard, 1f, PreviewWindowMode.LARGE, null)
        val large = FloatingPreviewLayout.place(FloatingPreviewLayout.avoidKeyboard(bounds, 0, null), 1f,
            PreviewWindowMode.LARGE, null)
        assertTrue(large.previewHeight > small.previewHeight)
    }

    @Test fun should_startAtRightEdge_when_noPositionWasSaved() {
        val bounds = PreviewBounds(0, 24, 400, 776)
        val frame = FloatingPreviewLayout.place(bounds, 1f, PreviewWindowMode.NORMAL, null)
        assertEquals(400 - 12 - frame.width, frame.x)
        assertEquals(36, frame.y)
        assertTrue(frame.width <= 200)
        assertTrue(frame.previewHeight > 0)
    }

    @Test fun should_clampPosition_when_keyboardOrRotationShrinksScreen() {
        val bounds = PreviewBounds(0, 20, 320, 300)
        val frame = FloatingPreviewLayout.place(bounds, 1f, PreviewWindowMode.LARGE, PreviewPosition(900, 900))
        assertTrue(frame.x >= bounds.left)
        assertTrue(frame.y >= bounds.top)
        assertTrue(frame.x + frame.width <= bounds.right)
        assertTrue(frame.y + frame.height <= bounds.bottom)
    }

    @Test fun should_keepControlsReachable_when_screenIsSmall() {
        val bounds = PreviewBounds(15, 30, 270, 250)
        val frame = FloatingPreviewLayout.place(bounds, 1.5f, PreviewWindowMode.LARGE, null)
        assertTrue(frame.width <= bounds.right - bounds.left)
        assertTrue(frame.height <= bounds.bottom - bounds.top)
        assertTrue(frame.previewHeight >= 0)
    }

    @Test fun should_removeImageArea_when_collapsed() {
        val frame = FloatingPreviewLayout.place(PreviewBounds(0, 0, 400, 800), 1f, PreviewWindowMode.COLLAPSED, null)
        assertEquals(0, frame.previewHeight)
        assertEquals(48, frame.height)
    }

    @Test fun should_temporarilyCollapse_when_keyboardLeavesTooLittleHeight() {
        val frame = FloatingPreviewLayout.place(PreviewBounds(0, 0, 400, 140), 1f,
            PreviewWindowMode.LARGE, null)
        assertTrue(frame.isCollapsed)
        assertEquals(48, frame.height)
        assertEquals(0, frame.previewHeight)
    }

    @Test fun should_restoreRequestedSize_when_keyboardSpaceReturns() {
        val frame = FloatingPreviewLayout.place(PreviewBounds(0, 0, 400, 800), 1f,
            PreviewWindowMode.LARGE, null)
        assertFalse(frame.isCollapsed)
        assertTrue(frame.previewHeight >= 64)
    }

    @Test fun should_growPreview_when_userEnlargesWindow() {
        val bounds = PreviewBounds(0, 0, 400, 900)
        val small = FloatingPreviewLayout.place(bounds, 1f, PreviewWindowMode.NORMAL, null)
        val large = FloatingPreviewLayout.place(bounds, 1f, PreviewWindowMode.LARGE, null)
        assertTrue(large.width > small.width)
        assertTrue(large.previewHeight > small.previewHeight)
    }

    @Test fun should_keepDraggedWindowInsideBounds_when_draggingPastEdges() {
        val frame = FloatingPreviewLayout.place(PreviewBounds(20, 40, 400, 800), 1f,
            PreviewWindowMode.NORMAL, PreviewPosition(-500, -600))
        assertEquals(32, frame.x)
        assertEquals(52, frame.y)
    }
}
