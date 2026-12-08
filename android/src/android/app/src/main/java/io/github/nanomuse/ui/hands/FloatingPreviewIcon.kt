package io.github.nanomuse.ui.hands

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** 小窗使用同一笔触的矢量符号，避免字符箭头随字体变形。 */
internal enum class PreviewIcon { PAUSE, PLAY, TOUCH, STOP, EXPAND, SHRINK, MINIMIZE, SCREEN }

/** 按实际边界缩放24单位图形，不依赖图片资源或持续动画。 */
internal class FloatingPreviewIcon(private val icon: PreviewIcon, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }

    /** 以统一视框绘制控制图标。 */
    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        when (icon) {
            PreviewIcon.PAUSE -> {
                canvas.drawRoundRect(6f, 4f, 9f, 20f, 1f, 1f, paint)
                canvas.drawRoundRect(15f, 4f, 18f, 20f, 1f, 1f, paint)
            }
            PreviewIcon.PLAY -> path(canvas, 8f, 5f, 19f, 12f, 8f, 19f, 8f, 5f)
            PreviewIcon.STOP -> canvas.drawRoundRect(5f, 5f, 19f, 19f, 3f, 3f, paint)
            PreviewIcon.MINIMIZE -> canvas.drawLine(6f, 12f, 18f, 12f, paint)
            PreviewIcon.EXPAND -> {
                path(canvas, 14f, 4f, 20f, 4f, 20f, 10f)
                path(canvas, 4f, 14f, 4f, 20f, 10f, 20f)
                canvas.drawLine(20f, 4f, 14f, 10f, paint)
                canvas.drawLine(4f, 20f, 10f, 14f, paint)
            }
            PreviewIcon.SHRINK -> {
                path(canvas, 20f, 10f, 14f, 10f, 14f, 4f)
                path(canvas, 10f, 20f, 10f, 14f, 4f, 14f)
                canvas.drawLine(14f, 10f, 20f, 4f, paint)
                canvas.drawLine(10f, 14f, 4f, 20f, paint)
            }
            PreviewIcon.SCREEN -> {
                canvas.drawRoundRect(6f, 2f, 18f, 22f, 3f, 3f, paint)
                canvas.drawLine(10f, 18f, 14f, 18f, paint)
            }
            PreviewIcon.TOUCH -> {
                path(canvas, 9f, 13f, 9f, 5f)
                canvas.drawArc(9f, 3f, 13f, 7f, 180f, 180f, false, paint)
                path(canvas, 13f, 5f, 13f, 11f, 16f, 10f, 20f, 13f, 19f, 19f, 16f, 22f,
                    10f, 22f, 4f, 15f, 5f, 13f, 9f, 16f)
            }
        }
        canvas.restoreToCount(save)
    }

    private fun path(canvas: Canvas, vararg points: Float) {
        val path = Path().apply {
            moveTo(points[0], points[1])
            for (index in 2 until points.size step 2) lineTo(points[index], points[index + 1])
        }
        canvas.drawPath(path, paint)
    }

    /** 由Android按按钮状态控制整体透明度。 */
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }

    /** 支持系统颜色过滤，不缓存窗口引用。 */
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }

    /** 图标只有线条，其他区域保持透明。 */
    @Deprecated("Android保留的Drawable兼容接口")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
