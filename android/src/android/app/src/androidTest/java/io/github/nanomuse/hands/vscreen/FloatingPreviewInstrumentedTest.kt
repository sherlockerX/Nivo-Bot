package io.github.nanomuse.hands.vscreen

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.MainActivity
import com.openminis.app.R
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.offload.ShizukuManager
import com.openminis.app.ui.settings.getAppearancePrefs
import com.openminis.app.ui.settings.KEY_THEME_MODE
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import java.io.File
import java.io.FileInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 使用真实前台服务和时钟副屏，验证悬浮窗口不要求离开聊天。 */
@RunWith(AndroidJUnit4::class)
class FloatingPreviewInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    /** 隔离安装覆盖主屏焦点、键盘、窗口操作与任务结束清理，不请求外部模型。 */
    @Test
    fun should_keepChatUsable_when_serviceShowsRealSecondaryScreen() {
        assertTrue(context.packageName.endsWith(".uitest"))
        assertTrue("Grant overlay permission to the isolated installation first", Settings.canDrawOverlays(context))
        reconnectAccessibility()
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        ShizukuManager.refresh()
        assertTrue(ShizukuManager.isReady())
        val wasEnabled = Hands.enabled(context)
        val wasAllowed = CLOCK in ScreenPreferences.allowedPackages(context)
        val wasAccepted = ScreenPreferences.isDisclosureAccepted(context)
        val appearance = getAppearancePrefs(context)
        val previousTheme = appearance.getInt(KEY_THEME_MODE, 0)
        appearance.edit().putInt(KEY_THEME_MODE, 1).commit()
        Hands.setEnabled(context, true)
        ScreenPreferences.acceptDisclosure(context, true)
        ScreenPreferences.allowPackage(context, CLOCK, true)
        context.getSharedPreferences("nanomuse", Context.MODE_PRIVATE).edit()
            .putBoolean("feed.first_day", true).putBoolean("setup.done", true).commit()
        val runId = "floating-preview-${SystemClock.elapsedRealtime()}"
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("Chat input") { chatInput() != null }
                val focus = primaryFocus()
                assertNotNull(focus)
                val token = ScreenRuntime.reserveTask(context, "floating-preview-test", runId) {}
                ScreenRuntime.startForeground(context, token)
                val screen = ScreenRuntime.start(context, token.sessionId, token.runId)
                screen.openApp(CLOCK)
                await("Floating window") { overlay() != null }
                await("Clock ready") { clockButton(screen.displayId, "Start") != null }
                // 首帧从真实时钟取得，不能用单独构造的窗口或静态图片替代。
                await("Clock preview") { screen.preview()?.let { bitmap -> bitmap.recycle(); true } == true }
                assertEquals(focus, primaryFocus())
                assertFalse(overlay()!!.isFocused)
                assertAccessibleControls()
                capture("01-chat-and-preview")
                verifyDarkTheme()

                val normal = overlayBounds()
                click(R.string.nm_screen_floating_resize)
                await("Larger preview") { overlayBounds().width() > normal.width() }
                capture("02-large")
                assertAboveKeyboard()
                click(R.string.nm_screen_floating_minimize)
                await("Collapsed preview") { overlayBounds().height() < normal.height() / 2 }
                assertFalse(node(R.string.nm_screen_floating_drag)?.stateDescription.isNullOrBlank())
                capture("02-collapsed")
                click(R.string.nm_screen_floating_resize)
                await("Restored preview") { overlayBounds().height() == normal.height() }
                val beforeDrag = overlayBounds()
                val title = node(R.string.nm_screen_floating_drag)!!
                val titleBounds = Rect().also(title::getBoundsInScreen)
                drag(titleBounds.centerX(), titleBounds.centerY(), titleBounds.centerX() - 90, titleBounds.centerY() + 110)
                await("Moved preview") { overlayBounds().top != beforeDrag.top }
                val afterTitleDrag = overlayBounds()
                val statusBounds = Rect().also { node(R.string.nm_screen_floating_drag)!!.getBoundsInScreen(it) }
                val statusY = statusBounds.bottom - (18 * context.resources.displayMetrics.density).toInt()
                drag(statusBounds.centerX(), statusY, statusBounds.centerX(), statusY + 40)
                await("Moved from status line") { overlayBounds().top != afterTitleDrag.top }
                assertEquals(focus, primaryFocus())

                click(R.string.nm_screen_pause)
                await("Paused control") { screen.control == ScreenControl.PAUSED }
                capture("03-paused")
                click(R.string.nm_screen_resume)
                await("Resumed control") { screen.control == ScreenControl.OBSERVING }
                click(R.string.nm_screen_takeover)
                await("Manual control") { screen.control == ScreenControl.HUMAN_TAKEOVER }
                assertAccessibleControls(R.string.nm_screen_return)
                touchClockButton(screen.displayId, "Start")
                await("Clock started through preview") { clockButton(screen.displayId, "Pause") != null }
                capture("03-manual-clock-running")
                touchClockButton(screen.displayId, "Pause")
                await("Clock paused through preview") { clockButton(screen.displayId, "Start") != null }
                click(R.string.nm_screen_return)
                await("Returned control") { screen.control == ScreenControl.OBSERVING }
                verifyLargeText()

                // 系统字号恢复会重建聊天界面，等待新输入节点出现后再执行下一步。
                await("Chat input after font restoration") { chatInput() != null }
                val input = chatInput()!!
                val inputBounds = Rect().also(input::getBoundsInScreen)
                // 小窗刚被拖到输入框左侧，点击仍可见的输入区域，不能误点小窗停止按钮。
                val overlayArea = overlayBounds()
                val inputX = listOf(inputBounds.right - 12, inputBounds.left + 12, inputBounds.centerX())
                    .first { !overlayArea.contains(it, inputBounds.centerY()) }
                tap(inputX, inputBounds.centerY())
                await("Main keyboard") { mainWindows().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }
                val text = "Preview stays visible while I write"
                val argument = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                assertTrue(chatInput()!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, argument))
                await("Chat draft") { chatInput()?.text?.toString() == text }
                assertFalse(overlay()!!.isFocused)
                assertAboveKeyboard()
                capture("03-chat-keyboard-and-preview")
                click(R.string.nm_screen_floating_resize)
                await("Large window with keyboard") { overlayBounds().width() > normal.width() }
                assertAboveKeyboard()
                capture("03-large-with-keyboard")
                chatInput()!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") })
                shell("input keyevent 4")
                click(R.string.nm_screen_stop)
                await("Released display and overlay") { ScreenRuntime.screen.value == null && overlay() == null }
                capture("04-task-ended")
            }
        } finally {
            ScreenRuntime.release(runId)
            ScreenPreferences.allowPackage(context, CLOCK, wasAllowed)
            ScreenPreferences.acceptDisclosure(context, wasAccepted)
            Hands.setEnabled(context, wasEnabled)
            appearance.edit().putInt(KEY_THEME_MODE, previousTheme).commit()
        }
    }

    /** 原生窗口跟随应用主题重建，但不改变当前任务和主屏输入焦点。 */
    private fun verifyDarkTheme() {
        val previous = overlay()!!.id
        val focus = primaryFocus()
        getAppearancePrefs(context).edit().putInt(KEY_THEME_MODE, 2).commit()
        await("Dark preview recreated") { overlay()?.id?.let { it != previous } == true }
        assertAccessibleControls()
        capture("01-dark-preview")
        val dark = overlay()!!.id
        getAppearancePrefs(context).edit().putInt(KEY_THEME_MODE, 1).commit()
        await("Light preview recreated") { overlay()?.id?.let { it != dark } == true }
        assertEquals(focus, primaryFocus())
    }

    /** 仅在隔离模拟器切换系统字号，验证后恢复原值，不改变正式安装的数据。 */
    private fun verifyLargeText() {
        val previous = shell("settings get system font_scale").toFloatOrNull() ?: 1f
        try {
            shell("settings put system font_scale 1.5")
            await("Large text applied") { context.resources.configuration.fontScale > 1.4f }
            assertAccessibleControls()
            capture("04-large-text")
            click(R.string.nm_screen_floating_minimize)
            await("Large text capsule") { node(R.string.nm_screen_pause) == null }
            capture("04-large-text-collapsed")
            click(R.string.nm_screen_floating_resize)
            assertAccessibleControls()
        } finally {
            shell("settings put system font_scale $previous")
            await("Font scale restored") { context.resources.configuration.fontScale == previous }
        }
    }

    /** 按真实渲染边界确认按钮触区，图标的视觉尺寸不代替可点击面积。 */
    private fun assertAccessibleControls(pause: Int = R.string.nm_screen_pause) {
        val minimum = (48 * context.resources.displayMetrics.density).toInt()
        for (label in listOf(pause, R.string.nm_screen_takeover, R.string.nm_screen_stop,
            R.string.nm_screen_floating_resize, R.string.nm_screen_floating_minimize)) {
            await("Accessible ${context.getString(label)}") { node(label) != null }
            val bounds = Rect().also(node(label)!!::getBoundsInScreen)
            assertTrue("Short touch area for ${context.getString(label)}: $bounds", bounds.height() >= minimum)
            assertTrue("Narrow touch area for ${context.getString(label)}: $bounds", bounds.width() >= minimum)
        }
    }

    /** 每次查询使用新节点，避免窗口变更后读取缓存对象。 */
    private fun mainWindows(): List<AccessibilityWindowInfo> {
        automation.clearCache()
        return automation.windowsOnAllDisplays.get(0).orEmpty()
    }

    private fun overlay() = mainWindows().firstOrNull {
        find(it.root) { node -> node.contentDescription?.toString() == context.getString(R.string.nm_screen_floating) } != null
    }
    private fun overlayBounds() = Rect().also { overlay()?.getBoundsInScreen(it) }
    private fun primaryFocus() = mainWindows().firstOrNull { it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.id

    /** 放大后也不能把任务按钮压到聊天键盘后面。 */
    private fun assertAboveKeyboard() {
        await("Preview controls above keyboard") {
            val keyboard = mainWindows().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val bounds = keyboard?.let { Rect().also(it::getBoundsInScreen) }
            overlay() != null && (bounds == null || overlayBounds().bottom <= bounds.top)
        }
    }

    private fun find(root: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null || predicate(root)) return root
        repeat(root.childCount) { index -> find(root.getChild(index), predicate)?.let { return it } }
        return null
    }

    private fun chatInput() = mainWindows().asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { find(it.root) { node -> node.isEditable && node.packageName == context.packageName } }.firstOrNull()

    private fun node(resource: Int) = find(overlay()?.root) { it.contentDescription?.toString() == context.getString(resource) }

    /** 只读取隔离时钟的真实按钮位置，人工点击通过小窗触摸回调送达。 */
    private fun clockButton(displayId: Int, label: String): Rect? =
        MinisAccessibilityService.getInstance()?.windowsOnAllDisplays?.get(displayId).orEmpty()
            .asSequence().mapNotNull { find(it.root) { node -> node.contentDescription?.toString() == label } }
            .firstOrNull()?.let { Rect().also(it::getBoundsInScreen) }

    private fun touchClockButton(displayId: Int, label: String) {
        val target = clockButton(displayId, label) ?: error("Clock button unavailable: $label")
        val preview = Rect().also { node(R.string.nm_screen_preview)!!.getBoundsInScreen(it) }
        val scale = minOf(preview.width() / 720f, preview.height() / 1280f)
        val offsetX = (preview.width() - 720 * scale) / 2
        val offsetY = (preview.height() - 1280 * scale) / 2
        tap((preview.left + offsetX + target.centerX() * scale).toInt(),
            (preview.top + offsetY + target.centerY() * scale).toInt())
    }

    /** 按真实窗口的无障碍标签点击，不依赖主屏固定坐标。 */
    private fun click(resource: Int) {
        await("Button ${context.getString(resource)}") { node(resource)?.isEnabled == true }
        assertTrue(node(resource)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /** 使用实际主屏触摸事件验证窗口拖动和输入框点击。 */
    private fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int) {
        val start = SystemClock.uptimeMillis()
        fun event(action: Int, x: Int, y: Int) {
            val motion = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            motion.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(automation.injectInputEvent(motion, true)) } finally { motion.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, fromX, fromY)
        Thread.sleep(80)
        event(MotionEvent.ACTION_MOVE, toX, toY)
        Thread.sleep(80)
        event(MotionEvent.ACTION_UP, toX, toY)
    }

    private fun tap(x: Int, y: Int) = drag(x, y, x, y)

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        capture("failed-${label.hashCode()}")
        mainWindows().forEach { window -> android.util.Log.i("FloatingPreviewTest",
            "window id=${window.id} type=${window.type} title=${window.title} root=${window.root?.contentDescription}") }
        fail("Timed out: $label")
    }

    /** 截取整个主屏，证明确实同时显示聊天和服务拥有的小窗。 */
    private fun capture(name: String) {
        val bitmap = automation.takeScreenshot() ?: error("Main screenshot unavailable")
        try {
            val directory = File(context.getExternalFilesDir(null), "floating-preview-verification").apply { mkdirs() }
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }

    private fun shell(command: String) = automation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText().trim() }
    }

    /** 测试进程重启后恢复已有授权，仅适用于隔离测试包。 */
    private fun reconnectAccessibility() {
        val enabled = shell("settings get secure enabled_accessibility_services")
        val component = "${context.packageName}/com.openminis.app.accessibility.MinisAccessibilityService"
        assertTrue(component in enabled.split(':'))
        val remaining = enabled.split(':').filter { it != component }.joinToString(":")
        if (remaining.isEmpty()) shell("settings delete secure enabled_accessibility_services")
        else shell("settings put secure enabled_accessibility_services $remaining")
        Thread.sleep(500)
        shell("settings put secure enabled_accessibility_services $enabled")
        await("Accessibility reconnect") { MinisAccessibilityService.getInstance() != null }
    }

    private companion object { const val CLOCK = "com.google.android.deskclock" }
}
