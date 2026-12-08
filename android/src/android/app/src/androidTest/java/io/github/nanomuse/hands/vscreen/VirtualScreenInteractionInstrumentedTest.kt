package io.github.nanomuse.hands.vscreen

import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.offload.ShizukuManager
import io.github.nanomuse.hands.Hands
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在隔离安装中操作预装时钟，验证真实控制器、截图及副屏输入链。 */
@RunWith(AndroidJUnit4::class)
class VirtualScreenInteractionInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** 参数只选择离线测试步骤，默认只启动并观察，不发送外部数据或创建闹钟。 */
    @Test
    fun should_launchObserveAndRelease_when_clockIsAuthorized() {
        assertTrue(context.packageName.endsWith(".uitest"))
        ShizukuManager.refresh()
        assertTrue(ShizukuManager.isReady())
        reconnectTestAccessibility()
        val wasEnabled = Hands.enabled(context)
        val wasAllowed = CLOCK in ScreenPreferences.allowedPackages(context)
        Hands.setEnabled(context, true)
        ScreenPreferences.allowPackage(context, CLOCK, true)
        val controller = VirtualScreenController(context, "device-test", "clock-device-test")
        val mainWindow = focusedMainWindow()
        var rememberedTime = ""
        try {
            assertNotNull("Primary focused window is required for the isolation assertion", mainWindow)
            Log.i(TAG, "stage=connect")
            controller.connect()
            Log.i(TAG, "stage=launch")
            controller.openApp(CLOCK)
            Thread.sleep(12_000)
            capture(controller, "clock-opened")
            Log.i(TAG, "stage=clock-opened displayId=${controller.displayId} mainBefore=$mainWindow mainAfter=${focusedMainWindow()}")
            assertEquals("Opening the secondary app must not change the primary focused window", mainWindow, focusedMainWindow())
            dumpNodes(controller)
            val steps = InstrumentationRegistry.getArguments().getString("clockSteps").orEmpty()
            steps.split(';', ',').filter { it.isNotBlank() }.forEachIndexed { index, step ->
                val parts = step.split(':')
                Log.i(TAG, "stage=step index=$index action=${parts.first()}")
                when (parts.first()) {
                    "tap" -> {
                        capture(controller, "step-$index-before")
                        controller.tap(parts[1].toInt(), parts[2].toInt())
                    }
                    "wait" -> Thread.sleep(parts[1].toLong().coerceIn(0, 10_000))
                    "expect" -> assertTrue("Expected clock button: ${parts[1]}",
                        clockNodes(controller).any { it.second == parts[1] })
                    "remember" -> rememberedTime = clockSeconds(controller)
                    "advance" -> assertTrue("Stopwatch must actually advance", clockSeconds(controller) != rememberedTime)
                    "stable" -> assertEquals("Paused stopwatch must not advance", rememberedTime, clockSeconds(controller))
                    "zero" -> assertEquals("Reset must clear the stopwatch", "00", clockSeconds(controller))
                    "pause" -> {
                        controller.pause()
                        assertEquals(io.github.nanomuse.hands.vscreen.policy.ScreenControl.PAUSED, controller.control)
                        assertTrue(runCatching { controller.tap(10, 10) }.isFailure)
                    }
                    "resume" -> controller.resumeByHuman()
                    "takeover" -> {
                        controller.takeOverByHuman()
                        assertTrue(runCatching { controller.tap(10, 10) }.isFailure)
                    }
                    "humanTap" -> controller.humanTap(parts[1].toInt(), parts[2].toInt(), controller.controlEpoch)
                    else -> error("Unknown isolated test step")
                }
                if (controller.control in setOf(io.github.nanomuse.hands.vscreen.policy.ScreenControl.RUNNING,
                    io.github.nanomuse.hands.vscreen.policy.ScreenControl.OBSERVING)) {
                    Thread.sleep(700)
                    capture(controller, "step-$index-after")
                    dumpNodes(controller)
                }
                assertEquals(mainWindow, focusedMainWindow())
            }
        } finally {
            controller.close()
            ScreenPreferences.allowPackage(context, CLOCK, wasAllowed)
            Hands.setEnabled(context, wasEnabled)
        }
    }

    /** 截图使用产品实际无障碍通道并保存独立副本，供人工核对画面。 */
    private fun capture(controller: VirtualScreenController, name: String) {
        val observed = controller.observe()
        try {
            assertEquals(CLOCK, observed.packageName)
            assertEquals(720, observed.bitmap.width)
            assertEquals(1280, observed.bitmap.height)
            val directory = File(context.getExternalFilesDir(null), "vscreen-verification").apply { mkdirs() }
            File(directory, "$name.png").outputStream().use {
                assertTrue(observed.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { observed.bitmap.recycle() }
    }

    /** 仅记录测试时钟的可见节点及实际坐标，后续动作不猜测坐标。 */
    @Suppress("DEPRECATION")
    private fun dumpNodes(controller: VirtualScreenController) {
        val roots = controller.roots()
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20) return
            val bounds = Rect().also(node::getBoundsInScreen)
            Log.i(TAG, "node depth=$depth text=${node.text} desc=${node.contentDescription} id=${node.viewIdResourceName} bounds=$bounds clickable=${node.isClickable}")
            repeat(node.childCount) { index ->
                node.getChild(index)?.let { child -> try { visit(child, depth + 1) } finally { child.recycle() } }
            }
        }
        try { roots.forEach { visit(it, 0) } } finally { roots.forEach { it.recycle() } }
    }

    /** 断言目标应用的真实控件状态，避免把输入受理误当作按钮生效。 */
    @Suppress("DEPRECATION")
    private fun clockNodes(controller: VirtualScreenController): List<Triple<String?, String?, String?>> {
        val found = mutableListOf<Triple<String?, String?, String?>>()
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20) return
            found += Triple(node.viewIdResourceName, node.contentDescription?.toString(), node.text?.toString())
            repeat(node.childCount) { index ->
                node.getChild(index)?.let { child -> try { visit(child, depth + 1) } finally { child.recycle() } }
            }
        }
        val roots = controller.roots()
        try { roots.forEach { visit(it, 0) } } finally { roots.forEach { it.recycle() } }
        return found
    }

    /** 仅读取离线测试秒表的秒数，验证启动、暂停和复位结果。 */
    private fun clockSeconds(controller: VirtualScreenController): String = clockNodes(controller)
        .firstOrNull { it.first == "$CLOCK:id/stopwatch_time_text" }?.third
        ?: error("Stopwatch time is missing")

    /** 只读取主屏窗口标识，不读取主屏内容，验证没有夺取用户焦点。 */
    private fun focusedMainWindow(): Int? = MinisAccessibilityService.getInstance()
        ?.windowsOnAllDisplays?.get(0)?.firstOrNull { it.isFocused }?.id

    /** 仪器测试会杀死宿主，使已启用服务处于crashed状态；只在隔离设备重绑同一授权。 */
    private fun reconnectTestAccessibility() {
        val automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(command: String): String = automation.executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).bufferedReader().use { it.readText().trim() }
        }
        val enabled = shell("settings get secure enabled_accessibility_services")
        val component = "${context.packageName}/com.openminis.app.accessibility.MinisAccessibilityService"
        assertTrue("Enable accessibility for the isolated installation first", component in enabled.split(':'))
        val otherServices = enabled.split(':').filter { it != component }.joinToString(":")
        if (otherServices.isEmpty()) shell("settings delete secure enabled_accessibility_services") else shell("settings put secure enabled_accessibility_services $otherServices")
        Thread.sleep(500)
        shell("settings put secure enabled_accessibility_services $enabled")
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (MinisAccessibilityService.getInstance() == null && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(50)
        }
        assertNotNull("Accessibility failed to reconnect after instrumentation startup", MinisAccessibilityService.getInstance())
    }
    private companion object {
        const val CLOCK = "com.google.android.deskclock"
        const val TAG = "VirtualScreenFlowTest"
    }
}