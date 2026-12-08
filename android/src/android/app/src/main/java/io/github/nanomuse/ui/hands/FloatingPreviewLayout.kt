package io.github.nanomuse.ui.hands

/** 主屏扣除系统栏、刘海和键盘后的可用像素范围。 */
internal data class PreviewBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** 用户拖动后的位置，以屏幕像素记录。 */
internal data class PreviewPosition(val x: Int, val y: Int)

/** 窗口与预览区域的尺寸，按钮区域始终计入总高度。 */
internal data class PreviewWindowFrame(val x: Int, val y: Int, val width: Int, val height: Int,
    val previewHeight: Int, val isCollapsed: Boolean)

/** 纯几何计算，旋转、键盘和大尺寸预览统一按可见边界约束。 */
internal object FloatingPreviewLayout {
    /** 无焦点小窗可能收不到键盘内边距，使用主屏输入法窗口范围补足。 */
    fun avoidKeyboard(bounds: PreviewBounds, imeInsetsBottom: Int, keyboardBounds: PreviewBounds?): PreviewBounds {
        val keyboard = keyboardBounds?.takeIf {
            it.right > it.left && it.bottom > it.top && it.left < bounds.right &&
                it.right > bounds.left && it.top < bounds.bottom && it.bottom > bounds.top
        }
        val bottom = minOf(bounds.bottom - imeInsetsBottom.coerceAtLeast(0), keyboard?.top ?: bounds.bottom)
        return bounds.copy(bottom = bottom.coerceAtLeast(bounds.top + 1))
    }

    /** 默认靠右放置，屏幕缩小时保留已拖动的位置并限制在边界内。 */
    fun place(bounds: PreviewBounds, density: Float, mode: PreviewWindowMode, position: PreviewPosition?): PreviewWindowFrame {
        val availableWidth = (bounds.right - bounds.left).coerceAtLeast(1)
        val availableHeight = (bounds.bottom - bounds.top).coerceAtLeast(1)
        val margin = minOf((12 * density).toInt(), availableWidth / 8, availableHeight / 8)
        val maximumWidth = (availableWidth - margin * 2).coerceAtLeast(1)
        val maximumHeight = (availableHeight - margin * 2).coerceAtLeast(1)
        // 空间不足时暂时收起，而非让按钮挤出窗口；可用空间恢复后回到原尺寸。
        val isCollapsed = mode == PreviewWindowMode.COLLAPSED || maximumHeight < 192 * density ||
            maximumWidth < 168 * density
        val effectiveMode = if (isCollapsed) PreviewWindowMode.COLLAPSED else mode
        val requestedWidth = when (effectiveMode) {
            PreviewWindowMode.NORMAL -> minOf(192 * density, availableWidth * 0.46f).coerceAtLeast(168 * density)
            PreviewWindowMode.LARGE -> minOf(320 * density, availableWidth * 0.78f)
            PreviewWindowMode.COLLAPSED -> 144 * density
        }.toInt()
        val width = requestedWidth.coerceIn(1, maximumWidth)
        val controlsHeight = if (isCollapsed) (48 * density).toInt() else
            (52 * density).toInt() + (64 * density).toInt()
        val previewHeight = if (isCollapsed) 0 else
            minOf((width - (8 * density).toInt() * 2) * 16 / 9, (maximumHeight - controlsHeight).coerceAtLeast(0))
        val height = (controlsHeight + previewHeight).coerceIn(1, maximumHeight)
        val left = bounds.left + margin
        val top = bounds.top + margin
        val right = (bounds.right - margin - width).coerceAtLeast(left)
        val bottom = (bounds.bottom - margin - height).coerceAtLeast(top)
        return PreviewWindowFrame((position?.x ?: right).coerceIn(left, right),
            (position?.y ?: top).coerceIn(top, bottom), width, height, previewHeight, isCollapsed)
    }
}
