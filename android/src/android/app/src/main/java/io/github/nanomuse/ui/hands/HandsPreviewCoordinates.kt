package io.github.nanomuse.ui.hands

/** 副屏中的一个像素坐标。 */
internal data class PreviewPoint(val x: Int, val y: Int)

/** 与ContentScale.Fit一致的坐标映射，不把留白误作屏幕边缘。 */
internal object HandsPreviewCoordinates {
    /** 将预览位置转换到副屏像素，图片之外返回null。 */
    fun map(x: Float, y: Float, viewWidth: Int, viewHeight: Int, imageWidth: Int, imageHeight: Int): PreviewPoint? {
        if (minOf(viewWidth, viewHeight, imageWidth, imageHeight) <= 0 || !x.isFinite() || !y.isFinite()) return null
        val scale = minOf(viewWidth.toDouble() / imageWidth, viewHeight.toDouble() / imageHeight)
        val offsetX = (viewWidth - imageWidth * scale) / 2
        val offsetY = (viewHeight - imageHeight * scale) / 2
        val imageX = (x - offsetX) / scale
        val imageY = (y - offsetY) / scale
        if (imageX < 0 || imageY < 0 || imageX >= imageWidth || imageY >= imageHeight) return null
        return PreviewPoint(imageX.toInt(), imageY.toInt())
    }
}
