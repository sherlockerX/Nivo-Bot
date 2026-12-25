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
import kotlinx.coroutines.launch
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
            assertTrue("到最早消息也应保持收起", headerNameTop() < expandedNameTop - 24 * density)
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

    /** 从头像开始拖动，再直接使用输入区锚点，检查两处手势互不抢占。 */
    @Test fun should_scrollAndOpenAnchors_when_dragStartsOnPet() = runBlocking {
        withChat(fontScale = 1f, turns = 12) { vm, _ ->
            val state = vm.listState
            val expanded = headerNameTop()
            val anchor = app.getString(R.string.nm_anchors)
            findNode(anchor)
            withContext(Dispatchers.Main) { state.scrollBy(12 * density) }
            samples(vm)
            assertTrue("小幅移动就应收起", headerNameTop() < expanded - 24 * density)
            withContext(Dispatchers.Main) { state.scrollToItem(0) }
            samples(vm)
            val center = app.resources.displayMetrics.widthPixels / 2f
            dragDown(center, expanded - 36f * density)
            samples(vm)
            assertTrue("头像上起滑也应回看历史", state.canScrollBackward)
            assertTrue(headerNameTop() < expanded - 24 * density)
            shot("chat-pet-drag")
            tapNode(anchor)
            findNode(app.getString(R.string.nm_anchor_directory))
            delay(500)
            shot("chat-anchors")
            tapNode("第1个合成问题")
            delay(800)
            samples(vm)
            assertFalse("第一条问题应出现在列表开头", state.canScrollForward)
            shot("chat-anchor-landed")
        }
    }

    /** 只在隔离的内存会话模拟流式更新，不发送模型请求。 */
    @Test fun should_keepReadPosition_when_streamEndsAfterFirstDrag() = runBlocking {
        withChat(fontScale = 1f, turns = 12, drawer = true) { vm, _ ->
            val latest = vm.messages.value.last()
            val streaming = streamField<Boolean>(vm, "_isStreaming")
            val updates = streamField<Map<String, com.openminis.app.ui.chat.StreamingDelta>>(vm, "_streamingById")
            val screen = app.resources.displayMetrics
            val expanded = headerNameTop()
            val padding = vm.listState.layoutInfo.afterContentPadding
            try {
                streaming.value = true
                val writer = launch {
                    repeat(25) { index ->
                        val delta = com.openminis.app.ui.chat.StreamingDelta(
                            latest.content + "。".repeat(index + 1), emptyList(), false)
                        updates.value = mapOf(latest.id to delta)
                        delay(90)
                    }
                }
                delay(240)
                dragDown(screen.widthPixels * 0.45f, screen.heightPixels * 0.42f)
                writer.join()
                assertTrue("流式跟随不能把第一下拖动拉回去", vm.listState.canScrollBackward)
                streaming.value = false
                delay(1350)
                assertPadding(padding, samples(vm))
                assertTrue("回复结束后仍在回看", vm.listState.canScrollBackward)
                assertTrue("不能自动展开", headerNameTop() < expanded - 24 * density)
                shot("chat-after-stream")
            } finally {
                streaming.value = false
                updates.value = emptyMap()
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> streamField(vm: ChatViewModel, name: String): kotlinx.coroutines.flow.MutableStateFlow<T> =
        ChatViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
            .get(vm) as kotlinx.coroutines.flow.MutableStateFlow<T>

    private suspend fun tapNode(label: String) {
        tap(android.graphics.Rect().also(findNode(label)::getBoundsInScreen))
    }

    private suspend fun tap(bounds: android.graphics.Rect) {
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            delay(60)
        }
    }

    private suspend fun findNode(label: String?): android.view.accessibility.AccessibilityNodeInfo = withTimeout(6_000) {
        android.util.Log.i("HeaderScrollTest", "查找控件：$label")
        var match: android.view.accessibility.AccessibilityNodeInfo? = null
        while (match == null) {
            instrumentation.uiAutomation.clearCache()
            val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            instrumentation.uiAutomation.rootInActiveWindow?.let(queue::add)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                val matches = if (label == null) node.isEditable else
                    node.contentDescription?.toString() == label || node.text?.toString() == label
                if (matches && node.isVisibleToUser) {
                    match = node
                    break
                }
                repeat(node.childCount) { node.getChild(it)?.let(queue::add) }
            }
            if (match == null) delay(50)
        }
        checkNotNull(match)
    }

    @Test fun should_keepRealDraggingAvailable_afterKeyboardCloses() = runBlocking {
        withChat(fontScale = 1f, turns = 12) { vm, _ ->
            // 使用实际输入框中心的触摸事件，等待系统输入法窗口完成切换。
            val field = findNode(null)
            val bounds = android.graphics.Rect().also(field::getBoundsInScreen)
            assertFalse("输入框必须可见", bounds.isEmpty)
            tap(bounds)
            awaitKeyboard(true)
            shot("chat-keyboard")
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            awaitKeyboard(false)
            samples(vm)
            val padding = vm.listState.layoutInfo.afterContentPadding
            val x = app.resources.displayMetrics.widthPixels / 2f
            val y = app.resources.displayMetrics.heightPixels * 0.45f
            dragDown(x, y)
            assertPadding(padding, samples(vm))
            assertTrue("真实拖动应离开最新消息", vm.listState.canScrollBackward)
            withContext(Dispatchers.Main) { vm.listState.scrollToItem(0) }
            assertPadding(padding, samples(vm))
            assertEquals(0, vm.listState.firstVisibleItemScrollOffset)
        }
    }

    private suspend fun awaitKeyboard(visible: Boolean) {
        withTimeout(12_000) {
            var shown = !visible
            while (shown != visible) {
                currentScenario.onActivity {
                    shown = it.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime())
                }
                delay(50)
            }
        }
    }

    /** 同一次手势里先验证按下即收起，再验证边缘和正文都能带动消息。 */
    @Test fun should_foldBeforeMoveAndScrollOnFirstDrag_when_touchingBodyOrMargin() = runBlocking {
        withChat(fontScale = 1f, turns = 12) { vm, _ ->
            val state = vm.listState
            val padding = state.layoutInfo.afterContentPadding
            val expanded = headerNameTop()
            val screen = app.resources.displayMetrics
            val inset = 10f * density
            for (x in listOf(screen.widthPixels / 2f, inset, screen.widthPixels - inset)) {
                dragDown(x, screen.heightPixels * 0.48f) {
                    delay(140)
                    assertTrue("移动前应已收起，x=$x", headerNameTop() < expanded - 24 * density)
                    assertFalse("按住不应自己移动", state.canScrollBackward)
                    assertEquals(padding, state.layoutInfo.afterContentPadding)
                }
                assertPadding(padding, samples(vm))
                assertTrue("第一次拖动必须离开最新消息，x=$x", state.canScrollBackward)
                withContext(Dispatchers.Main) { state.scrollToItem(0) }
                samples(vm)
                assertEquals(expanded, headerNameTop())
            }
        }
    }

    private suspend fun dragDown(x: Float, y: Float, afterDown: suspend () -> Unit = {}) {
        val down = android.os.SystemClock.uptimeMillis()
        repeat(17) { index ->
            val action = when (index) { 0 -> android.view.MotionEvent.ACTION_DOWN; 16 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }
            val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action,
                x, y + index * 6 * density, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            if (index == 0) afterDown()
            delay(30)
        }
    }

    /** 旁聊和从归档打开的聊天也必须允许从标题起滑。 */
    @Test fun should_scrollFromTitle_when_sideOrArchiveChat() = runBlocking {
        for (chrome in listOf(NmHomeChrome(isMainChat = false, onOpenDrawer = {}), null)) {
            withChat(fontScale = 1f, turns = 12, chrome = chrome) { vm, _ ->
                val padding = vm.listState.layoutInfo.afterContentPadding
                val center = app.resources.displayMetrics.widthPixels / 2f
                dragDown(center, 60f * density)
                assertPadding(padding, samples(vm))
                assertTrue("旁聊或归档未离开最新消息", vm.listState.canScrollBackward)
                findNode(app.getString(R.string.nm_anchors))
                shot(if (chrome == null) "chat-archive" else "chat-side")
            }
        }
    }

    /** 全局按日筛选和会话独立读取使用同一份隔离数据。 */
    @Test fun should_keepUsageScoped_when_switchingPeriodsAndChats() = runBlocking {
        withChat(fontScale = 1f, turns = 3, usage = true) { vm, _ ->
            val stats = vm.loadSessionTokenStats()
            assertEquals(30, stats.history.context)
            assertEquals(3, stats.loopCount)
            assertEquals(6, vm.messages.value.size)
            currentScenario.onActivity { activity ->
                activity.setContent {
                    MinisTheme(darkTheme = true) {
                        com.openminis.app.ui.chat.TokenUsageSheet(vm, {})
                    }
                }
            }
            findNode("666")
            tapNode(app.getString(R.string.nm_tokens_period_day))
            findNode("333")
            tapNode(app.getString(R.string.nm_tokens_previous))
            findNode("222")
            shot("usage-session")
            tapNode(app.getString(R.string.nm_tokens_current))
            findNode("333")
            currentScenario.onActivity { activity ->
                activity.setContent {
                    MinisTheme(darkTheme = false) {
                        com.openminis.app.ui.settings.UsageStatsScreen(usageDao, onBack = {})
                    }
                }
            }
            findNode("777")
            tapNode(app.getString(R.string.nm_tokens_period_day))
            findNode("444")
            tapNode(app.getString(R.string.nm_tokens_period_week))
            findNode(app.getString(R.string.nm_tokens_by_day))
            tapNode(app.getString(R.string.nm_tokens_period_month))
            findNode(app.getString(R.string.nm_tokens_by_day))
            tapNode(app.getString(R.string.nm_tokens_period_all))
            findNode("777")
            delay(400)
            shot("usage-global")
        }
    }

    private lateinit var usageDao: com.openminis.app.data.db.ChatDao

    private suspend fun seedOtherSession() {
        usageDao.insertSession(ChatSessionEntity(id = "other", modelId = "other",
            title = "另一段对话", createdAt = 1, updatedAt = 1, memoryEnabled = 0))
        usageDao.insertMessage(MessageEntity(id = "other-reply", sessionId = "other", role = "assistant",
            partsJson = "[]", createdAt = System.currentTimeMillis(), sortOrder = 0,
            tokenUsage = """{"inputTokens":91,"outputTokens":20}""", modelId = "other",
            modelDisplayName = "Model B", providerType = "openAI"))
    }

    private suspend fun withChat(
        fontScale: Float,
        turns: Int,
        avatar: AvatarSize = AvatarSize.EXTRA_LARGE,
        chrome: NmHomeChrome? = NmHomeChrome(isMainChat = true, onOpenDrawer = {}),
        usage: Boolean = false,
        drawer: Boolean = false,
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
            usageDao = database.chatDao()
            if (usage) seedOtherSession()
            val today = java.time.LocalDate.now()
            repeat(turns * 2) { index ->
                val number = index / 2 + 1
                val usageJson = if (usage && index % 2 == 1) JSONObject()
                    .put("inputTokens", number * 70).put("outputTokens", number * 31)
                    .put("cacheReadInputTokens", number * 10).put("latestContextTokens", number * 10).toString() else null
                val text = if (index % 2 == 0) "第${index / 2 + 1}个合成问题" else
                    "这是用于滚动检查的合成回答。\n\n可以连续阅读历史消息，再返回最新一条。"
                database.chatDao().insertMessage(MessageEntity(
                    id = "$id-$index", sessionId = id,
                    role = if (index % 2 == 0) "user" else "assistant",
                    partsJson = JSONArray().put(JSONObject().put("type", "text").put("value", text)).toString(),
                    createdAt = if (!usage) index.toLong() + 1 else today.minusDays((3 - number).toLong())
                        .atTime(10, index).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    sortOrder = index, tokenUsage = usageJson,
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
                                        val chat: @androidx.compose.runtime.Composable () -> Unit = {
                                            ChatScreen(sessionId = id, chatRepository = repository,
                                                providerRepository = app.providerRepository, onBack = {},
                                                nmHome = chrome)
                                        }
                                        if (drawer) androidx.compose.material3.ModalNavigationDrawer(
                                            drawerContent = { androidx.compose.material3.ModalDrawerSheet { } },
                                            content = chat,
                                        ) else chat()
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
