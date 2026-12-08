package io.github.nanomuse.ui.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 预览触控必须映射到副屏真实坐标，黑边和无效几何不能产生动作。 */
class HandsPreviewCoordinatesTest {
    @Test fun should_mapCenter_when_previewIsScaled() {
        assertEquals(PreviewPoint(360, 640), HandsPreviewCoordinates.map(180f, 320f, 360, 640, 720, 1280))
    }

    @Test fun should_rejectSideBars_when_portraitImageFitsWideBox() {
        assertNull(HandsPreviewCoordinates.map(10f, 180f, 640, 360, 720, 1280))
        assertEquals(PreviewPoint(360, 640), HandsPreviewCoordinates.map(320f, 180f, 640, 360, 720, 1280))
    }

    @Test fun should_rejectTopBars_when_landscapeImageFitsTallBox() {
        assertNull(HandsPreviewCoordinates.map(180f, 10f, 360, 640, 1280, 720))
    }

    @Test fun should_rejectInvalidSizes_when_previewHasNotLaidOut() {
        assertNull(HandsPreviewCoordinates.map(0f, 0f, 0, 0, 720, 1280))
        assertNull(HandsPreviewCoordinates.map(Float.NaN, 10f, 360, 640, 720, 1280))
    }

    @Test fun should_rejectOutsideEdges_when_pointerLeavesImage() {
        assertNull(HandsPreviewCoordinates.map(360f, 640f, 360, 640, 720, 1280))
        assertEquals(PreviewPoint(0, 0), HandsPreviewCoordinates.map(0f, 0f, 360, 640, 720, 1280))
    }
}
