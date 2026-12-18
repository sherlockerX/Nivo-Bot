package io.github.nanomuse.focus

import android.app.Notification
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.service.ToolOverlayController
import com.openminis.app.service.SessionActivityTracker
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 隔离测试包使用临时通知，不写入专注历史。 */
@RunWith(AndroidJUnit4::class)
class LiveSurfaceInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** 实际运行前台服务，核对查看、单任务、并行任务、结束四种状态。 */
    @Test fun should_showLiveClockOnlyDuringWork_when_chatRemainsOpen() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val preferences = (context as com.openminis.app.MinisApp).backgroundSettingsRepository
        val previous = preferences.dynamicIslandEnabled.value
        val tracker = SessionActivityTracker
        fun awaitNotice(matches: (Notification) -> Boolean) {
            repeat(80) {
                val notice = manager.activeNotifications.firstOrNull { it.id == 9001 }?.notification
                if (notice != null && matches(notice)) return
                SystemClock.sleep(100)
            }
            fail("AI任务通知未同步")
        }
        try {
            preferences.setDynamicIslandEnabled(true)
            tracker.setPresent("preview-one")
            awaitNotice { !it.extras.getBoolean("android.requestPromotedOngoing") && it.actions.isNullOrEmpty() }
            tracker.setActive("preview-one", brief = "核对本周待办")
            awaitNotice { it.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && !it.actions.isNullOrEmpty() }
            tracker.setActive("preview-two", brief = "整理专注记录")
            awaitNotice { it.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("整理专注记录") }
            tracker.setInactive("preview-one")
            awaitNotice { it.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
                it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "整理专注记录" }
            tracker.setInactive("preview-two")
            awaitNotice { !it.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
                !it.extras.getBoolean("android.requestPromotedOngoing") && it.actions.isNullOrEmpty() }
        } finally {
            tracker.setInactive("preview-one")
            tracker.setInactive("preview-two")
            tracker.setAbsent("preview-one")
            preferences.setDynamicIslandEnabled(previous)
        }
    }

    /** 在隔离测试包中核对胶囊的挂载、完成状态和移除，并保存实际呈现。 */
    @Test fun should_releaseWindow_when_overlayFinishes() {
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && Settings.canDrawOverlays(context))
        val overlay = ToolOverlayController(context)
        try {
            overlay.show(null, "正在整理本周的计划", toolTitle = "核对待办")
            instrumentation.waitForIdleSync()
            assertTrue(overlay.isShown)
            capture("live-running", "核对待办")
            overlay.show(null, "Idle", false, com.openminis.app.service.ToolOutcome.Success, replyExcerpt = "已整理好本周计划")
            instrumentation.waitForIdleSync()
            capture("live-done", "已整理好本周计划")
        } finally {
            overlay.hide()
            instrumentation.waitForIdleSync()
        }
        assertFalse(overlay.isShown)
    }

    private fun changeShade(command: String) {
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cmd statusbar $command")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    private fun capture(name: String, expected: String? = null) {
        if (InstrumentationRegistry.getArguments().getString("preview") != "true") return
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (expected != null && automation.windows.none { window ->
            window.root?.findAccessibilityNodeInfosByText(expected)?.any { it.isVisibleToUser } == true
        }) {
            if (SystemClock.elapsedRealtime() > deadline) fail("未显示预期内容$expected")
            SystemClock.sleep(200)
        }
        SystemClock.sleep(if (expected == null) 2600 else 900)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            java.io.File(context.filesDir, name + ".png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { image.recycle() }
    }
    private val session = FocusSession("test", "one", "private title", null, "", "[]", "pomodoro",
        1_500_000L, startedAt = 0, updatedAt = 0, runningWall = 0, runningElapsed = 0, bootCount = 0)

    /** 从系统读回计时通知，暂停后不再走秒，结束后不残留。 */
    @Test fun should_replaceAndRemove_when_statusChanges() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        fun active() = manager.activeNotifications.firstOrNull { it.id == 48112 }?.notification
        fun awaitChange(matches: (Notification?) -> Boolean) {
            repeat(50) {
                if (matches(active())) return
                SystemClock.sleep(100)
            }
            fail("系统通知未按预期更新")
        }
        val row = session.copy(runningElapsed = SystemClock.elapsedRealtime(), bootCount =
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1))
        try {
            FocusLiveUpdate.show(context, row)
            awaitChange { it?.extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) == true }
            if (InstrumentationRegistry.getArguments().getString("preview") == "true") {
                SystemClock.sleep(1200)
                val promoted = io.github.nanomuse.status.LiveStatus.promoted(context, 48112)
                android.util.Log.i("LiveSurfaceTest", "promoted=$promoted")
                assertEquals(context.getString(com.openminis.app.R.string.nm_focus_live_focusing),
                    active()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString())
                capture("live-chip")
                changeShade("expand-notifications")
                // 系统面板可隐藏无障碍节点。用系统回读值校验通知，单独留图复核布局。
                capture("live-focus")
            }
            FocusLiveUpdate.show(context, row.copy(status = "paused", elapsedMs = 60_000))
            awaitChange { it?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.contains("24:00") == true }
            FocusLiveUpdate.show(context, row.copy(status = "finished"))
            awaitChange { it == null }
        } finally {
            FocusLiveUpdate.show(context, null)
            if (InstrumentationRegistry.getArguments().getString("preview") == "true") {
                changeShade("collapse")
                SystemClock.sleep(1500)
            }
        }
    }

    /** 未获提升时，普通通知保留系统时钟，锁屏上不显示任务原文。 */
    @Test fun should_keepClock_when_promotionDenied() {
        val notice = FocusLiveUpdate.build(context, session, 60_000, 2_000_000, false)
        assertEquals(3_440_000L, notice.`when`)
        assertEquals(1_440_000L, notice.timeoutAfter)
        assertTrue(notice.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(notice.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertFalse(notice.extras.getBoolean("android.requestPromotedOngoing"))
        assertFalse(notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains(session.title))
        assertNotNull(notice.contentIntent)
    }

    /** 暂停后停表、取消提升，保留静态剩余时长。 */
    @Test fun should_freezeRemaining_when_paused() {
        val notice = FocusLiveUpdate.build(context, session.copy(status = "paused"), 60_000, 2_000_000, true)
        assertFalse(notice.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(notice.extras.getBoolean("android.requestPromotedOngoing"))
        assertTrue(notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("24:00"))
        assertEquals(0L, notice.timeoutAfter)
    }

    /** 正计时从有效时长倒推起点，符合实时通知所需的系统模板。 */
    @Test fun should_countUp_when_stopwatchIsRunning() {
        val notice = FocusLiveUpdate.build(context, session.copy(mode = "stopwatch"), 60_000, 2_000_000, true)
        assertEquals(1_940_000L, notice.`when`)
        assertFalse(notice.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        if (Build.VERSION.SDK_INT >= 36) assertTrue(notice.hasPromotableCharacteristics())
    }
}
