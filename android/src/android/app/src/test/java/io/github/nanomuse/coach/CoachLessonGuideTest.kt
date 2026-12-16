package io.github.nanomuse.coach

import java.io.File
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

/** 验证教学推进和正式达标各自的边界，避免靠重复出题制造进度。 */
class CoachLessonGuideTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = 1_795_010_400_000L
    private val course = builtIn("expression", CoachKind.EXPRESSION)
    private val topic = CoachTopic("topic", course.id, "1.1", "练习", "实验室", activeSessionId = "lesson")
    private val lesson = CoachSession("lesson", course, "1.1", topicId = topic.id,
        teachingProtocol = CoachTeachingProtocol.VERSION, startedAt = now)
    private val initial = CoachState(tracks = listOf(CoachTrack(course)), topics = listOf(topic), sessions = listOf(lesson))

    private fun builtIn(id: String, kind: CoachKind) = CoachCurriculumRepository.parse(id, kind,
        File("src/main/assets/preset/skills/growth-$id/SKILL.md").readText())

    @Test fun should_coverEveryReviewedUnit_withoutAttachingNotesToOverriddenContent() {
        val kinds = mapOf("principles" to CoachKind.JUDGMENT, "lenses" to CoachKind.PERSPECTIVES,
            "english" to CoachKind.ENGLISH, "expression" to CoachKind.EXPRESSION,
            "leadership" to CoachKind.LEADERSHIP, "habits" to CoachKind.EXECUTION)
        val notes = kinds.flatMap { (id, kind) ->
            val original = builtIn(id, kind)
            original.units.map { unit ->
                val note = checkNotNull(CoachLessonGuide.note(original, unit.id)) { "$id:${unit.id}" }
                assertTrue(listOf(note.mechanism, note.boundary, note.contrast).all { it.isNotBlank() })
                note
            }
        }
        assertEquals(121, notes.distinct().size)
        val changed = course.copy(units = listOf(course.units.first().copy(source = "新材料")))
        assertNull(CoachLessonGuide.note(changed, "1.1"))
        assertNull(CoachLessonGuide.note(course.copy(builtInSourceId = ""), "1.1"))
    }

    @Test fun should_showPartialAndTeachAhead_when_onlyPracticeIsMissing() {
        val saved = answered(lesson, "understanding", "为什么先问？", true)
        val done = answered(saved, "application", "室友说又失败了，该如何开口？", true)
        val state = initial.copy(sessions = listOf(done.copy(status = "complete", endedAt = now)))
        val application = CoachSkillProfile.performance(state, course.id, now).single { it.dimension == "application" }
        assertEquals("partial", application.status)
        assertFalse(CoachTeachingProtocol.progress(state, topic.id).hasApplication)
        assertNotEquals(CoachSkillProfile.NEXT_WAIT_REVIEW, CoachSkillProfile.nextStep(state, course.id, now).kind)
        val plan = CoachLessonPrep.snapshot(state, course.id, "2026-11-18", 25, "", now, zone)
        assertTrue(plan.toString().contains(course.units[1].title))
        assertTrue(plan.toString().contains("室友说又失败了"))
        assertEquals("1.1", state.tracks.single().currentUnitId)
    }

    private fun answered(current: CoachSession, dimension: String, question: String, met: Boolean): CoachSession {
        val task = CoachTeachingProtocol.reply(initial, current, question,
            """{"mode":"practice","assessment":{"dimension":"$dimension"}}""", now)
        val reply = "记录我的决定$question"
        val attempt = CoachTeachingProtocol.message(task, reply, CoachUserInput(question, reply), "attempt", now)
        val turn = attempt.pendingTurnId!!
        return CoachTeachingProtocol.reply(initial, attempt, "反馈", """{"mode":"explain","requestTurnId":"$turn",
            "evidence":[{"turnId":"$turn","criterionId":"$dimension","quote":"记录","met":$met,"reason":"依据"}]}""", now)
    }

    @Test fun should_stopRepeatedChecks_withoutDiscardingFeedback() {
        val first = answered(lesson, "application", "问题一", false)
        val second = answered(first, "application", "问题二", false)
        assertFalse(CoachLessonGuide.canCheck(second, "application"))
        assertFalse(CoachLessonGuide.canCheck(answered(lesson, "understanding", "解释", true), "understanding"))
        val teaching = CoachTeachingProtocol.reply(initial, second, "示范新条件", """{"mode":"explain"}""", now)
        assertEquals("示范新条件", teaching.turns.last().text)
    }

    @Test fun should_notTurnTeachingShortcutsIntoAnswers() {
        val task = CoachTeachingProtocol.reply(initial, lesson, "独立解释", """{"mode":"practice","assessment":{"dimension":"understanding"}}""", now)
        for (text in listOf("讲透原理", "换个反例", "继续往下讲", "继续点评", "Keep explaining")) {
            val input = CoachUserInput("id", text)
            val message = CoachTeachingProtocol.message(task, text, input, "question", now)
            assertTrue(message.turns.last().assessmentId.isBlank())
            assertTrue(runCatching { CoachTeachingProtocol.message(message, text, input, "attempt", now) }.isFailure)
        }
    }

    @Test fun should_saveValidFeedback_when_modelAlsoAddsAnUnnecessaryRewrite() {
        val task = CoachTeachingProtocol.reply(initial, lesson, "说出决定性条件", """{"mode":"practice","assessment":{"dimension":"understanding"}}""", now)
        val text = "先查是否承诺过"
        val attempt = CoachTeachingProtocol.message(task, text, CoachUserInput("saved", text), "attempt", now)
        val turn = attempt.pendingTurnId!!
        val payload = """{"mode":"practice","requestTurnId":"$turn","assessment":{"dimension":"understanding"},
            "evidence":[{"turnId":"$turn","criterionId":"understanding","quote":"$text","met":true,"reason":"说明了条件"}]}"""
        val assessed = CoachTeachingProtocol.reply(initial, attempt, "请换个说法再说一遍", payload, now)
        assertNull(assessed.pendingTurnId)
        assertNull(assessed.assessment)
        assertEquals(turn, assessed.evidence.single().turnId)
        assertTrue(CoachTeachingProtocol.progress(initial.copy(sessions = listOf(assessed)), topic.id).hasUnderstanding)
    }

    /** 首次没答对也能收到点评，重复的题目不该让整次提交回滚。 */
    @Test fun should_keepNegativeFeedback_when_followUpRepeatsTheFirstQuestion() {
        val question = "对方沉默就说明我错了吗？"
        val task = CoachTeachingProtocol.reply(initial, lesson, question,
            """{"mode":"practice","assessment":{"dimension":"understanding"}}""", now)
        val attempt = CoachTeachingProtocol.message(task, "一定是", CoachUserInput("first", "一定是"), "attempt", now)
        val turn = attempt.pendingTurnId!!
        val payload = """{"mode":"practice","requestTurnId":"$turn","assessment":{"dimension":"understanding"},
            "evidence":[{"turnId":"$turn","criterionId":"understanding","quote":"一定是","met":false,"reason":"没区分事实和假设"}]}"""
        val evaluated = CoachTeachingProtocol.reply(initial, attempt, question, payload, now)
        assertNull(evaluated.pendingTurnId)
        assertNull(evaluated.assessment)
        assertEquals("没区分事实和假设", evaluated.evidence.single().reason)
        assertTrue(CoachLessonGuide.canCheck(evaluated, "understanding"))
        val changed = CoachTeachingProtocol.reply(initial, attempt, "如果之前已经答应呢？", payload, now)
        assertNotNull(changed.assessment)
    }

    /** 用户要求讲解时不允许正式加试，新的练习请求仍可正常出题。 */
    @Test fun should_onlyTeach_when_learnerAsksToKeepExplaining() {
        val text = "继续往下讲"
        val teaching = CoachTeachingProtocol.message(lesson, text, CoachUserInput("explain", text), "question", now)
        val payload = """{"mode":"practice","requestTurnId":"${teaching.pendingTurnId}","assessment":{"dimension":"application"}}"""
        assertTrue(runCatching { CoachTeachingProtocol.reply(initial, teaching, "重写", payload, now) }.isFailure)
        val explained = CoachTeachingProtocol.reply(initial, teaching, "换一个前提", """{"mode":"compare","requestTurnId":"${teaching.pendingTurnId}"}""", now)
        assertNull(explained.pendingTurnId)
        val ready = CoachTeachingProtocol.message(explained, "进入场景", CoachUserInput("practice", "进入场景"), "question", now)
        val practice = CoachTeachingProtocol.reply(initial, ready, "新场景", payload.replace(teaching.pendingTurnId!!, ready.pendingTurnId!!), now)
        assertNotNull(practice.assessment)
    }

    @Test fun should_rejectPlansAndNegations_withoutRejectingARealReportWithFollowUp() {
        val rejected = listOf(
            "我还没做，只计划明天开始。",
            "我还没发邮件，只准备好了草稿",
            "我计划下周再做",
            "我会发邮件的",
            "我准备去问老师",
            "今天我会发邮件",
            "下周会联系作者",
            "我下周准备联系作者",
            "我打算周一再发邮件",
            "我计划月底前再找老师讨论",
            "I haven't sent it yet.",
            "I will send it tomorrow.",
            "I plan to ask tomorrow.",
            "I'm going to send it tomorrow.",
            "I am planning to ask next week.",
            "明天再试",
        )
        rejected.forEach { assertFalse(it, CoachLessonGuide.isPlausibleReport(it)) }
        val accepted = listOf(
            "今天和同事练过一次，他听懂了，明天再继续。",
            "I sent the email. I will follow up tomorrow.",
            "计划明天再练，但今天已经做过一次。",
            "我还没做其他事，但今天我把邮件发给作者了",
            "I haven't finished the rest, but I sent the author the email.",
            "我计划下周再练，但今天已经和同事练过一次。",
        )
        accepted.forEach { assertTrue(it, CoachLessonGuide.isPlausibleReport(it)) }
    }

    @Test fun should_notRepeatOriginalQuestionAfterDelay() {
        val original = answered(lesson, "understanding", "为什么要先确认？", true).copy(status = "complete", endedAt = now)
        val next = lesson.copy(id = "tomorrow")
        val state = initial.copy(sessions = listOf(original, next))
        val payload = """{"mode":"review","assessment":{"dimension":"understanding","reviewOfSessionId":"lesson"}}"""
        val later = now + CoachTeachingProtocol.MIN_DELAY_MILLIS
        assertTrue(runCatching { CoachTeachingProtocol.reply(state, next, "为什么要先确认?", payload, later) }.isFailure)
        assertTrue(CoachTeachingProtocol.reply(state, next, "对方已经直接要求方案，如何判断？", payload, later).assessment!!.isDelayed)
    }

    @Test fun should_excludeInvalidSourcesAndDeferredTasksFromPreparation() {
        val expired = lesson.copy(summary = "过时结论", lessonSummary = CoachLessonSummary("过时结论", "v", 1,
            unresolvedHypotheses = listOf(CoachSummarySource("old", "removed", "撤回的话")), sourceInvalidated = true))
        val state = initial.copy(sessions = listOf(expired), actions = listOf(CoachAction("a", lesson.id, "暂存项目", "deferred")))
        val snapshot = CoachLessonPrep.snapshot(state, course.id, "2026-11-18", 25, "", now, zone).toString()
        listOf("过时结论", "撤回的话", "暂存项目").forEach { assertFalse(snapshot.contains(it)) }
        assertNotEquals(CoachSkillProfile.NEXT_REAL_ACTION, CoachSkillProfile.nextStep(state, course.id, now).kind)
    }
}
