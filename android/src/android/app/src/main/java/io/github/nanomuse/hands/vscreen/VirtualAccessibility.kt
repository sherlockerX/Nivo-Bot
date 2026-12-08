package io.github.nanomuse.hands.vscreen

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.openminis.app.accessibility.MinisAccessibilityService

/** 只查询经确认的副屏应用窗口，不使用全局rootInActiveWindow后备。 */
internal object VirtualAccessibility {
    /** 输入法和系统弹窗不当作目标应用节点，避免跨屏误用共享输入法。 */
    fun roots(displayId: Int, packageName: String?): List<AccessibilityNodeInfo> {
        require(displayId > 0) { "PRIMARY_SCREEN_AUTOMATION_UNSUPPORTED" }
        if (Build.VERSION.SDK_INT < 30 || packageName == null) return emptyList()
        val service = MinisAccessibilityService.getInstance() ?: return emptyList()
        return service.windowsOnAllDisplays[displayId].orEmpty().filter {
            it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
        }.mapNotNull { it.root }.filter { it.packageName?.toString() == packageName }
    }

    /** 查找目标应用当前输入框，拒绝从主屏焦点推断。 */
    fun focused(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? =
        roots.firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }

    /** 使用实际节点补充审批标签，避免只信任模型自己描述的按钮。 */
    fun words(roots: List<AccessibilityNodeInfo>, x: Int, y: Int): String? {
        fun visit(node: AccessibilityNodeInfo, depth: Int): String? {
            if (depth >= 32) return null
            val bounds = Rect().also(node::getBoundsInScreen)
            if (!bounds.contains(x, y)) return null
            val childText = (0 until node.childCount).firstNotNullOfOrNull { index ->
                node.getChild(index)?.let { visit(it, depth + 1) }
            }
            return childText ?: listOfNotNull(node.text, node.contentDescription)
                .joinToString(" ").take(200).ifBlank { null }
        }
        return roots.firstNotNullOfOrNull { visit(it, 0) }
    }
}
