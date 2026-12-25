package io.github.nanomuse.widget

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.openminis.app.R
import io.github.nanomuse.coach.CoachDay
import io.github.nanomuse.coach.CoachStartExpectation
import io.github.nanomuse.coach.CoachRuntime
import io.github.nanomuse.coach.CoachSkillProfile
import io.github.nanomuse.coach.CoachState
import io.github.nanomuse.coach.CoachToday
import io.github.nanomuse.coach.CoachTodayState
import io.github.nanomuse.coach.CoachTrack
import io.github.nanomuse.ui.coach.canStartLesson
import java.time.ZoneId

/** 桌面与技能档案共用今日状态，用户切换课程只影响当前组件。 */
internal data class WidgetLesson(val track: CoachTrack, val facts: CoachToday, val day: String) {
    val unitId = facts.openLesson?.unitId ?: track.currentUnitId
    val canPractice = track.canStartLesson() && facts.state != CoachTodayState.DONE

    /** 保留点击时的训练目标，备课结束后可判断其是否仍有效。 */
    fun expectation(ownerEpoch: Long = CoachRuntime.epoch.value) = CoachStartExpectation(
        track.course.id, track.course.version, unitId, day, facts.state.name, facts.openLesson?.id.orEmpty(), ownerEpoch,
    )

    /** 课节、版本或日期变化后，旧按钮只打开档案。 */
    fun practiceRoute(): List<String> = expectation().let {
        listOf(it.courseId, it.courseVersion, it.unitId, it.localDate, it.todayState, it.openLessonId)
    }
}

/** 只读取课程名称、当前单元和训练状态，备课和发消息由前台页面负责。 */
internal object CoachWidget {
    private const val COURSE = "course"

    /** 无固定选择时优先最近的未完课节，再选最近训练的可用课程。 */
    fun select(state: CoachState, preferred: String?, day: String, zone: ZoneId): WidgetLesson? {
        fun lesson(track: CoachTrack) = WidgetLesson(track, CoachSkillProfile.today(state, track.course.id, day, zone), day)
        state.tracks.firstOrNull { it.course.id == preferred }?.let { return lesson(it) }
        val available = state.tracks.filter { it.canStartLesson() }.sortedByDescending { it.lastPracticedAt }
        val open = available.asSequence().map(::lesson).firstOrNull { it.facts.openLesson != null }
        if (open != null) return open
        val track = available.firstOrNull { it.lastPracticedAt > 0 }
            ?: available.firstOrNull { it.course.id == state.selectedCourseId }
            ?: available.firstOrNull() ?: state.tracks.firstOrNull() ?: return null
        return lesson(track)
    }

    /** 仅对仍然指向同一课程和同一课节的明确点击开启训练。 */
    fun resolve(state: CoachState, parts: List<String>, day: String, zone: ZoneId): WidgetLesson? {
        val id = parts.firstOrNull() ?: return null
        if (state.tracks.none { it.course.id == id }) return null
        return select(state, id, day, zone)?.takeIf { it.canPractice && it.practiceRoute() == parts }
    }

    /** 选择器包含全部技能，暂停和待审阅的课程仍可打开档案。 */
    fun choices(state: CoachState, day: String, zone: ZoneId) = state.tracks.map { track ->
        WidgetLesson(track, CoachSkillProfile.today(state, track.course.id, day, zone), day)
    }

    /** 桌面点击只保存当前组件选择的课程，不更改训练档案。 */
    fun render(context: Context, id: Int, owner: String, intent: Intent?): RemoteViews {
        val state = CoachRuntime.service(context).state.value
        val prefs = WidgetLinks.prefs(context, WidgetTarget.COACH, id)
        val selected = intent?.takeIf { it.action == "coach.pick" }?.data?.pathSegments?.getOrNull(1)
        if (state.tracks.any { it.course.id == selected }) prefs.edit().putString(COURSE, selected).apply()
        val zone = ZoneId.systemDefault()
        val day = CoachDay.key(System.currentTimeMillis(), zone)
        val lesson = select(state, prefs.getString(COURSE, null), day, zone)
        val courseId = lesson?.track?.course?.id.orEmpty()
        val profile = WidgetLinks.open(context, id, owner, WidgetTarget.COACH, courseId)
        val primary = if (lesson?.canPractice == true) WidgetLinks.open(context, id, owner,
            WidgetTarget.COACH, *lesson.practiceRoute().toTypedArray()) else profile
        return RemoteViews(context.packageName, R.layout.nm_coach_widget).apply {
            setOnClickPendingIntent(R.id.coach_profile, profile)
            setOnClickPendingIntent(R.id.coach_unit, profile)
            setOnClickPendingIntent(R.id.coach_primary, primary)
            setTextViewText(R.id.coach_course, lesson?.track?.course?.title ?: context.getString(R.string.nm_coach_home_library))
            setTextViewText(R.id.coach_unit, unitLabel(context, lesson))
            setTextViewText(R.id.coach_primary, context.getString(actionLabel(lesson)))
            val courses = state.tracks
            setViewVisibility(R.id.coach_next, if (courses.size > 1) View.VISIBLE else View.GONE)
            if (courses.size > 1) {
                setTextViewText(R.id.coach_next, context.getString(R.string.nm_widget_switch_course) + " ▾")
                setOnClickPendingIntent(R.id.coach_next, CoachPickerActivity.open(context, id, owner, courseId))
            }
        }
    }

    private fun actionLabel(lesson: WidgetLesson?): Int = when {
        lesson == null -> R.string.nm_coach_home_add
        !lesson.track.canStartLesson() -> R.string.nm_coach_home_skill
        lesson.facts.state == CoachTodayState.DONE -> R.string.nm_coach_profile_view_result
        lesson.facts.openLesson != null -> R.string.nm_coach_profile_continue
        else -> R.string.nm_coach_profile_start_today
    }

    /** 卡片与选择器使用相同的进度和暂停提示。 */
    fun unitLabel(context: Context, lesson: WidgetLesson?): String {
        val track = lesson?.track ?: return context.getString(R.string.nm_coach_home_add_hint)
        if (track.paused) return context.getString(R.string.nm_coach_home_status_paused)
        val units = track.course.units
        val index = units.indexOfFirst { it.id == lesson.unitId }
        if (!track.canStartLesson() || index < 0) return context.getString(R.string.nm_coach_home_status_review)
        return context.getString(R.string.nm_coach_profile_unit, index + 1, units.size, units[index].title)
    }
}
