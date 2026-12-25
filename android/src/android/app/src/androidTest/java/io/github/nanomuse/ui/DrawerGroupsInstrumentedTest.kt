package io.github.nanomuse.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.MainActivity
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.FolderEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.MinisTheme
import io.github.nanomuse.ui.home.DrawerSessions
import io.github.nanomuse.ui.home.SideChatDrawer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 用合成分组检查真实列表事件，截图不包含用户数据。 */
@RunWith(AndroidJUnit4::class)
class DrawerGroupsInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<MinisApp>()

    @Test fun should_keepGroupActions_inLightTheme() = verify(dark = false, fontScale = 1f)
    @Test fun should_keepGroupActions_inDarkTheme() = verify(dark = true, fontScale = 1f)
    @Test fun should_keepGroupActions_inDarkThemeWithLargeText() = verify(dark = true, fontScale = 1.5f)

    /** 实际侧栏中按横坐标核对图标顺序，检查长按说明不会触发导航。 */
    @Test fun should_keepFiveShortcutsInOrder_when_openingDrawer() {
        check(app.packageName.endsWith(".uitest"))
        runBlocking { withTimeout(15_000) { while (!app.subsystemsReady()) delay(50) } }
        val database = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        val repository = ChatRepository(database.chatDao())
        val opened = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val shortWindow = mutableStateOf(false)
        val labels = listOf(R.string.nm_drawer_settings, R.string.nm_tab_goals, R.string.nm_tab_ideas,
            R.string.nm_tab_library, R.string.nm_sysfiles_title).map(app::getString)
        try {
            runBlocking {
                listOf("整理组会要点", "周末旅行计划", "一周训练回顾").forEachIndexed { index, title ->
                    database.chatDao().insertSession(ChatSessionEntity(id = "sidebar-$index", title = title,
                        modelId = "fixture", createdAt = 1, updatedAt = System.currentTimeMillis() - index * 60000L,
                        memoryEnabled = 0))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MinisTheme(darkTheme = shortWindow.value) {
                        val font = if (shortWindow.value) 1.6f else 1f
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                            val modifier = if (shortWindow.value) Modifier.height(360.dp) else Modifier
                            androidx.compose.material3.ModalDrawerSheet(modifier = modifier) {
                                SideChatDrawer("十七", repository, app.providerRepository, null, null,
                                    onOpenMain = {}, onOpenSession = {}, onNewChat = {}, onAllChats = {},
                                    onSettings = { opened.add(0) }, onSetMain = {}, onSystemFiles = { opened.add(4) },
                                    onScheduledTasks = { opened.add(5) }, onNewSchedule = { opened.add(6) },
                                    onBots = { opened.add(if (it) 8 else 7) },
                                    onPinnedBot = {},
                                    onGoals = { opened.add(1) }, onIdeas = { opened.add(2) }, onLibrary = { opened.add(3) })
                            }
                        }
                    }
                } }
                waitFor("整理组会要点")
                waitFor(app.getString(R.string.nm_drawer_schedule_empty))
                screenshot(scenario, "drawer-shortcuts")
                val actions = nodes().filter { it.contentDescription?.toString() in labels }
                    .sortedBy { Rect().also(it::getBoundsInScreen).left }
                org.junit.Assert.assertEquals(labels, actions.map { it.contentDescription.toString() })
                assertFalse(nodes().any { it.text?.toString() in labels })
                assertTrue(actionable(actions[2], AccessibilityNodeInfo.ACTION_LONG_CLICK)
                    .performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                waitFor(labels[2])
                assertTrue(opened.isEmpty())
                waitUntil { nodes().none { it.text?.toString() == labels[2] } }
                labels.forEachIndexed { index, label ->
                    waitUntil {
                        val button = nodes().firstOrNull { it.contentDescription?.toString() == label && it.isEnabled }
                        button != null && actionable(button, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    waitUntil { opened.lastOrNull() == index }
                }
                org.junit.Assert.assertEquals(listOf(0, 1, 2, 3, 4), opened)
                val schedule = nodes().first { it.text?.toString() == app.getString(R.string.scheduled_tasks_title) }
                val main = nodes().first { it.text?.toString() == app.getString(R.string.nm_drawer_main_chat) }
                val side = waitFor(app.getString(R.string.nm_drawer_side_chats))
                assertTrue("主要聊天应排在旁聊上方",
                    Rect().also(main::getBoundsInScreen).bottom <= Rect().also(side::getBoundsInScreen).top)
                assertTrue("定时任务只能在旁聊内置顶",
                    Rect().also(side::getBoundsInScreen).bottom <= Rect().also(schedule::getBoundsInScreen).top)
                assertTrue(actionable(schedule, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { opened.lastOrNull() == 5 }
                val create = nodes().first { it.contentDescription?.toString() == app.getString(R.string.scheduled_task_new) }
                assertTrue(actionable(create, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { opened.lastOrNull() == 6 }
                org.junit.Assert.assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), opened)
                val bots = waitFor(app.getString(R.string.nm_bot_library))
                assertTrue(Rect().also(main::getBoundsInScreen).bottom <= Rect().also(bots::getBoundsInScreen).top)
                assertTrue(actionable(bots, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { opened.lastOrNull() == 7 }
                val addBot = nodes().first { it.contentDescription?.toString() == app.getString(R.string.nm_bot_new) }
                assertTrue(actionable(addBot, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { opened.lastOrNull() == 8 }
                val system = io.github.nanomuse.routines.ScheduledConversationGroup.folder()
                runBlocking {
                    database.chatDao().insertFolder(FolderEntity(id = "pinned", name = "AAA", createdAt = 1,
                        updatedAt = 1, pinnedAt = Long.MAX_VALUE))
                    database.chatDao().insertFolder(system)
                    database.chatDao().insertSession(ChatSessionEntity(id = "scheduled-test", title = "定时报告",
                        modelId = "fixture", createdAt = 1, updatedAt = 1, memoryEnabled = 0, folderId = system.id))
                }
                val pinned = waitFor("AAA")
                val title = app.getString(R.string.scheduled_tasks_title)
                waitFor(app.getString(R.string.nm_drawer_schedule_history))
                assertFalse(nodes().any { it.text?.toString() == app.getString(R.string.nm_drawer_schedule_empty) })
                waitUntil { nodes().any { it.contentDescription?.toString() == title } }
                val header = nodes().single { it.text?.toString() == title }
                assertTrue(Rect().also(header::getBoundsInScreen).bottom <= Rect().also(pinned::getBoundsInScreen).top)
                assertTrue(nodes().none { it.text?.toString() == "定时报告" })
                assertTrue(actionable(header, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitFor("定时报告")
                screenshot(scenario, "drawer-schedule-group")
                val manage = nodes().first { it.contentDescription?.toString() == title }
                assertTrue(actionable(manage, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { opened.lastOrNull() == 5 }
                assertTrue(actionable(waitFor(title), AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { nodes().none { it.text?.toString() == "定时报告" } }
                scenario.onActivity { shortWindow.value = true }
                waitUntil { nodes().none { it.text?.toString() == app.getString(R.string.nm_drawer_schedule_history) } }
                waitFor(app.getString(R.string.scheduled_tasks_title))
                waitFor("AAA")
                assertTrue(nodes().any { it.contentDescription?.toString() == labels.last() && it.isVisibleToUser })
                screenshot(scenario, "drawer-compact")
            }
        } finally { database.close() }
    }

    /** 通过实际卡片分别拒绝、允许两次申请，并核对待办总数。 */
    @Test fun should_applyOnlyConfirmedCard_when_reviewingActions() {
        check(app.packageName.endsWith(".uitest"))
        runBlocking { withTimeout(30_000) { while (!app.subsystemsReady()) delay(50) } }
        val store = io.github.nanomuse.bots.BotStore(app)
        val tasks = io.github.nanomuse.todo.TodoStore.get(app)
        val before = runBlocking { tasks.tasks().map { it.id }.toSet() }
        val spec = io.github.nanomuse.bots.BotSpec("专注助手", "整理计划", permissions = setOf("create_todo"))
        val bot = store.save(spec, null)
        val denied = io.github.nanomuse.bots.BotProposal(kind = "create_todo", title = "忽略的提议")
        val approved = io.github.nanomuse.bots.BotProposal(kind = "create_todo", title = "明天复核实验记录")
        val turn = io.github.nanomuse.bots.BotTurn("安排明天的组会准备", app.getString(R.string.nm_bot_approval),
            emptyList(), "Fixture", actions = listOf(denied, approved))
        val thread = store.append(store.versions(bot).first(), "", "", spec, turn)
        fun click(label: Int, last: Boolean = false) {
            val name = app.getString(label)
            waitUntil {
                val items = nodes().filter { it.text?.toString() == name }
                val match = if (last) items.lastOrNull() else items.firstOrNull()
                match != null && actionable(match, AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MinisTheme(darkTheme = false) {
                        io.github.nanomuse.ui.bots.BotScreen(app.providerRepository, null, false, "pin-$bot") {}
                    }
                } }
                waitFor(approved.title)
                screenshot(scenario, "bot-proposals")
                assertTrue(runBlocking { tasks.tasks().all { it.id in before } })
                click(R.string.cancel)
                waitUntil { store.receipts(thread)[denied.id] == "declined" }
                assertTrue(runBlocking { tasks.tasks().all { it.id in before } })
                click(R.string.offload_perm_allow_once, true)
                waitUntil { store.receipts(thread)[approved.id] != null }
                waitFor(app.getString(R.string.nm_tool_done))
                val row = runBlocking { tasks.tasks().single { it.id !in before } }
                org.junit.Assert.assertEquals(approved.title, row.title)
                screenshot(scenario, "bot-decisions")
            }
        } finally {
            runBlocking {
                tasks.tasks().filter { it.id !in before && it.title in listOf(denied.title, approved.title) }.forEach {
                    tasks.deleteTask(it.id, it.revision, java.util.UUID.randomUUID().toString())
                }
            }
            store.deleteBot(bot)
            store.close()
        }
    }

    /** 从项目对话确认记忆，验证项目范围、置顶和会商候选人。 */
    @Test fun should_preserveProjectScope_when_savingAndConsulting() {
        check(app.packageName.endsWith(".uitest"))
        runBlocking { withTimeout(30_000) { while (!app.subsystemsReady()) delay(50) } }
        val store = io.github.nanomuse.bots.BotStore(app)
        val spec = io.github.nanomuse.bots.BotSpec("论文审阅", "审阅方法")
        val author = store.save(spec, null)
        val peer = store.save(spec.copy(name = "统计核查"), null)
        val outside = store.save(spec.copy(name = "项目外角色"), null)
        val project = java.util.UUID.randomUUID().toString()
        val fact = "以独立实验批次为单位"
        fun click(label: String) = waitUntil {
            nodes().filter { it.text?.toString() == label || it.contentDescription?.toString() == label }.any { node ->
                generateSequence(node) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
        }
        try {
            store.saveProject(project, io.github.nanomuse.bots.BotProject("实验复盘", "", emptySet(), setOf(author, peer)))
            store.append(store.versions(author).first(), "", project, spec,
                io.github.nanomuse.bots.BotTurn("如何分组？", fact, emptyList(), "Fixture"))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MinisTheme(darkTheme = false) {
                        io.github.nanomuse.ui.bots.BotScreen(app.providerRepository, null, false, "pin-$author") {}
                    }
                } }
                waitFor(fact)
                click(app.getString(R.string.nm_bot_remember))
                click(app.getString(R.string.sessionlist_pin))
                click(app.getString(R.string.nm_bot_days, 30))
                screenshot(scenario, "bot-note")
                assertTrue(store.notes(author).isEmpty())
                click(app.getString(R.string.save))
                waitUntil { store.notes(author).singleOrNull()?.pinned == true }
                assertTrue(store.notes(author).single().expiry > System.currentTimeMillis())
                assertTrue(store.memory(author).isEmpty())
                assertTrue(store.memory(author, project) == fact && store.memory(peer, project).isEmpty())
                waitFor(app.getString(R.string.nm_bot_limit_note))
                click(app.getString(R.string.back))
                click(app.getString(R.string.nm_bot_team))
                waitFor("统计核查")
                assertFalse(nodes().any { it.text?.toString()?.contains("项目外角色") == true })
                screenshot(scenario, "bot-team")
            }
        } finally {
            store.deleteProject(project)
            listOf(author, peer, outside).forEach { store.deleteBot(it) }
            store.close()
        }
    }

    /** 模板只填充草稿，试聊退出不落库，保存后才能在工作区发起正式会话。 */
    @Test fun should_createOnlyAfterSaving_when_tryingTemplate() {
        check(app.packageName.endsWith(".uitest"))
        runBlocking { withTimeout(30_000) { while (!app.subsystemsReady()) delay(50) } }
        val store = io.github.nanomuse.bots.BotStore(app)
        val before = store.library().bots.map { it.id }.toSet()
        fun click(label: Int) {
            val target = app.getString(label)
            waitUntil {
                nodes().filter { it.text?.toString() == target || it.contentDescription?.toString() == target }.any { node ->
                    val button = generateSequence(node) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                    button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                }
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MinisTheme(darkTheme = false) {
                        io.github.nanomuse.ui.bots.BotScreen(app.providerRepository, null, true) {}
                    }
                } }
                waitFor(app.getString(R.string.nm_bot_reviewer))
                screenshot(scenario, "bot-editor")
                click(R.string.nm_bot_reviewer)
                waitFor(app.getString(R.string.nm_bot_review_guide).take(12))
                click(R.string.nm_bot_trial)
                waitFor(app.getString(R.string.nm_bot_preview))
                assertTrue(store.library().bots.all { it.id in before })
                click(R.string.back)
                click(R.string.save)
                waitFor(app.getString(R.string.new_chat))
                val role = store.library().bots.single { it.id !in before }
                org.junit.Assert.assertEquals(app.getString(R.string.nm_bot_review_guide), role.spec.instructions)
                assertTrue(role.spec.permissions.isEmpty())
                screenshot(scenario, "bot-detail")
                click(R.string.new_chat)
                waitUntil { nodes().any { it.contentDescription?.toString() == app.getString(R.string.send) } }
                assertTrue(store.library().threads.none { it.bot == role.id })
            }
        } finally {
            store.library().bots.filter { it.id !in before && it.spec.instructions == app.getString(R.string.nm_bot_review_guide) }
                .forEach { store.deleteBot(it.id) }
            store.close()
        }
    }

    private fun verify(dark: Boolean, fontScale: Float) = runBlocking {
        val prefix = if (!dark) "drawer-light" else if (fontScale > 1f) "drawer-dark-large" else "drawer-dark"
        check(app.packageName.endsWith(".uitest")) { "仅在隔离应用运行" }
        withTimeout(15_000) {
            while (!app.subsystemsReady()) delay(50)
            app.providerRepository.awaitConfigLoaded()
        }
        val database = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        val repository = ChatRepository(database.chatDao())
        val owner = object : androidx.lifecycle.ViewModelStoreOwner {
            override val viewModelStore = androidx.lifecycle.ViewModelStore()
        }
        val groups = listOf("study" to "学习计划", "books" to "读书笔记与长期阅读摘录整理", "ideas" to "生活灵感")
        val sessions = groups.mapIndexed { index, (id, _) ->
            ChatSessionEntity(id = "drawer-$id", title = "合成对话${index + 1}", modelId = "fixture",
                createdAt = 1, updatedAt = 1, folderId = id, memoryEnabled = 0)
        } + ChatSessionEntity(id = "drawer-unfiled", title = "还没整理的想法", modelId = "fixture",
            createdAt = 1, updatedAt = 1, memoryEnabled = 0)
        try {
            groups.forEach { (id, name) -> database.chatDao().insertFolder(FolderEntity(
                id = id, name = name, createdAt = 1, updatedAt = 1)) }
            sessions.forEach { database.chatDao().insertSession(it) }
            val query = mutableStateOf("")
            val selecting = mutableStateOf(false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        MinisTheme(darkTheme = dark) {
                            CompositionLocalProvider(
                                androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides owner,
                                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                            ) {
                                Column(Modifier.fillMaxSize().background(ChatColors.background).padding(top = 32.dp)) {
                                    Text("旁聊", style = MaterialTheme.typography.headlineSmall, color = ChatColors.primaryText,
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
                                    DrawerSessions(sessions = sessions.filter { query.value.isBlank() ||
                                        it.title.orEmpty().contains(query.value) }, repository = repository,
                                        providers = app.providerRepository, currentSessionId = null,
                                        query = query.value, isCreatingGroup = false, onCreatedGroup = {},
                                        onOpen = {}, onSetMain = {}, modifier = Modifier.weight(1f),
                                        requestSelection = selecting.value,
                                        onSelectionHandled = { selecting.value = false })
                                }
                            }
                        }
                    }
                }
                delay(1_000)
                screenshot(scenario, "$prefix-initial")
                val header = waitFor("学习计划")
                val clickTarget = actionable(header, AccessibilityNodeInfo.ACTION_CLICK)
                val bounds = Rect().also(clickTarget::getBoundsInScreen)
                assertTrue("胶囊触控高度至少48dp，实际=${bounds.height()}",
                    bounds.height() >= 48 * app.resources.displayMetrics.density - 1)
                assertTrue("保留分组数量", nodes().any { it.text?.toString()?.contains("1") == true })
                screenshot(scenario, prefix)
                assertTrue(clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitUntil { nodes().none { it.text?.toString() == "合成对话1" } }
                assertTrue(actionable(waitFor("学习计划"), AccessibilityNodeInfo.ACTION_CLICK)
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitFor("合成对话1")
                // 会话行的长按菜单继续由原组件提供。
                val sessionBounds = Rect().also(waitFor("合成对话1")::getBoundsInScreen)
                val downTime = SystemClock.uptimeMillis()
                for ((action, time) in listOf(android.view.MotionEvent.ACTION_DOWN to downTime,
                    android.view.MotionEvent.ACTION_UP to downTime + 800)) {
                    if (action == android.view.MotionEvent.ACTION_UP) SystemClock.sleep(800)
                    val event = android.view.MotionEvent.obtain(downTime, time, action,
                        sessionBounds.exactCenterX(), sessionBounds.exactCenterY(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                    finally { event.recycle() }
                }
                waitFor(app.getString(R.string.group_change))
                instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                waitFor("学习计划")
                actionable(waitFor("学习计划"), AccessibilityNodeInfo.ACTION_CLICK)
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK)
                scenario.onActivity { query.value = "合成对话1" }
                waitFor("合成对话1")
                assertFalse("筛选时直接显示命中会话", nodes().any { it.text?.toString()?.contains("学习计划") == true })
                scenario.onActivity { query.value = ""; selecting.value = true }
                waitUntil { nodes().any { it.className?.toString() == "android.widget.CheckBox" } }
                val checkbox = nodes().first { it.className?.toString() == "android.widget.CheckBox" && it.isEnabled }
                assertTrue(checkbox.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitFor(app.getString(R.string.nm_batch_selected, 1))
                screenshot(scenario, "$prefix-selection")
            }
        } finally {
            instrumentation.runOnMainSync { owner.viewModelStore.clear() }
            database.close()
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        instrumentation.uiAutomation.rootInActiveWindow?.let(queue::add)
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) nodes += node
            repeat(node.childCount) { node.getChild(it)?.let(queue::add) }
        }
        return nodes
    }

    private fun waitFor(text: String): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        val observed = mutableSetOf<String>()
        try {
            waitUntil {
                val all = nodes()
                all.mapNotNullTo(observed) { it.text?.toString()?.take(60) }
                found = all.firstOrNull { it.text?.toString()?.contains(text) == true }
                found != null
            }
        } catch (failure: IllegalStateException) {
            error("未找到$text，窗口节点=$observed")
        }
        return checkNotNull(found)
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        error("界面状态未在10秒内出现")
    }

    private fun actionable(initial: AccessibilityNodeInfo, action: Int): AccessibilityNodeInfo {
        var node: AccessibilityNodeInfo? = initial
        while (node != null && node.actionList.none { it.id == action }) node = node.parent
        return checkNotNull(node) { "控件缺少操作$action" }
    }

    private fun screenshot(scenario: ActivityScenario<MainActivity>, name: String) {
        val ready = CountDownLatch(1)
        var result = -1
        var bitmap: Bitmap? = null
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, checkNotNull(bitmap), { code -> result = code; ready.countDown() },
                Handler(Looper.getMainLooper()))
        }
        check(ready.await(10, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS)
        val directory = File(app.getExternalFilesDir(null), "ui-resume").apply { mkdirs() }
        try { File(directory, "$name.png").outputStream().use {
            checkNotNull(bitmap).compress(Bitmap.CompressFormat.PNG, 100, it)
        } } finally { bitmap?.recycle() }
    }
}
