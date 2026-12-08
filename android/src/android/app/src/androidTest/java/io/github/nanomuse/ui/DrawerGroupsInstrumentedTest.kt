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
