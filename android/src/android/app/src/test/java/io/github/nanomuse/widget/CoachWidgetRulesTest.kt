package io.github.nanomuse.widget

import io.github.nanomuse.coach.CoachCourse
import io.github.nanomuse.coach.CoachDay
import io.github.nanomuse.coach.CoachKind
import io.github.nanomuse.coach.CoachSession
import io.github.nanomuse.coach.CoachSkillProfile
import io.github.nanomuse.coach.CoachStartExpectation
import io.github.nanomuse.coach.CoachState
import io.github.nanomuse.coach.CoachTrack
import io.github.nanomuse.coach.CoachTopic
import io.github.nanomuse.coach.CoachTeachingProtocol
import io.github.nanomuse.coach.CoachUnit
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 教练组件按钮绑定课程版本、课节、日期和当日状态，过期后只能回到档案。 */
class CoachWidgetRulesTest {
    private val zone = ZoneId.of("UTC")
    private val date = "2026-12-15"
    private val course = CoachCourse(
        "boundaries", "边界", "书房", CoachKind.JUDGMENT,
        listOf(CoachUnit("unit-1", "清晰表达", "一次拒绝", "解释责任", emptyList())), "v1",
    )

    @Test fun should_openExactTraining_whenCourseAndDateAreStillCurrent() {
        val lesson = requireNotNull(CoachWidget.select(state(), course.id, date, zone))
        assertTrue(lesson.canPractice)
        assertEquals(lesson, CoachWidget.resolve(state(), lesson.practiceRoute(), date, zone))
    }

    @Test fun should_rejectTrainingShortcut_whenDayOrCourseRevisionChanges() {
        val original = state()
        val oldRoute = requireNotNull(CoachWidget.select(original, course.id, date, zone)).practiceRoute()

        assertNull(CoachWidget.resolve(original, oldRoute, "2026-12-16", zone))

        val revised = state(course.copy(version = "v2"))
        assertNull(CoachWidget.resolve(revised, oldRoute, date, zone))
    }

    @Test fun should_showReviewOnly_afterTodayIsComplete() {
        val completed = CoachSession(
            id = "lesson-1", course = course, unitId = "unit-1", status = "complete",
            teachingProtocol = CoachTeachingProtocol.VERSION, localDate = date,
        )
        val current = state(sessions = listOf(completed))
        val lesson = requireNotNull(CoachWidget.select(current, course.id, date, zone))

        assertFalse(lesson.canPractice)
        assertEquals("DONE", lesson.practiceRoute()[4])
        assertNull(CoachWidget.resolve(current, lesson.practiceRoute(), date, zone))
    }

    @Test fun should_acceptShortcutOnlyWhileItsExactLessonTargetRemainsCurrent() {
        val lesson = requireNotNull(CoachWidget.select(state(), course.id, date, zone))
        val expected = lesson.expectation()
        assertTrue(CoachSkillProfile.matchesStartExpectation(state(), expected, epoch(), zone))
        assertFalse(CoachSkillProfile.matchesStartExpectation(state(), expected, epoch() + 86_400_000L, zone))
        assertFalse(CoachSkillProfile.matchesStartExpectation(state(course.copy(version = "v2")), expected, epoch(), zone))

        val nextUnit = course.copy(units = course.units + CoachUnit("unit-2", "继续判断", "新条件", "查证", emptyList()))
        val advanced = state(nextUnit).copy(tracks = listOf(CoachTrack(nextUnit, currentUnitId = "unit-2")))
        assertFalse(CoachSkillProfile.matchesStartExpectation(advanced, expected, epoch(), zone))
    }

    @Test fun should_rejectShortcut_whenAnotherOpenLessonReplacesItsTarget() {
        val lesson = requireNotNull(CoachWidget.select(state(), course.id, date, zone))
        val firstRoute = lesson.practiceRoute()
        val open = CoachSession(
            id = "lesson-open", course = course, unitId = "unit-1", status = "active",
            teachingProtocol = CoachTeachingProtocol.VERSION, localDate = date,
        )
        val current = state(sessions = listOf(open))
        assertNull(CoachWidget.resolve(current, firstRoute, date, zone))
        assertTrue(CoachSkillProfile.matchesStartExpectation(current,
            CoachWidget.select(current, course.id, date, zone)!!.expectation(), epoch(), zone))
    }

    @Test fun should_continueTheBoundOpenLesson_whenTrackAlreadyPointsToAnotherUnit() {
        val nextCourse = course.copy(units = course.units + CoachUnit(
            "unit-2", "继续判断", "新条件", "查证", emptyList(),
        ))
        val active = CoachSession(
            id = "lesson-open", course = nextCourse, unitId = "unit-1", status = "active",
            teachingProtocol = CoachTeachingProtocol.VERSION, localDate = date,
        )
        val current = state(nextCourse, listOf(active)).copy(
            tracks = listOf(CoachTrack(nextCourse, currentUnitId = "unit-2")),
        )
        val lesson = requireNotNull(CoachWidget.select(current, course.id, date, zone))

        assertEquals("unit-1", lesson.unitId)
        assertEquals(lesson, CoachWidget.resolve(current, lesson.practiceRoute(), date, zone))
        assertTrue(CoachSkillProfile.matchesStartExpectation(current, lesson.expectation(), epoch(), zone))
    }

    @Test fun should_rejectStart_whenCourseIsPausedOrNeedsReview() {
        val lesson = requireNotNull(CoachWidget.select(state(), course.id, date, zone))
        val paused = state().copy(tracks = listOf(CoachTrack(course, paused = true)))
        val review = state(course.copy(needsCriteriaReview = true))

        assertFalse(CoachSkillProfile.matchesStartExpectation(paused, lesson.expectation(), epoch(), zone))
        assertFalse(CoachSkillProfile.matchesStartExpectation(review, lesson.expectation(), epoch(), zone))
    }

    /** 包括暂停和自建课程，按标识选择，不因同名或顺序变化选错课程。 */
    @Test fun should_keepAllSkillsAndSelectById_when_titlesRepeatOrOrderChanges() {
        val tracks = (1..12).map { CoachTrack(course.copy(id = "id-$it"), paused = it == 4) }
        val current = state().copy(tracks = tracks)
        val choices = CoachWidget.choices(current, date, zone)
        assertEquals(tracks.map { it.course.id }, choices.map { it.track.course.id })
        assertFalse(choices[3].canPractice)
        assertEquals("id-11", CoachWidget.select(current.copy(tracks = tracks.reversed()), "id-11", date, zone)?.track?.course?.id)
        assertTrue(CoachWidget.choices(current.copy(tracks = emptyList()), date, zone).isEmpty())
    }

    private fun state(currentCourse: CoachCourse = course, sessions: List<CoachSession> = emptyList()): CoachState {
        val topicId = "topic-1"
        val savedSessions = sessions.map { it.copy(topicId = topicId) }
        val active = savedSessions.lastOrNull { it.status in CoachSkillProfile.OPEN_STATUSES }?.id
        val topic = CoachTopic(topicId, currentCourse.id, "unit-1", currentCourse.title,
            "场景", chatSessionId = "chat-1", activeSessionId = active)
        return CoachState(tracks = listOf(CoachTrack(currentCourse)), sessions = savedSessions, topics = listOf(topic))
    }

    private fun epoch() = java.time.LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli()
}
