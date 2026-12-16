package io.github.nanomuse.coach

import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 复现长期专题换单元、打断后恢复和手动结束时的课节边界。 */
class CoachLessonLifecycleTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("UTC")
    private val now = 1_795_010_400_000L
    private val course = CoachCourse("skill", "判断", "书房", CoachKind.JUDGMENT,
        listOf("a", "b").map { CoachUnit(it, "单元$it", "案例$it", "独立练习", emptyList()) }, "v1")
    private val topic = CoachTopic("topic", course.id, "a", course.title, "我的案例", chatSessionId = "chat")
    private val first = CoachSession("first", course, "a", chatSessionId = topic.chatSessionId,
        topicId = topic.id, teachingProtocol = CoachTeachingProtocol.VERSION)
    private val advanced = CoachState(tracks = listOf(CoachTrack(course, currentUnitId = "b", demonstrated = setOf("a"))),
        topics = listOf(topic), sessions = listOf(first.copy(status = "complete")))

    @Test fun should_useCurrentUnitAndPlan_when_continuingAnExistingChatAfterAdvance() {
        val plan = CoachLessonPlan("today", course.id, "b", course.version, CoachDay.key(now, zone), zone.id,
            15, nextKind = "practice", task = "新练习")
        val (next, id) = open(advanced.copy(plans = listOf(plan)))
        val lesson = next.session(requireNotNull(id))
        assertEquals("b", lesson.unitId)
        assertEquals(plan.id, lesson.planId)
        assertEquals(topic.chatSessionId, lesson.chatSessionId)
        assertEquals("案例b", next.topic(topic.id).caseText)
        assertEquals(advanced.sessions.first(), next.sessions.first())
        assertEquals(next to null, open(next))
    }

    @Test fun should_respectExplicitUnit_when_startingAnotherTopicForTheFirstTime() {
        val (next, id) = start(advanced.copy(sessions = emptyList()))
        assertEquals("a", next.session(id).unitId)
        assertEquals(topic.caseText, next.topic(topic.id).caseText)
    }

    /** 自动生成的标题跟随所学单元，用户命名的长期专题保持原名。 */
    @Test fun should_updateOnlyAutomaticTitles_when_switchingUnits() {
        for ((original, expected) in listOf("单元a" to "单元b", "自己的实验" to "自己的实验")) {
            val (updated, _) = open(advanced.copy(topics = listOf(topic.copy(title = original))))
            assertEquals(expected, updated.topic(topic.id).title)
        }
    }

    @Test fun should_keepOpenLessonAndAnswer_when_unitHasAdvanced() {
        for (status in CoachSkillProfile.OPEN_STATUSES) {
            val session = first.copy(status = status, pendingTurnId = "answer", draft = "未发送的草稿")
            val state = active(session)
            val (restored, openedId) = open(state)
            assertNull(openedId)
            val resumed = restored.sessions.single()
            assertEquals(session.id, resumed.id)
            assertEquals(session.draft, resumed.draft)
            assertEquals(session.pendingTurnId, resumed.pendingTurnId)
            assertEquals(if (status == "paused") "active" else status, resumed.status)
            assertEquals("a", resumed.unitId)
        }
    }

    @Test fun should_preserveOldSnapshot_when_startingAfterCourseRevision() {
        val locked = first.copy(course = course.copy(version = "v0"), status = "paused", requiresCourseReview = true)
        val (next, id) = open(active(locked))
        assertEquals(locked, next.sessions.first())
        assertEquals("b", next.session(requireNotNull(id)).unitId)
        assertEquals(course.version, next.session(id).course.version)
    }

    @Test fun should_requireFeedbackOnOriginalAnswer_when_requestIsInterrupted() {
        for (purpose in listOf("attempt", "report")) {
            val answer = CoachTurn("answer", "user", "我先检查了来源", "practice", purpose = purpose,
                originMessageId = "user-chat")
            val original = first.copy(turns = listOf(answer), pendingTurnId = answer.id)
            val resumed = CoachTeachingProtocol.message(original, "继续点评", CoachUserInput("retry", "继续点评"),
                "question", now)
            assertEquals(answer.id, resumed.pendingFeedbackId())
            assertThrows(IllegalArgumentException::class.java) { end(active(resumed)) }
            val reviewed = CoachTeachingProtocol.reply(active(resumed), resumed, "先核对来源有帮助。",
                JSONObject().put("requestTurnId", answer.id).toString(), now)
            assertNull(reviewed.pendingFeedbackId())
            assertEquals("complete", end(active(reviewed)).session(first.id).status)
        }
    }

    @Test fun should_rejectStaleShortcuts_when_lessonOrPendingAnswerChanges() {
        val answer = CoachTurn("answer", "user", "已核对", "practice", purpose = "attempt", originMessageId = "user")
        val waiting = active(first.copy(turns = listOf(answer), pendingTurnId = answer.id))
        val coordinator = CoachConversationCoordinator
        assertTrue(coordinator.acceptsShortcut(waiting, "chat", first.id, answer.id))
        assertFalse(coordinator.acceptsShortcut(waiting, "other", first.id, answer.id))
        assertFalse(coordinator.acceptsShortcut(waiting, "chat", "other", answer.id))
        assertFalse(coordinator.acceptsShortcut(waiting, "chat", first.id, "old"))
        assertFalse(coordinator.acceptsShortcut(waiting, "chat", first.id, null))
        assertFalse(coordinator.acceptsShortcut(active(first), "chat", first.id, answer.id))
        assertTrue(coordinator.acceptsShortcut(active(first), "chat", first.id, null))
        assertFalse(coordinator.acceptsShortcut(active(first.copy(status = "paused")), "chat", first.id, null))
    }

    @Test fun should_quoteOnlySavedSources_when_endingManually() {
        val turns = listOf(
            CoachTurn("intro", "coach", "先找原始资料", "explain", originMessageId = "intro-chat", purpose = "teaching"),
            CoachTurn("attempt", "user", "我核对了出处", "practice", originMessageId = "user-chat", purpose = "attempt"),
            CoachTurn("retry", "user", "继续点评", "practice", originMessageId = "retry-chat", purpose = "question"),
            CoachTurn("invalid", "coach", "已被删除", "explain", originMessageId = "old-chat", purpose = "teaching",
                sourceInvalidated = true),
            CoachTurn("hidden", "coach", "未显示的点评", "review", purpose = "teaching"),
        )
        val finished = end(active(first.copy(turns = turns)))
        val lesson = finished.session(first.id)
        assertEquals("先找原始资料\n\n我核对了出处", lesson.summary)
        assertEquals(lesson.summary, lesson.lessonSummary?.text)
        assertEquals(finished, end(finished, "迟到的摘要"))
        assertEquals("指定摘要", end(active(first), "指定摘要").session(first.id).summary)
        assertTrue(end(active(first)).session(first.id).summary.isBlank())
    }

    private fun active(session: CoachSession) = advanced.copy(sessions = listOf(session),
        topics = listOf(topic.copy(activeSessionId = session.id)))

    private fun open(state: CoachState): Pair<CoachState, String?> = runBlocking {
        val files = CoachFileStore(folder.newFolder())
        files.save(state)
        val service = CoachCommandService(files, listOf(course), clock = { now }, zone = { zone })
        val started = CoachConversationCoordinator.openBoundLesson(service, topic.chatSessionId, CoachOpenChoice.CONTINUE) {
            assertFalse(service.state.value.sessions.any { it.status == "paused" && !it.requiresCourseReview })
            null
        }
        requireNotNull(files.load()) to started
    }

    private fun start(state: CoachState) = CoachTopicCommands.apply(state,
        CoachCommand("start_lesson", "start", state.revision, topic.id), now, zone)

    private fun end(state: CoachState, text: String = "") = CoachTopicCommands.apply(state,
        CoachCommand("end_lesson", "end", state.revision, first.id, text), now, zone).first
}
