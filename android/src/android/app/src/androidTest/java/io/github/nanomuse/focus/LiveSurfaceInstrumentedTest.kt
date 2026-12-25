package io.github.nanomuse.focus

import android.app.Notification
import android.content.Context
import android.view.View
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.TextView
import com.openminis.app.R
import com.openminis.app.data.repository.AppIconRepository
import com.openminis.app.data.repository.AppIconRepository.Variant
import io.github.nanomuse.status.NotificationBrand
import io.github.nanomuse.status.TaskTimerLayout
import io.github.nanomuse.status.TaskNotification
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

    /** 在真实前台任务中单独切换通知图标，检查按钮、时钟基准和桌面入口。 */
    @Test fun should_changeOnlyNotification_when_selectingIndependentStyle() {
        val app = context as com.openminis.app.MinisApp
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val previous = NotificationBrand.choice(app)
        val launcher = AppIconRepository.current(app)
        val prefs = app.backgroundSettingsRepository
        val wasLive = prefs.dynamicIslandEnabled.value
        val preview = InstrumentationRegistry.getArguments().getString("preview") == "true"
        val id = "independent-icon"
        val tracker = SessionActivityTracker
        fun current() = manager.activeNotifications.singleOrNull { it.id == 9001 }?.notification
        fun checkStyle(variant: Variant): Notification {
            NotificationBrand.select(app, variant)
            awaitBackground {
                val posted = current()
                posted?.smallIcon?.resId == NotificationBrand.mark(variant) && !posted.actions.isNullOrEmpty()
            }
            val posted = checkNotNull(current())
            // 系统回读以实际生效的小图标与颜色为准。另在提交前检查两套构建器的图标请求。
            assertEquals(NotificationBrand.accent(variant), posted.color)
            assertFalse(posted.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            assertEquals(context.getString(R.string.bg_service_stop_action), posted.actions.single().title.toString())
            assertEquals(launcher, AppIconRepository.current(app))
            return posted
        }
        try {
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.RIGHT)
            prefs.setDynamicIslandEnabled(true)
            tracker.setPresent(id)
            val task = tracker.startChat(id, "继续进行深度的调研") {}
            val first = checkStyle(Variant.Gold)
            val base = checkClock(first)
            val gold = markBitmap(first)
            if (preview) changeShade("expand-notifications")
            capture("notice-independent-gold", "继续进行深度的调研")
            for (variant in Variant.entries.filterNot { it == Variant.Gold }) {
                val updated = checkStyle(variant)
                assertEquals(first.contentIntent, updated.contentIntent)
                assertEquals(base, checkClock(updated))
                assertFalse("通知小图标仍是黑金轮廓：" + variant, gold.sameAs(markBitmap(updated)))
                if (variant == Variant.ClassicLight) capture("notice-independent-rainbow")
            }
            checkStyle(Variant.Gold)
            task.endReply("stop", true, "本轮确实有内容", false)
            tracker.finishChat(task, isCancelled = false)
            awaitBackground { current()?.let { isResult(it, R.string.nm_tool_done) } == true }
            capture("notice-independent-done", context.getString(R.string.nm_tool_done))
            val empty = tracker.startChat(id, "没有收到有效回复") {}
            checkStyle(Variant.Gold)
            tracker.finishChat(task, isCancelled = true)
            assertTrue("旧回调结束了新一轮任务", tracker.isActive(id))
            empty.fail()
            tracker.finishChat(empty, isCancelled = false)
            awaitBackground { current()?.let { isResult(it, R.string.nm_screen_status_stopped) } == true }
            assertNull(tracker.lastReplyExcerpt.value)
            assertNull(tracker.taskOutcomes.value[id])
            capture("notice-independent-stopped", context.getString(R.string.nm_screen_status_stopped))
        } finally {
            if (preview) changeShade("collapse")
            tracker.setInactive(id, isCancelled = true)
            tracker.setAbsent(id)
            NotificationBrand.select(app, previous.variant.takeUnless { previous.followsLauncher })
            NotificationBrand.setTimerLayout(app, previous.layout)
            prefs.setDynamicIslandEnabled(wasLive)
        }
    }

    /** 检查交给系统的实际通知。旧系统可能会过滤API37的图标偏好字段。 */
    @Test fun should_requestChosenMark_when_buildingNotifications() {
        val open = TaskNotification.openChat(context, "notification-brand")
        val run = io.github.nanomuse.chat.ConversationRun("notification-brand", SystemClock.elapsedRealtime(), "周计划")
        val active = io.github.nanomuse.chat.TaskNotice(listOf(run), null)
        val normal = TaskNotification.ongoing(context, "agent_status", active, "思考", open, open, false, TaskTimerLayout.RIGHT)
        val native = TaskNotification.ongoing(context, "agent_status", active, "思考", open, open, false, TaskTimerLayout.SYSTEM)
        val compat = androidx.core.app.NotificationCompat.Builder(context, "agent_status")
        val result = io.github.nanomuse.chat.TaskResult(run.sessionId, 1000L, io.github.nanomuse.chat.TaskOutcome.DONE, run.preview(""))
        TaskNotification.decorateResult(compat, context, "周计划", result)
        for (notice in listOf(normal, native, compat.build())) {
            assertTrue("构建时缺少小图标请求，样式为" + notice.extras.getString(Notification.EXTRA_TEMPLATE),
                notice.extras.getBoolean("android.app.preferSmallIcon"))
            assertEquals(NotificationBrand.mark(NotificationBrand.current(context)), notice.smallIcon.resId)
        }
    }

    /** 从系统回读已提交的卡片，覆盖同一通知内的图标切换、按会话计时、成功和停止。 */
    @Test fun should_showLiveClockOnlyDuringWork_when_chatRemainsOpen() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val preferences = (context as com.openminis.app.MinisApp).backgroundSettingsRepository
        val previous = preferences.dynamicIslandEnabled.value
        val previousAlert = preferences.taskNotificationsEnabled.value
        val originalIcon = AppIconRepository.current(context)
        val previousChoice = NotificationBrand.choice(context)
        val tracker = SessionActivityTracker
        val preview = InstrumentationRegistry.getArguments().getString("preview") == "true"
        fun awaitNotice(matches: (Notification) -> Boolean): Notification {
            repeat(100) {
                val notice = manager.activeNotifications.firstOrNull { it.id == 9001 }?.notification
                if (notice != null && matches(notice)) return notice
                SystemClock.sleep(100)
            }
            val latest = manager.activeNotifications.firstOrNull { it.id == 9001 }?.notification
            error("AI任务通知未同步：标题=${latest?.extras?.getCharSequence(Notification.EXTRA_TITLE)}，操作数=${latest?.actions?.size}")
        }
        fun awaitResult(label: Int): Notification = awaitNotice { isResult(it, label) }
        try {
            NotificationBrand.select(context, null)
            NotificationBrand.setTimerLayout(context, TaskTimerLayout.RIGHT)
            preferences.setDynamicIslandEnabled(false)
            preferences.setTaskNotificationsEnabled(false)
            tracker.setPresent("preview-one")
            awaitNotice { it.actions.isNullOrEmpty() && !it.extras.getBoolean("android.requestPromotedOngoing") }
            tracker.setActive("preview-one", brief = "核对本周待办")
            val first = awaitNotice { !it.actions.isNullOrEmpty() && isSingleTask(it) }
            val base = checkClock(first)
            if (preview) {
                changeShade("expand-notifications")
                SystemClock.sleep(1400)
                capture("notice-running")
            }
            for (variant in Variant.entries) {
                AppIconRepository.apply(context, variant)
                val current = awaitNotice { it.color == NotificationBrand.accent(variant) }
                assertEquals(base, checkClock(current))
                assertEquals(variant, AppIconRepository.current(context))
            }
            tracker.updateToolStatus("search", "web_search", true)
            val actionKey = Notification.EXTRA_TITLE
            val working = awaitNotice { it.extras.getCharSequence(actionKey)?.toString() == context.getString(R.string.nm_notif_searching) }
            assertEquals(base, checkClock(working))
            capture("notice-new-icon")
            tracker.clearToolRunning()
            tracker.setActive("preview-two", brief = "整理专注记录")
            val multiple = awaitNotice { it.bigContentView?.layoutId == R.layout.nm_task_notice_list }
            assertEquals(context.getString(R.string.nm_notif_stop_all), multiple.actions.single().title.toString())
            instrumentation.runOnMainSync {
                val list = multiple.bigContentView.apply(context, FrameLayout(context)) as android.view.ViewGroup
                assertEquals(2, list.childCount)
                assertTrue(list.getChildAt(0).isClickable && list.getChildAt(1).isClickable)
                assertNotEquals(TaskNotification.openChat(context, "preview-one"), TaskNotification.openChat(context, "preview-two"))
                assertEquals(base, list.getChildAt(0).findViewById<Chronometer>(R.id.nm_notice_clock).base)
                assertTrue(list.getChildAt(1).findViewById<Chronometer>(R.id.nm_notice_clock).base > base)
            }
            capture("notice-parallel")
            if (preview && toggleTaskRows()) {
                capture("notice-expanded")
                toggleTaskRows()
            }
            tracker.setInactive("preview-two")
            val remaining = awaitNotice { isSingleTask(it) && !it.actions.isNullOrEmpty() }
            assertEquals(context.getString(R.string.bg_service_stop_action), remaining.actions.single().title.toString())
            assertEquals(base, checkClock(remaining))
            tracker.setInactive("preview-one")
            val done = awaitResult(R.string.nm_tool_done)
            assertFalse(done.extras.getBoolean("android.requestPromotedOngoing"))
            instrumentation.runOnMainSync {
                assertNull(done.getLargeIcon())
                val row = done.contentView.apply(context, FrameLayout(context))
                assertEquals(View.GONE, row.findViewById<View>(R.id.nm_notice_timer).visibility)
                assertEquals(View.VISIBLE, row.findViewById<View>(R.id.nm_notice_result).visibility)
                assertEquals(View.GONE, row.findViewById<Chronometer>(R.id.nm_notice_clock).visibility)
                assertEquals(context.getString(R.string.nm_tool_done), row.findViewById<TextView>(R.id.nm_notice_result).text)
            }
            capture("notice-done")
            tracker.setActive("preview-one", brief = "第二轮")
            assertTrue(checkClock(awaitNotice { !it.actions.isNullOrEmpty() }) > base)
            tracker.markStreamError("preview-one")
            tracker.setInactive("preview-one")
            awaitResult(R.string.nm_task_failed)
            capture("notice-failed")
            tracker.setActive("preview-one", brief = "停止测试")
            awaitNotice { !it.actions.isNullOrEmpty() }
            tracker.setInactive("preview-one", isCancelled = true)
            awaitResult(R.string.nm_screen_status_stopped)
            capture("notice-stopped")
        } finally {
            if (preview) changeShade("collapse")
            tracker.setInactive("preview-one", isCancelled = true)
            tracker.setInactive("preview-two", isCancelled = true)
            tracker.setAbsent("preview-one")
            AppIconRepository.apply(context, originalIcon)
            NotificationBrand.select(context, previousChoice.variant.takeUnless { previousChoice.followsLauncher })
            NotificationBrand.setTimerLayout(context, previousChoice.layout)
            preferences.setDynamicIslandEnabled(previous)
            preferences.setTaskNotificationsEnabled(previousAlert)
        }
    }

    /** 主页没有独立的聊天路由，结果短暂可见，后续新任务不被旧清理回调停止。 */
    @Test fun should_showBriefResult_when_homeHasNoChatRoute() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val tracker = SessionActivityTracker
        fun current() = manager.activeNotifications.firstOrNull { it.id == 9001 }?.notification
        fun waitForState(check: (Notification?) -> Boolean) {
            repeat(110) {
                if (check(current())) return
                SystemClock.sleep(100)
            }
            error("首页任务状态未按预期更新")
        }
        io.github.nanomuse.ui.UiCardFixture().use {
            try {
                tracker.setActive("home-notice", brief = "检查本周待办")
                waitForState { !it?.actions.isNullOrEmpty() }
                tracker.setInactive("home-notice")
                waitForState { it != null && isResult(it, R.string.nm_tool_done) }
                waitForState { it == null }
            } finally {
                tracker.setInactive("home-notice", isCancelled = true)
            }
        }
    }

    /** 关闭主页后测试独立结果通知，避免出现双卡片、活动时钟和停止按钮。 */
    @Test fun should_postOneResult_when_chatCompletesInBackground() {
        val app = context as com.openminis.app.MinisApp
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val previous = app.backgroundSettingsRepository.taskNotificationsEnabled.value
        val previousTimer = NotificationBrand.choice(app).layout
        val id = "preview-background"
        val tracker = SessionActivityTracker
        try {
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.RIGHT)
            app.backgroundSettingsRepository.setTaskNotificationsEnabled(true)
            awaitBackground { !app.isAppForeground() }
            tracker.setActive(id, brief = "整理清单")
            awaitBackground { manager.activeNotifications.any { it.id == 9001 && !it.notification.actions.isNullOrEmpty() } }
            tracker.setInactive(id)
            awaitBackground {
                val active = manager.activeNotifications
                active.none { it.id == 9001 } && active.count { it.id == id.hashCode() } == 1
            }
            val done = manager.activeNotifications.single { it.id == id.hashCode() }.notification
            assertTrue(done.actions.isNullOrEmpty())
            assertNotNull(done.contentIntent)
            assertFalse(done.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            assertNull(done.getLargeIcon())
            assertTrue(done.extras.getCharSequence(Notification.EXTRA_TEXT)?.contains(context.getString(R.string.nm_tool_done)) == true)
            assertEquals(R.layout.nm_task_notice, done.contentView.layoutId)
            val empty = tracker.startChat(id, "工具后没有最终回答") {}
            empty.noteText("先调用工具")
            empty.beginAttempt()
            empty.endReply("stop", true, "", false)
            tracker.finishChat(empty, isCancelled = false)
            awaitBackground {
                val latest = manager.activeNotifications.singleOrNull { it.id == id.hashCode() }?.notification
                latest?.extras?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.contains(context.getString(R.string.nm_screen_status_stopped)) == true
            }
        } finally {
            tracker.setInactive(id, isCancelled = true)
            manager.cancel(id.hashCode())
            NotificationBrand.setTimerLayout(app, previousTimer)
            app.backgroundSettingsRepository.setTaskNotificationsEnabled(previous)
        }
    }

    private fun awaitBackground(matches: () -> Boolean) {
        repeat(100) {
            if (matches()) return
            SystemClock.sleep(100)
        }
        error("后台任务通知未替换运行中的通知")
    }

    private fun isSingleTask(notice: Notification): Boolean =
        notice.bigContentView?.layoutId == R.layout.nm_task_notice

    private fun isResult(notice: Notification, label: Int): Boolean {
        if (!notice.actions.isNullOrEmpty() || notice.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) return false
        val expected = context.getString(label)
        return notice.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == expected
    }

    private fun checkClock(notice: Notification): Long {
        assertEquals(NotificationBrand.mark(NotificationBrand.current(context)), notice.smallIcon.resId)
        assertNotNull(notice.contentIntent)
        assertNull(notice.getLargeIcon())
        var base = 0L
        instrumentation.runOnMainSync {
            val row = notice.contentView.apply(context, FrameLayout(context))
            val clock = row.findViewById<Chronometer>(R.id.nm_notice_clock)
            val timer = row.findViewById<View>(R.id.nm_notice_timer)
            assertEquals(View.VISIBLE, timer.visibility)
            assertEquals(1, (timer as android.view.ViewGroup).childCount)
            assertSame(clock, timer.getChildAt(0))
            assertEquals(View.VISIBLE, clock.visibility)
            assertEquals(NotificationBrand.clockColor(context), clock.currentTextColor)
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                assertEquals(NotificationBrand.clockSurface(context), timer.backgroundTintList?.defaultColor)
            }
            assertEquals(View.GONE, row.findViewById<TextView>(R.id.nm_notice_result).visibility)
            base = clock.base
        }
        return base
    }

    /** 并行时点脚本行进入运行记录，聊天行仍打开自己的会话。 */
    @Test fun should_routeEachRow_when_scriptAndChatRunTogether() {
        val runId = io.github.nanomuse.routines.ScheduledResult.sessionless("daily-check")
        assertEquals("minis://settings/scheduled_tasks/daily-check", TaskNotification.destination(runId).toString())
        assertEquals("minis://session/work", TaskNotification.destination("work").toString())
    }

    /** 窄屏下任务名可以折行或省略，右侧小时位和中文终态必须完整可读。 */
    @Test fun should_keepClockAndResultReadable_when_spaceIsLimited() {
        val intent = TaskNotification.openChat(context, "narrow-preview")
        val run = io.github.nanomuse.chat.ConversationRun("narrow-preview", SystemClock.elapsedRealtime() - 37_391_000L,
            "整理本周任务并汇总全部专注时间和接下来的安排")
        val width = (178 * context.resources.displayMetrics.density).toInt()
        val height = (48 * context.resources.displayMetrics.density).toInt()
        fun compact(notice: io.github.nanomuse.chat.TaskNotice): View {
            val card = TaskNotification.ongoing(context, "agent_status", notice, "正在思考", intent, intent, false, TaskTimerLayout.RIGHT)
            val row = card.contentView.apply(context, FrameLayout(context))
            row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            row.layout(0, 0, width, row.measuredHeight)
            val title = row.findViewById<TextView>(R.id.nm_notice_title)
            val caption = row.findViewById<TextView>(R.id.nm_notice_detail)
            assertEquals(run.preview(""), title.text.toString())
            assertTrue("标题宽度为"+title.width, title.width > 0)
            assertTrue("标题高度="+title.height+"，内容高度="+title.layout.height, title.height >= title.layout.height)
            assertTrue("说明高度="+caption.height+"，内容高度="+caption.layout.height+"，宽度="+caption.width,
                caption.height >= caption.layout.height)
            return row
        }
        instrumentation.runOnMainSync {
            val active = compact(io.github.nanomuse.chat.TaskNotice(listOf(run), null))
            val clock = active.findViewById<Chronometer>(R.id.nm_notice_clock)
            assertTrue(clock.text.toString().count { it == ':' } == 2)
            assertTrue(clock.paint.measureText(clock.text.toString()) <= clock.width - clock.paddingStart - clock.paddingEnd + 1)
            for (outcome in io.github.nanomuse.chat.TaskOutcome.entries) {
                val result = io.github.nanomuse.chat.TaskResult(run.sessionId, 37_391_000L, outcome, run.preview(""))
                val finished = compact(io.github.nanomuse.chat.TaskNotice(emptyList(), result))
                val badge = finished.findViewById<TextView>(R.id.nm_notice_result)
                assertEquals(TaskNotification.resultLabel(context, outcome), badge.text.toString())
                assertEquals(0, badge.layout.getEllipsisCount(0))
                assertEquals(0, finished.findViewById<TextView>(R.id.nm_notice_detail).layout.getEllipsisCount(0))
                assertTrue(badge.background != null)
            }
        }
    }

    /** 实时更新保持系统原生模板，用系统秒表表达时长，不把数字绘到小图上。 */
    @Test fun should_useSystemClock_when_usingLiveUpdates() {
        if (Build.VERSION.SDK_INT < 36) return
        val intent = TaskNotification.openChat(context, "preview")
        val run = io.github.nanomuse.chat.ConversationRun("preview", SystemClock.elapsedRealtime() - 4_000, "准备清单")
        val notice = TaskNotification.ongoing(context, "agent_status",
            io.github.nanomuse.chat.TaskNotice(listOf(run), null), "正在处理", intent, intent, true, TaskTimerLayout.AUTOMATIC)
        assertTrue(notice.hasPromotableCharacteristics())
        assertTrue(notice.extras.getBoolean("android.requestPromotedOngoing"))
        assertEquals(1, notice.actions.size)
        checkSystemTimer(notice, run.startedAt)
    }

    private fun checkSystemTimer(notice: Notification, base: Long) {
        assertEquals(NotificationBrand.mark(NotificationBrand.current(context)), notice.smallIcon.resId)
        assertNull(notice.getLargeIcon())
        assertNull(notice.contentView)
        assertTrue(notice.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(notice.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        val elapsed = SystemClock.elapsedRealtime() - base
        assertTrue(kotlin.math.abs(System.currentTimeMillis() - notice.`when` - elapsed) < 300L)
    }

    /** 切换兼容模式不改变任务起点或按钮，也不需要每秒重发通知。 */
    @Test fun should_keepTimerAndActions_when_switchingSystemMode() {
        val app = context as com.openminis.app.MinisApp
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val prefs = app.backgroundSettingsRepository
        val previous = prefs.dynamicIslandEnabled.value
        val previousTimer = NotificationBrand.choice(app).layout
        val tracker = SessionActivityTracker
        val id = "native-clock-test"
        fun current() = manager.activeNotifications.singleOrNull { it.id == 9001 }
        try {
            prefs.setDynamicIslandEnabled(false)
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.RIGHT)
            tracker.setPresent(id)
            tracker.setActive(id, brief = "整理本周计划")
            awaitBackground { current()?.notification?.let { !it.actions.isNullOrEmpty() && isSingleTask(it) } == true }
            val first = checkNotNull(current()).notification
            val base = checkClock(first)
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.SYSTEM)
            awaitBackground { current()?.notification?.extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) == true }
            val native = checkNotNull(current())
            checkSystemTimer(native.notification, base)
            assertEquals(first.contentIntent, native.notification.contentIntent)
            assertEquals(first.actions.single().actionIntent, native.notification.actions.single().actionIntent)
            SystemClock.sleep(1_300L)
            assertEquals(native.postTime, current()?.postTime)
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.RIGHT)
            awaitBackground { current()?.notification?.let { isSingleTask(it) } == true }
            assertEquals(base, checkClock(checkNotNull(current()).notification))
            tracker.setInactive(id)
            awaitBackground { current()?.notification?.let { isResult(it, R.string.nm_tool_done) } == true }
        } finally {
            tracker.setInactive(id, isCancelled = true)
            tracker.setAbsent(id)
            NotificationBrand.setTimerLayout(app, previousTimer)
            prefs.setDynamicIslandEnabled(previous)
        }
    }

    /** 通过系统回读检查真实任务、工具切换、兼容计时和后台结果。 */
    @Test fun should_showReadableClock_when_usingTaskCard() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val channel = "origin-notice-test"
        val id = 71045
        val intent = TaskNotification.openChat(context, "origin-preview")
        val ledger = io.github.nanomuse.chat.ConversationRunLedger()
        val started = SystemClock.elapsedRealtime() - 62_000L
        ledger.start("origin-preview", started, "核对本周待办")
        fun post(action: String, layout: TaskTimerLayout = TaskTimerLayout.RIGHT): Notification {
            val notice = TaskNotification.ongoing(context, channel, ledger.notice(emptySet()), action,
                intent, intent, false, layout)
            val before = manager.activeNotifications.firstOrNull { it.id == id }?.postTime
            manager.notify(id, notice)
            awaitBackground { manager.activeNotifications.any { it.id == id && it.postTime != before } }
            return manager.activeNotifications.single { it.id == id }.notification
        }
        val preview = InstrumentationRegistry.getArguments().getString("preview") == "true"
        try {
            manager.createNotificationChannel(android.app.NotificationChannel(channel, "计时布局验证",
                android.app.NotificationManager.IMPORTANCE_LOW))
            val thinking = context.getString(R.string.nm_steps_title_thinking)
            val first = post(thinking)
            assertEquals(started, checkClock(first))
            if (preview) changeShade("expand-notifications")
            capture("notice-origin-running")
            SystemClock.sleep(1_100L)
            val action = context.getString(R.string.nm_notif_searching)
            val working = post(action)
            assertEquals(started, checkClock(working))
            assertEquals(action, working.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertEquals(1, working.actions.size)
            capture("notice-origin-working")
            SystemClock.sleep(450L)
            checkSystemTimer(post(action, TaskTimerLayout.SYSTEM), started)
            capture("notice-origin-system")
            val result = checkNotNull(ledger.finish("origin-preview", false, started + 75_000L))
            SystemClock.sleep(450L)
            val done = post(thinking)
            assertTrue(isResult(done, R.string.nm_tool_done))
            assertTrue(done.extras.getCharSequence(Notification.EXTRA_TEXT)?.contains("01:15") == true)
            capture("notice-origin-done")
            val background = androidx.core.app.NotificationCompat.Builder(context, channel)
            TaskNotification.decorateResult(background, context, "周计划", result, systemTimer = true)
            val receipt = background.build()
            assertNull(receipt.getLargeIcon())
            assertTrue(isResult(receipt, R.string.nm_tool_done))
            assertTrue(receipt.extras.getCharSequence(Notification.EXTRA_TEXT)?.contains("01:15") == true)
        } finally {
            if (preview) changeShade("collapse")
            manager.cancel(id)
            manager.deleteNotificationChannel(channel)
        }
    }

    private fun markBitmap(notice: Notification): android.graphics.Bitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            val icon = checkNotNull(notice.smallIcon.loadDrawable(context))
            icon.setBounds(0, 0, bitmap.width, bitmap.height)
            icon.draw(android.graphics.Canvas(bitmap))
        }
        return bitmap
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

    /** 仅预览时点测试通知的系统展开按钮，禁止操作其他通知和停止按钮。 */
    private fun toggleTaskRows(): Boolean {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        val panel = automation.windows.mapNotNull { it.root }.firstOrNull {
            it.packageName == "com.android.systemui" && it.findAccessibilityNodeInfosByText("核对本周待办").isNotEmpty()
        } ?: return false
        var node = panel.findAccessibilityNodeInfosByText("核对本周待办").firstOrNull { it.isVisibleToUser }
        repeat(10) {
            val row = node ?: return false
            val button = row.findAccessibilityNodeInfosByViewId("android:id/expand_button")
                .singleOrNull { it.isVisibleToUser && it.isClickable }
            if (button != null) return button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            node = row.parent
        }
        return false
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

    /** 在隔离包暂停计时，实时检查换图标不会重置时间或使原点击入口失效。 */
    @Test fun should_preserveFocusLinkAndTime_when_iconChanges() = kotlinx.coroutines.runBlocking<Unit> {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".uitest") && manager.areNotificationsEnabled())
        val store = FocusStore.get(context)
        org.junit.Assume.assumeTrue(store.dao.active(store.ownerKey) == null)
        val original = AppIconRepository.current(context)
        val previous = NotificationBrand.choice(context)
        val target = if (original == Variant.Gold) Variant.Sunset else Variant.Gold
        val row = session.copy(ownerKey = store.ownerKey, id = java.util.UUID.randomUUID().toString(),
            status = "paused", elapsedMs = 60_000)
        fun current() = manager.activeNotifications.firstOrNull { it.id == 48112 }?.notification
        try {
            NotificationBrand.select(context, null)
            store.dao.putSession(row)
            FocusLiveUpdate.show(context, row)
            awaitBackground { current()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.contains("24:00") == true }
            val first = checkNotNull(current())
            assertTrue(AppIconRepository.apply(context, target))
            awaitBackground { current()?.smallIcon?.resId == NotificationBrand.mark(target) }
            val updated = checkNotNull(current())
            assertEquals(first.contentIntent, updated.contentIntent)
            assertEquals(first.contentIntent, FocusLiveUpdate.open(context))
            assertEquals(first.extras.getCharSequence(Notification.EXTRA_TEXT), updated.extras.getCharSequence(Notification.EXTRA_TEXT))
            NotificationBrand.select(context, original)
            awaitBackground { current()?.smallIcon?.resId == NotificationBrand.mark(original) }
            assertEquals(target, AppIconRepository.current(context))
            assertEquals(first.contentIntent, current()?.contentIntent)
            assertFalse(updated.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            assertEquals(row, store.dao.active(store.ownerKey))
        } finally {
            FocusLiveUpdate.show(context, null)
            store.database.openHelper.writableDatabase.execSQL("DELETE FROM focus_sessions WHERE ownerKey=? AND id=?",
                arrayOf(row.ownerKey, row.id))
            AppIconRepository.apply(context, original)
            NotificationBrand.select(context, previous.variant.takeUnless { previous.followsLauncher })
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
