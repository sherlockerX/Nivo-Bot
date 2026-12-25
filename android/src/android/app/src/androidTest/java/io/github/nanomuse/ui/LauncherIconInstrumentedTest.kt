package io.github.nanomuse.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import com.openminis.app.data.repository.AppIconRepository
import com.openminis.app.data.repository.AppIconRepository.Variant
import com.openminis.app.service.SessionActivityTracker
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.ui.muse.NivoIconPicker
import io.github.nanomuse.ui.muse.NotificationIconSection
import io.github.nanomuse.status.NotificationBrand
import io.github.nanomuse.status.TaskTimerLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在隔离安装包中核对系统实际解析的桌面图标和设置页，结束后还原原选项。 */
@RunWith(AndroidJUnit4::class)
class LauncherIconInstrumentedTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    // Activity启动时可能会切换应用语言，取当前页面的资源，避免测试上下文还停在上一个语言。
    private fun UiCardFixture.label(resource: Int): String {
        lateinit var text: String
        scenario.onActivity { text = it.getString(resource) }
        return text
    }

    /** 在系统通知栏实测主动预览，不能携带聊天跳转或停止真实任务的按钮。 */
    @Test
    fun should_expirePreviewWithoutTouchingTasks_when_tryingAStyle() {
        check(app.packageName.endsWith(".uitest"))
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(manager.areNotificationsEnabled())
        fun preview() = manager.activeNotifications.singleOrNull { it.tag == "nivo:task-preview" }?.notification
        fun awaitState(description: String, matches: () -> Boolean) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 16_000L
            while (!matches()) {
                assertTrue(description, android.os.SystemClock.elapsedRealtime() < deadline)
                android.os.SystemClock.sleep(100)
            }
        }
        val initialRuns = SessionActivityTracker.conversationRuns.runs.value
        UiCardFixture().use { ui ->
            ui.show { NotificationIconSection() }
            val button = ui.label(R.string.nm_notification_preview)
            ui.waitFor(button)
            assertEquals(null, preview())
            ui.clickText(button)
            awaitState("没有收到计时预览") { preview() != null }
            val sample = checkNotNull(preview())
            assertEquals("agent_status", sample.channelId)
            assertTrue(sample.actions.isNullOrEmpty())
            assertEquals(null, sample.contentIntent)
            assertEquals(0, sample.flags and android.app.Notification.FLAG_ONGOING_EVENT)
            assertTrue(sample.timeoutAfter in 1L..20_000L)
            assertEquals(NotificationBrand.mark(NotificationBrand.current(app)), sample.smallIcon.resId)
            val previewLabel = ui.label(NotificationBrand.current(app).labelRes)
            val fields = listOf(android.app.Notification.EXTRA_TITLE, android.app.Notification.EXTRA_TEXT)
            assertTrue(fields.any { sample.extras.getCharSequence(it)?.contains(previewLabel) == true })
            val done = ui.label(R.string.nm_tool_done)
            awaitState("预览没有切换到完成状态") {
                val extras = preview()?.extras
                extras?.getCharSequence(android.app.Notification.EXTRA_TITLE) == done ||
                    extras?.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.startsWith(done) == true
            }
            awaitState("预览未自动撤下") { preview() == null }
            ui.waitFor(button)
            ui.clickText(button)
            awaitState("重新预览失败") { preview() != null }
            ui.clickText(ui.label(R.string.nm_notification_preview_end))
            awaitState("取消后预览仍在显示") { preview() == null }
            ui.waitFor(button)
            ui.clickText(button)
            awaitState("第三次预览失败") { preview() != null }
            val posted = manager.activeNotifications.single { it.tag == "nivo:task-preview" }
            manager.cancel(posted.tag, posted.id)
            ui.waitFor(button)
            assertEquals("主动清除的预览不应再次出现", null, preview())
            assertEquals(initialRuns, SessionActivityTracker.conversationRuns.runs.value)
        }
    }

    /** 与前台任务并存时，预览需保留完整款式名，退出页面只能撤下预览。 */
    @Test
    fun should_preserveRealTask_when_leavingActivePreview() {
        check(app.packageName.endsWith(".uitest"))
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        org.junit.Assume.assumeTrue(manager.areNotificationsEnabled())
        val original = NotificationBrand.choice(app)
        val task = "notice-coexistence"
        fun running() = manager.activeNotifications.singleOrNull { it.id == 9001 && it.tag == null }?.notification
        fun sample() = manager.activeNotifications.singleOrNull { it.tag == "nivo:task-preview" }?.notification
        fun awaitNotifications(predicate: () -> Boolean) {
            val end = android.os.SystemClock.elapsedRealtime() + 8_000L
            while (!predicate() && android.os.SystemClock.elapsedRealtime() < end) android.os.SystemClock.sleep(80L)
            assertTrue("通知未按预期更新", predicate())
        }
        try {
            UiCardFixture().use { ui ->
                ui.show { NotificationIconSection() }
                ui.clickText(ui.label(Variant.Gold.labelRes))
                SessionActivityTracker.setPresent(task)
                SessionActivityTracker.setActive(task, brief = "整理项目笔记")
                awaitNotifications { !running()?.actions.isNullOrEmpty() }
                val before = checkNotNull(running())
                val records = SessionActivityTracker.conversationRuns.runs.value
                ui.clickText(ui.label(R.string.nm_notification_preview))
                awaitNotifications { sample() != null }
                val extras = checkNotNull(sample()).extras
                val label = ui.label(Variant.Gold.labelRes)
                val fields = listOf(android.app.Notification.EXTRA_TITLE, android.app.Notification.EXTRA_TEXT)
                assertTrue(fields.any { extras.getCharSequence(it)?.contains(label) == true })
                assertEquals(records, SessionActivityTracker.conversationRuns.runs.value)
                ui.show { NivoIconPicker() }
                awaitNotifications { sample() == null }
                val after = checkNotNull(running())
                assertEquals(before.contentIntent, after.contentIntent)
                assertEquals(before.actions.single().actionIntent, after.actions.single().actionIntent)
                assertEquals(records, SessionActivityTracker.conversationRuns.runs.value)
            }
        } finally {
            SessionActivityTracker.setInactive(task, isCancelled = true)
            SessionActivityTracker.setAbsent(task)
            NotificationBrand.select(app, original.variant.takeUnless { original.followsLauncher })
        }
    }

    /** 固定与桌面相同的款式后再换桌面，重开设置仍应看到固定款，切回跟随才同步。 */
    @Test
    fun should_keepNotificationChoice_when_launcherChanges() {
        check(app.packageName.endsWith(".uitest"))
        val launcher = AppIconRepository.current(app)
        val previous = NotificationBrand.choice(app)
        try {
            NotificationBrand.select(app, null)
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.RIGHT)
            UiCardFixture().use { ui ->
                ui.show { NotificationIconSection() }
                ui.waitFor(ui.label(R.string.nm_notification_follow_launcher))
                ui.clickText(ui.label(R.string.nm_notification_system_timer))
                assertEquals(TaskTimerLayout.SYSTEM, NotificationBrand.read(app).layout)
                ui.clickText(ui.label(launcher.labelRes))
                assertFalse(NotificationBrand.read(app).followsLauncher)
                for (variant in Variant.entries) {
                    val label = ui.label(variant.labelRes)
                    ui.clickText(label)
                    assertEquals(true, ui.node(label).selected)
                    assertEquals(variant, NotificationBrand.current(app))
                    assertEquals(launcher, AppIconRepository.current(app))
                }
                assertEquals(TaskTimerLayout.SYSTEM, NotificationBrand.read(app).layout)
                ui.clickText(ui.label(R.string.nm_notification_system_timer))
                assertEquals(TaskTimerLayout.RIGHT, NotificationBrand.read(app).layout)
                ui.shot("notification-picker")
            }
            AppIconRepository.apply(app, Variant.Gold)
            assertEquals(Variant.Sunset, NotificationBrand.read(app).variant)
            assertEquals(Variant.Sunset, NotificationBrand.current(app))
            UiCardFixture().use { ui ->
                ui.show(dark = true, fontScale = 1.5f) { NotificationIconSection() }
                val follow = ui.label(R.string.nm_notification_follow_launcher)
                ui.waitFor(follow)
                assertEquals(true, ui.node(ui.label(Variant.Sunset.labelRes)).selected)
                ui.clickText(follow)
                assertTrue(NotificationBrand.read(app).followsLauncher)
                assertEquals(true, ui.node(ui.label(Variant.Gold.labelRes)).selected)
                val hint = ui.label(R.string.nm_notification_system_timer_hint)
                assertFalse("大字号下计时说明被截断", checkNotNull(ui.node(hint).layout).hasVisualOverflow)
                ui.shot("notification-picker-dark")
            }
        } finally {
            AppIconRepository.apply(app, launcher)
            NotificationBrand.select(app, previous.variant.takeUnless { previous.followsLauncher })
            NotificationBrand.setTimerLayout(app, previous.layout)
        }
    }

    /** 自动模式跟随实时更新；明确选择右侧布局后，实时更新不能抢回计时位置。 */
    @Test
    fun should_restoreTimerPreview_when_liveUpdatesChange() {
        check(app.packageName.endsWith(".uitest"))
        val settings = (app.applicationContext as com.openminis.app.MinisApp).backgroundSettingsRepository
        val wasLive = settings.dynamicIslandEnabled.value
        val previous = NotificationBrand.choice(app)
        val canPromote = com.openminis.app.service.DynamicIslandSupport.isDynamicIslandCapable(app)
        try {
            settings.setDynamicIslandEnabled(false)
            NotificationBrand.setTimerLayout(app, TaskTimerLayout.AUTOMATIC)
            UiCardFixture().use { ui ->
                ui.show { NotificationIconSection() }
                val title = ui.label(R.string.app_name)
                ui.waitFor(title)
                val clock = "01:24"
                val mark = ui.label(previous.variant.labelRes)
                fun showsNativeTimer(): Boolean {
                    val icon = ui.onUi { nodes ->
                        nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(mark) == true }
                            .boundsInWindow
                    }
                    val time = ui.node(clock).bounds
                    val heading = ui.node(title).bounds
                    assertTrue("图标不应放在计时右边", icon.right <= heading.left && heading.right <= time.left)
                    return time.center.y < icon.center.y - 2f
                }
                assertFalse(showsNativeTimer())
                settings.setDynamicIslandEnabled(true)
                ui.settle()
                assertEquals(canPromote, showsNativeTimer())
                assertEquals(TaskTimerLayout.AUTOMATIC, NotificationBrand.read(app).layout)
                NotificationBrand.setTimerLayout(app, TaskTimerLayout.RIGHT)
                ui.settle()
                assertFalse(showsNativeTimer())
                assertEquals(TaskTimerLayout.RIGHT, NotificationBrand.read(app).layout)
                settings.setDynamicIslandEnabled(false)
                ui.settle()
                assertFalse(showsNativeTimer())
                ui.clickText(ui.label(R.string.nm_notification_system_timer))
                assertTrue(showsNativeTimer())
                assertEquals(TaskTimerLayout.SYSTEM, NotificationBrand.read(app).layout)
            }
        } finally {
            settings.setDynamicIslandEnabled(wasLive)
            NotificationBrand.setTimerLayout(app, previous.layout)
        }
    }

    /** 切换全部款式后，应有且仅有一个桌面入口，长按快捷方式仍指向主页面。 */
    @Test
    fun should_resolveOneLauncher_when_selectingEachIcon() {
        check(app.packageName.endsWith(".uitest"))
        val previous = AppIconRepository.current(app)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
        val active = app.packageManager.queryIntentActivities(launcher, 0).single().activityInfo
        assertEquals("重新打开时应以桌面实际显示的图标为准", active.name, previous.aliasClass)
        try {
            UiCardFixture().use { ui ->
                ui.show { IconSection() }
                ui.waitFor(ui.label(R.string.nm_icon_iris))
                ui.shot("nivo-icons-light")
                for (variant in Variant.entries) {
                    val label = ui.label(variant.labelRes)
                    ui.clickText(label)
                    assertEquals(true, ui.node(label).selected)
                    assertEquals(variant, AppIconRepository.current(app))
                    val found = app.packageManager.queryIntentActivities(launcher, PackageManager.GET_META_DATA)
                    val info = found.single().activityInfo
                    assertEquals(variant.aliasClass, info.name)
                    assertEquals("com.openminis.app.MainActivity", info.targetActivity)
                    assertEquals(variant.launcherRes, info.icon)
                    assertEquals(app.applicationInfo.icon, info.applicationInfo.icon)
                    assertEquals(R.xml.shortcuts, info.metaData.getInt("android.app.shortcuts"))
                }
            }
            UiCardFixture().use { ui ->
                ui.show { NivoIconPicker() }
                val lastChoice = ui.label(Variant.Sunset.labelRes)
                ui.waitFor(lastChoice)
                assertEquals(true, ui.node(lastChoice).selected)
            }
        } finally {
            AppIconRepository.apply(app, previous)
        }
        assertEquals(previous.aliasClass, app.packageManager.queryIntentActivities(launcher, 0).single().activityInfo.name)
    }

    /** 验证深浅模式均可显示自适应图标、单色层和通知蒙版。 */
    @Test
    fun should_loadAllLayers_when_changingNightMode() {
        for (mode in listOf(Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO)) {
            val config = Configuration(app.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            val themed = app.createConfigurationContext(config)
            if (InstrumentationRegistry.getArguments().getString("expectedIcon") == "gold") {
                assertEquals(R.mipmap.ic_launcher_gold, themed.applicationInfo.icon)
            }
            assertTrue(themed.applicationInfo.icon == R.mipmap.nm_nivo_application ||
                Variant.entries.any { it.launcherRes == themed.applicationInfo.icon })
            val applicationIcon = themed.getDrawable(themed.applicationInfo.icon) as AdaptiveIconDrawable
            assertNotNull(applicationIcon.foreground)
            assertNotNull(applicationIcon.background)
            assertNotNull(themed.getDrawable(R.drawable.ic_stat_nanomuse))
            for (variant in Variant.entries) {
                val icon = themed.getDrawable(variant.launcherRes) as AdaptiveIconDrawable
                assertNotNull(icon.foreground)
                assertNotNull(icon.background)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) assertNotNull(icon.monochrome)
            }
        }
    }

    /** 窄屏大字号下五个选项仍能完整展示，且点击范围互不重叠。 */
    @Test
    fun should_keepAllOptionsReachable_when_usingLargeText() {
        UiCardFixture().use { ui ->
            ui.show(dark = true, fontScale = 1.5f) { IconSection() }
            ui.waitFor(ui.label(R.string.nm_icon_iris))
            ui.shot("nivo-icons-dark")
            val options = Variant.entries.map { ui.node(ui.label(it.labelRes)) }
            assertEquals(5, options.size)
            assertEquals(1, options.count { it.selected == true })
            options.forEachIndexed { index, option ->
                val layout = checkNotNull(option.layout)
                assertFalse(
                    "${layout.layoutInput.text} 尺寸=${layout.size} 行数=${layout.lineCount} " +
                        "宽度溢出=${layout.didOverflowWidth} 高度溢出=${layout.didOverflowHeight}",
                    layout.hasVisualOverflow,
                )
                assertTrue(option.touchBounds.width >= 48 * ui.density - 1)
                assertTrue(option.touchBounds.height >= 48 * ui.density - 1)
                assertFalse(options.take(index).any { it.touchBounds.overlaps(option.touchBounds) })
            }
        }
    }

    @Composable
    private fun IconSection() {
        SettingsSection(
            header = stringResource(R.string.appearance_section_app_icon),
            footer = stringResource(R.string.appearance_app_icon_footer),
        ) { NivoIconPicker() }
    }
}
