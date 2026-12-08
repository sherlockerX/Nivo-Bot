package io.github.nanomuse.ui.hands

import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import com.openminis.app.accessibility.MinisAccessibilityService

/** 只读取主屏输入法窗口的类型和边界，不读取节点、文字或输入内容。 */
internal object FloatingPreviewKeyboard {
    /** 在后台查询窗口元数据，服务暂时断开时仍可使用系统内边距。 */
    fun bounds(): PreviewBounds? {
        if (Build.VERSION.SDK_INT < 30) return null
        val service = MinisAccessibilityService.getInstance() ?: return null
        val displays = try { service.windowsOnAllDisplays } catch (_: IllegalStateException) { return null }
        return try {
            displays[Display.DEFAULT_DISPLAY].orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                .mapNotNull { window ->
                    val rect = Rect().also(window::getBoundsInScreen)
                    if (rect.isEmpty) null else PreviewBounds(rect.left, rect.top, rect.right, rect.bottom)
                }.minByOrNull { it.top }
        } finally {
            // Android 12及更早版本仍使用对象池，所有显示屏的窗口引用都及时归还。
            for (index in 0 until displays.size()) {
                @Suppress("DEPRECATION")
                displays.valueAt(index).forEach { it.recycle() }
            }
        }
    }
}
