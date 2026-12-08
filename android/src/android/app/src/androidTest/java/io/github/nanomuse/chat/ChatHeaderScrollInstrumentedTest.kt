package io.github.nanomuse.chat

import android.content.pm.ActivityInfo
import android.view.Choreographer
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.chat.ChatScreen
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.chat.ChatViewModelStore
import com.openminis.app.ui.settings.getAppearancePrefs
import com.openminis.app.ui.theme.MinisTheme
import io.github.nanomuse.ui.avatar.AvatarSize
import io.github.nanomuse.ui.chat.NmHomeChrome
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 真实聊天页、内存数据库、固定头像与竖屏；不调用模型或访问正式聊天。 */
@RunWith(AndroidJUnit4::class)
class ChatHeaderScrollInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<MinisApp>()
    private val density get() = app.resources.displayMetrics.density
    private lateinit var currentScenario: ActivityScenario<MainActivity>

    @Test fun should_keepScrollRange_when_avatarFoldsAtNormalAndLargeFonts() = runBlocking {
        for (fontScale in listOf(1f, 2f)) withChat(fontScale, turns = 12) { vm, _ ->
            val state = vm.listState
            val padding = state.layoutInfo.afterContentPadding
            shot("chat-expanded-${fontScale}")
            val expandedNameTop = headerNameTop()
            assertTrue("名字应位于大头像下方", expandedNameTop > 76 * density)
            withContext(Dispatchers.Main) { state.scrollBy(72f * density) }
            val foldedFrames = samples(vm)
            assertTrue("必须越过32dp折叠阈值且仍有更旧消息",
                (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 32 * density) && state.canScrollForward)
            shot("chat-folded-${fontScale}")
            assertTrue("名字必须随头像收起而上移", headerNameTop() < expandedNameTop - 24 * density)
            assertPadding(padding, foldedFrames)
            withContext(Dispatchers.Main) { state.scrollBy(100_000f) }
            val oldestFrames = samples(vm)
            assertPadding(padding, oldestFrames)
            assertFalse("必须能到最早消息", state.canScrollForward)
            assertEquals("历史边界不能自行抖动", 1, oldestFrames.takeLast(12).map { it.anchor }.distinct().size)
            val consumed = withContext(Dispatchers.Main) { state.scrollBy(-60f * density) }
            assertTrue("到顶后仍能反向滚动", consumed < -50 * density)
            assertPadding(padding, samples(vm))
            withContext(Dispatchers.Main) { state.scrollToItem(0) }
            assertPadding(padding, samples(vm))
            assertEquals(0, state.firstVisibleItemIndex)
            assertEquals(0, state.firstVisibleItemScrollOffset)
            assertEquals("回到底部后名字回到头像下方", expandedNameTop, headerNameTop())
        }
    }

    @Test fun should_keepJustOverflowingChatScrollable_when_avatarFolds() = runBlocking {
        withChat(fontScale = 1f, turns = 1) { vm, viewport ->
            val state = vm.listState
            val info = state.layoutInfo
            assertEquals("临界夹具需先测到全部行", info.totalItemsCount, info.visibleItemsInfo.size)
            val contentHeight = info.visibleItemsInfo.sumOf { it.size } + info.beforeContentPadding +
                info.afterContentPadding + info.mainAxisItemSpacing * (info.totalItemsCount - 1)
            // 用真实行高收窄窗口，使内容仅溢出56dp，小于最大头像收起时的66dp。
            withContext(Dispatchers.Main) { viewport.value = (contentHeight / density - 56f).dp }
            samples(vm)
            assertTrue("临界对话必须实际溢出", state.canScrollForward)
            val padding = state.layoutInfo.afterContentPadding
            val expandedNameTop = headerNameTop()
            repeat(3) {
                val consumed = withContext(Dispatchers.Main) { state.scrollBy(44f * density) }
                assertTrue("必须越过折叠阈值", consumed > 32 * density)
                val folded = samples(vm)
                assertTrue("折叠后不能吸回最新一条", state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 32 * density)
                assertTrue("临界对话必须确实折叠", headerNameTop() < expandedNameTop - 24 * density)
                assertPadding(padding, folded)
                withContext(Dispatchers.Main) { state.scrollBy(100_000f) }
                assertPadding(padding, samples(vm))
                assertFalse(state.canScrollForward)
                withContext(Dispatchers.Main) { state.scrollToItem(0) }
                assertPadding(padding, samples(vm))
                assertEquals(expandedNameTop, headerNameTop())
            }
        }
    }

    @Test fun should_keepScrollingAcrossRotation() = runBlocking {
        withChat(fontScale = 1f, turns = 12) { vm, _ ->
            val portraitPadding = vm.listState.layoutInfo.afterContentPadding
            currentScenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            withTimeout(5_000) {
                while (app.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) delay(50)
            }
            samples(vm)
            val compactPadding = vm.listState.layoutInfo.afterContentPadding
            assertTrue("横屏使用紧凑标题", compactPadding < portraitPadding)
            withContext(Dispatchers.Main) { vm.listState.scrollBy(72f * density) }
            assertPadding(compactPadding, samples(vm))
            assertTrue("横屏仍能阅读历史", vm.listState.canScrollBackward)
            currentScenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            withTimeout(5_000) {
                while (app.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_PORTRAIT) delay(50)
            }
            samples(vm)
            assertPadding(portraitPadding, samples(vm))
            withContext(Dispatchers.Main) { vm.listState.scrollToItem(0) }
            assertPadding(portraitPadding, samples(vm))
            assertEquals(0, vm.listState.firstVisibleItemScrollOffset)
        }
    }

    @Test fun should_keepHiddenAvatarChatScrollable() = runBlocking {
        withChat(fontScale = 1f, turns = 12, avatar = AvatarSize.HIDDEN) { vm, _ ->
            val padding = vm.listState.layoutInfo.afterContentPadding
            assertEquals(AvatarSize.HIDDEN, AvatarSize.current(app))
            withContext(Dispatchers.Main) { vm.listState.scrollBy(72f * density) }
            assertPadding(padding, samples(vm))
            assertTrue(vm.listState.canScrollBackward)
            withContext(Dispatchers.Main) { vm.listState.scrollToItem(0) }
            assertPadding(padding, samples(vm))
            assertEquals(0, vm.listState.firstVisibleItemScrollOffset)
        }
    }

    @Test fun should_keepRealDraggingAvailable_afterKeyboardCloses() = runBlocking {
        withChat(fontScale = 1f, turns = 12) { vm, _ ->
            currentScenario.onActivity { activity ->
                val view = activity.window.decorView
                view.findFocus()?.clearFocus()
            }
            instrumentation.uiAutomation.clearCache()
            val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            instrumentation.uiAutomation.rootInActiveWindow?.let(queue::add)
            var field: android.view.accessibility.AccessibilityNodeInfo? = null
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isEditable) { field = node; break }
                repeat(node.childCount) { node.getChild(it)?.let(queue::add) }
            }
            assertTrue("输入框应可聚焦", checkNotNull(field).performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            withTimeout(5_000) {
                var shown = false
                while (!shown) {
                    currentScenario.onActivity { shown = it.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()) }
                    delay(50)
                }
            }
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            samples(vm)
            val padding = vm.listState.layoutInfo.afterContentPadding
            val x = app.resources.displayMetrics.widthPixels / 2f
            val y = app.resources.displayMetrics.heightPixels * 0.45f
            val down = android.os.SystemClock.uptimeMillis()
            repeat(17) { index ->
                val action = when (index) { 0 -> android.view.MotionEvent.ACTION_DOWN; 16 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }
                val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action,
                    x, y + index * 6 * density, 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                finally { event.recycle() }
                delay(30)
            }
            assertPadding(padding, samples(vm))
            assertTrue("真实拖动应离开最新消息", vm.listState.canScrollBackward)
            withContext(Dispatchers.Main) { vm.listState.scrollToItem(0) }
            assertPadding(padding, samples(vm))
            assertEquals(0, vm.listState.firstVisibleItemScrollOffset)
        }
    }

    private suspend fun withChat(
        fontScale: Float,
        turns: Int,
        avatar: AvatarSize = AvatarSize.EXTRA_LARGE,
        checks: suspend (ChatViewModel, MutableState<Dp?>) -> Unit,
    ) {
        check(app.packageName.endsWith(".uitest")) { "仅在隔离应用运行" }
        withTimeout(30_000) {
            while (!app.subsystemsReady()) delay(50)
            app.providerRepository.awaitConfigLoaded()
        }
        val prefs = getAppearancePrefs(app)
        val previousAvatar = prefs.getString(AvatarSize.KEY, null)
        prefs.edit().putString(AvatarSize.KEY, avatar.id).commit()
        val database = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        val repository = ChatRepository(database.chatDao())
        val id = "header-scroll-${UUID.randomUUID()}"
        val viewport = mutableStateOf<Dp?>(null)
        try {
            database.chatDao().insertSession(ChatSessionEntity(id = id, modelId = "fixture",
                title = "滚动验收", createdAt = 1, updatedAt = 1, memoryEnabled = 0))
            repeat(turns * 2) { index ->
                val text = if (index % 2 == 0) "第${index / 2 + 1}个合成问题" else
                    "这是用于滚动检查的合成回答。\n\n可以连续阅读历史消息，再返回最新一条。"
                database.chatDao().insertMessage(MessageEntity(
                    id = "$id-$index", sessionId = id,
                    role = if (index % 2 == 0) "user" else "assistant",
                    partsJson = JSONArray().put(JSONObject().put("type", "text").put("value", text)).toString(),
                    createdAt = index.toLong() + 1, sortOrder = index,
                ))
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                currentScenario = scenario
                var previousOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                scenario.onActivity { activity ->
                    previousOrientation = activity.requestedOrientation
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                instrumentation.waitForIdleSync()
                try {
                    scenario.onActivity { activity ->
                        assertEquals(android.content.res.Configuration.ORIENTATION_PORTRAIT, activity.resources.configuration.orientation)
                        activity.setContent {
                            MinisTheme(darkTheme = false) {
                                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                                    Box(Modifier.fillMaxWidth().then(viewport.value?.let { Modifier.height(it) } ?: Modifier.fillMaxHeight())) {
                                        ChatScreen(sessionId = id, chatRepository = repository,
                                            providerRepository = app.providerRepository, onBack = {},
                                            nmHome = NmHomeChrome(isMainChat = true, onOpenDrawer = {}))
                                    }
                                }
                            }
                        }
                    }
                    val vm = withContext(Dispatchers.Main) {
                        withTimeout(30_000) {
                            var value = ChatViewModelStore.existingViewModel(id)
                            while (value == null) { delay(50); value = ChatViewModelStore.existingViewModel(id) }
                            value.nmAwaitSessionReady()
                            while (value.listState.layoutInfo.totalItemsCount < turns * 2) delay(50)
                            value
                        }
                    }
                    assertEquals("所有合成消息必须实际载入", turns * 2, vm.messages.value.size)
                    delay(1_600) // 让首次载入的末尾定位与异步正文解析结束。
                    withContext(Dispatchers.Main) { vm.listState.scrollToItem(0) }
                    samples(vm)
                    checks(vm, viewport)
                } finally {
                    scenario.onActivity { activity ->
                        activity.setContent { }
                        activity.requestedOrientation = previousOrientation
                    }
                }
            }
        } finally {
            withContext(Dispatchers.Main) { ChatViewModelStore.release(id) }
            database.close()
            prefs.edit().apply {
                if (previousAvatar == null) remove(AvatarSize.KEY) else putString(AvatarSize.KEY, previousAvatar)
            }.commit()
        }
    }

    private data class Frame(val padding: Int, val anchor: Pair<Int, Int>)

    /** 每个真实显示帧采样列表边距与锚点，捕获稳定后检查看不到的瞬时布局变化。 */
    private suspend fun samples(vm: ChatViewModel): List<Frame> = withContext(Dispatchers.Main) {
        val result = mutableListOf<Frame>()
        repeat(24) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val callback = Choreographer.FrameCallback { if (continuation.isActive) continuation.resume(Unit) }
                Choreographer.getInstance().postFrameCallback(callback)
                continuation.invokeOnCancellation { Choreographer.getInstance().removeFrameCallback(callback) }
            }
            val state = vm.listState
            result += Frame(state.layoutInfo.afterContentPadding, state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset)
        }
        android.util.Log.i("HeaderScrollTest", result.toString())
        result
    }

    private fun assertPadding(expected: Int, frames: List<Frame>) {
        assertTrue("折叠期间顶部预算必须逐帧稳定，expected=$expected actual=${frames.map { it.padding }}",
            frames.all { it.padding == expected })
    }

    private fun shot(name: String) {
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = java.io.File(app.getExternalFilesDir(null), "ui-resume").apply { mkdirs() }
        try { java.io.File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        } } finally { bitmap.recycle() }
    }

    /** 头像视频遮盖封面无障碍节点，因此用名称胶囊的实际位置证明折叠发生。 */
    private fun headerNameTop(): Int {
        val label = io.github.nanomuse.identity.AssistantIdentity.displayName(
            com.openminis.app.agent.SoulStore.cachedMetadata.value.name, app.getString(R.string.nm_pet_dragon))
        val end = android.os.SystemClock.uptimeMillis() + 5_000
        val observed = mutableSetOf<String>()
        while (android.os.SystemClock.uptimeMillis() < end) {
            instrumentation.uiAutomation.clearCache()
            val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            instrumentation.uiAutomation.rootInActiveWindow?.let(queue::add)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                node.text?.let { observed += it.toString().take(40) }
                if (node.text?.toString() == label) {
                    val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                    return bounds.top
                }
                repeat(node.childCount) { node.getChild(it)?.let(queue::add) }
            }
            android.os.SystemClock.sleep(50)
        }
        error("未找到标题$label，节点=$observed")
    }
}
