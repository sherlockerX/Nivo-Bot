package io.github.nanomuse.coach

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.MainActivity
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.MinisTheme
import io.github.nanomuse.ui.coach.CoachHeader
import io.github.nanomuse.ui.coach.CoachChatContext
import io.github.nanomuse.ui.coach.CoachPracticeFooter
import io.github.nanomuse.ui.coach.CoachSceneCard
import io.github.nanomuse.ui.coach.CoachUi
import io.github.nanomuse.ui.coach.coachHomeItems
import io.github.nanomuse.ui.coach.coachProfileItems
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 场景预览不创建学习档案，真实Compose覆盖导航、大字号与浅深色。 */
@RunWith(AndroidJUnit4::class)
class CoachExploreInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val today get() = CoachDay.key(System.currentTimeMillis(), java.time.ZoneId.systemDefault())
    private val tracks = CoachKind.entries.mapIndexed { index, kind ->
        val titles = listOf("原则与判断", "多视角分析", "英语表达", "表达力", "领导力", "习惯与执行力", "探索自定义能力")
        CoachTrack(CoachCourse("preview-$index", titles[index], "探索空间", kind,
            listOf(CoachUnit("unit", "从一个真实情境开始", "理解方法，再迁移到生活", "讲解与练习", emptyList())), "preview"))
    }
    @Before fun prepare() { check(context.packageName.endsWith(".uitest")); CoachUi.open("city") }

    /** 与正式页面使用同一层主题画布，透明按钮从画布继承前景色。 */
    @Composable private fun TestHome() {
        Surface(Modifier.fillMaxSize(), color = ChatColors.background) {
            Column {
                CoachHeader {}
                LazyColumn(Modifier.navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    coachHomeItems(CoachState(tracks = tracks), false, {}, today)
                }
            }
        }
    }

    /** 大字号下可读到下一单元的内容，整个预习过程不向宿主发送任何开课指令。 */
    @Test fun should_previewNextUnit_withoutOpeningChatOrAdvancing() = verifyPreview(java.util.Locale.SIMPLIFIED_CHINESE, "")

    /** 系统语言改变不应裁掉中文课程自带的机制和反例。 */
    @Test fun should_keepFullReading_when_interfaceIsEnglish() = verifyPreview(java.util.Locale.ENGLISH, "-en")

    private fun verifyPreview(locale: java.util.Locale, suffix: String) {
        val source = context.assets.open("preset/skills/growth-expression/SKILL.md").bufferedReader().use { it.readText() }
        val course = CoachCurriculumRepository.parse("expression", CoachKind.EXPRESSION, source)
        val track = CoachTrack(course)
        val state = CoachState(tracks = listOf(track))
        val now = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault()
        val facts = CoachSkillProfile.today(state, course.id, CoachDay.key(now, zone), zone)
        val next = course.units[1]
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val localized = context.createConfigurationContext(configuration)
        val preview = localized.getString(com.openminis.app.R.string.nm_coach_profile_preview_next, next.title)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                MinisTheme(darkTheme = false) {
                    CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration,
                        LocalDensity provides Density(LocalDensity.current.density, 1.35f)) {
                        Column(Modifier.fillMaxSize().systemBarsPadding()) {
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                coachProfileItems(state, track, facts, now, false, { calls.incrementAndGet() },
                                    { _, _ -> calls.incrementAndGet() }, { _, _ -> calls.incrementAndGet() },
                                    { calls.incrementAndGet() }, 25, "", {}, {})
                            }
                            CoachPracticeFooter(facts, track, false, 25, "") { calls.incrementAndGet() }
                        }
                    }
                }
            } }
            waitForText(localized.getString(com.openminis.app.R.string.nm_coach_profile_goal))
            screenshot("coach-reading$suffix")
            clickText(preview, allowScroll = true)
            val reading = checkNotNull(CoachLessonGuide.note(course, next.id)).mechanism
            waitForText(reading)
            screenshot("coach-preview$suffix")
            assertEquals(0, calls.get())
        }
    }

    @Test fun should_renderDistinctScenes_andOpenSelectedCourse() {
        val previous = CoachUi.selectedCourseId.value
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MinisTheme(darkTheme = false) { TestHome() }
                } }
                waitForText(context.getString(com.openminis.app.R.string.nm_coach_home_skills, tracks.size))
                screenshot("coach-explore-light")
                // 点技能卡进入这项技能的档案，不打开对话。
                clickText(tracks[1].course.title)
                waitFor { CoachUi.selectedCourseId.value == tracks[1].course.id && CoachUi.view.value == "skill" }
                CoachUi.open("city")
                tracks.forEach { track ->
                    scenario.onActivity { activity -> activity.setContent {
                        MinisTheme(darkTheme = false) { Column(Modifier.padding(top = 48.dp)) { CoachSceneCard(track) { CoachUi.selectedCourseId.value = track.course.id } } }
                    } }
                    waitForText(track.course.title)
                    screenshot("coach-scene-${track.course.kind.name.lowercase()}")
                    clickText(track.course.title)
                    waitFor { CoachUi.selectedCourseId.value == track.course.id }
                }
            }
        } finally { CoachUi.selectedCourseId.value = previous; CoachUi.open("city") }
    }

    @Test fun should_keepHeaderAndSceneReadable_withDarkThemeAndLargeText() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                MinisTheme(darkTheme = true) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                        TestHome()
                    }
                }
            } }
            waitForText(context.getString(com.openminis.app.R.string.nm_coach_home_skills, tracks.size))
            screenshot("coach-explore-dark-large")
            // 首页标题栏只有日历和设置两个入口，设置打开教练设置页。
            waitForText(label("nm_growth_calendar"))
            clickText(label("nm_coach_settings_title"))
            waitFor { CoachUi.view.value == "settings" }
            CoachUi.open("city")
        }
    }

    /** 练习标题栏加载独立课节，在有草稿时不发消息，恢复点评时保留原答卷编号。 */
    @Test fun should_protectDraftAndResumeOriginalFeedback_fromPracticeHeader() {
        val directory = java.io.File(context.cacheDir, "coach-controls-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
        }
        val course = tracks[3].course
        val topic = CoachTopic("topic", course.id, "unit", "拒绝与承诺", "同事请我代班", chatSessionId = "chat", activeSessionId = "lesson")
        val lesson = CoachSession("lesson", course, "unit", topicId = topic.id, chatSessionId = "chat",
            teachingProtocol = CoachTeachingProtocol.VERSION)
        val store = CoachFileStore(java.io.File(directory, "minis-global/nanomuse/growth/coach-v2"))
        fun save(current: CoachSession) {
            store.save(CoachState(tracks = listOf(CoachTrack(course)), topics = listOf(topic), sessions = listOf(current)))
            CoachRuntime.reset()
        }
        val draft = mutableStateOf(true)
        val calls = java.util.concurrent.CopyOnWriteArrayList<Triple<String, String?, String>>()
        try {
            save(lesson)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MinisTheme(darkTheme = false) {
                        CompositionLocalProvider(LocalContext provides isolated) {
                            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                                CoachChatContext(onOpen = {}, chatSessionId = "chat", hasDraft = draft.value,
                                    onShortcut = { lessonId, answerId, text -> calls.add(Triple(lessonId, answerId, text)) })
                            }
                        }
                    }
                } }
                clickText(course.units.single().title)
                val prompt = label("nm_coach_chat_explain")
                waitForText(label("nm_coach_chat_keep_draft"))
                assertFalse(checkNotNull(clickableNode(waitForText(prompt))).isEnabled)
                scenario.onActivity { draft.value = false }
                waitFor { clickableNode(findText(prompt))?.isEnabled == true }
                clickText(prompt)
                assertEquals(Triple(lesson.id, null, prompt), calls.single())
                val answer = CoachTurn("answer", "user", "今晚不能代班", "practice", purpose = "attempt", originMessageId = "first")
                save(lesson.copy(turns = listOf(answer), pendingTurnId = answer.id))
                val resume = label("nm_coach_chat_resume_feedback")
                clickText(resume)
                assertEquals(Triple(lesson.id, answer.id, resume), calls.last())
                assertEquals(2, calls.size)
            }
        } finally {
            CoachRuntime.reset()
            check(directory.canonicalFile.parentFile == context.cacheDir.canonicalFile)
            directory.deleteRecursively()
        }
    }
    private fun label(name: String): String {
        val id = context.resources.getIdentifier(name, "string", context.packageName)
        check(id != 0) { "缺少字符串$name" }
        return context.getString(id)
    }

    /** 截图只留在隔离测试包中，测试数据由当前用例清理。 */
    private fun screenshot(name: String) {
        // 无障碍树可能比绘制早一帧更新，等待渲染落定，避免保存上一个页面。
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)

        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            java.io.File(context.filesDir, "$name.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
        val result = mutableListOf<AccessibilityNodeInfo>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            result += node
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
        }
        return result.filter { it.isVisibleToUser }
    }

    private fun findText(text: String): AccessibilityNodeInfo? = nodes().firstOrNull {
        it.text?.toString() == text || it.contentDescription?.toString() == text || it.hintText?.toString() == text
    }

    private fun waitForText(text: String, allowScroll: Boolean = false): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        waitFor {
            result = findText(text)
            if (result == null && allowScroll) {
                val container = nodes().lastOrNull { it.isScrollable && !it.isEditable }
                if (container?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true) {
                    // 等这一页滚动落定再查，不能在动画中连续翻过目标段落。
                    SystemClock.sleep(500)
                }
            }
            result != null
        }
        return checkNotNull(result) { "未找到控件$text" }
    }

    private fun clickText(text: String, allowScroll: Boolean = false) = clickNode(waitForText(text, allowScroll))

    private fun clickableNode(initial: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var node = initial
        while (node != null && !node.isClickable) node = node.parent
        return node
    }

    private fun clickNode(initial: AccessibilityNodeInfo) {
        val node = checkNotNull(clickableNode(initial)) { "控件没有可点击父节点" }
        assertTrue("点击失败：enabled=${node.isEnabled}, text=${node.text}", node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun setText(node: AccessibilityNodeInfo, value: String) {
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        instrumentation.waitForIdleSync()
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            instrumentation.waitForIdleSync()
            if (predicate()) return
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        screenshot("todo-failure")
        java.io.File(context.filesDir, "todo-failure-nodes.txt").writeText(nodes().joinToString("\n") {
            "text=${it.text}; description=${it.contentDescription}; enabled=${it.isEnabled}; scrollable=${it.isScrollable}"
        })
        fail("界面或持久化结果未在10秒内出现")
    }
}
