package io.github.nanomuse.ui.coach

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.openminis.app.R
import io.github.nanomuse.coach.CoachEvidence
import io.github.nanomuse.coach.CoachSession
import io.github.nanomuse.coach.CoachSkillProfile
import io.github.nanomuse.coach.CoachState
import io.github.nanomuse.coach.CoachTeachingProtocol
import io.github.nanomuse.coach.CoachTurn
import io.github.nanomuse.coach.CoachTrack

/** 本节只展示可追溯的作答；跨节积累只用于指出本单元还有哪些证据不足。 */
@Composable
internal fun LessonResult(state: CoachState, lesson: CoachSession, onOpenConversation: (String, String?) -> Unit) {
    val attempts = remember(lesson) {
        lesson.turns.filter { it.role == "user" && it.purpose == "attempt" && !it.sourceInvalidated }
    }
    val verified = remember(state, lesson) {
        lesson.evidence.mapNotNull { evidence ->
            validTurn(state, lesson, evidence)?.let { turn -> turn to evidence }
        }.maxByOrNull { it.first.createdAt }
    }
    val latest = verified?.first ?: attempts.lastOrNull()
    if (attempts.isNotEmpty()) {
        Text(stringResource(R.string.nm_coach_profile_attempts, attempts.size),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (latest == null) {
        Text(stringResource(R.string.nm_coach_profile_no_attempt), style = MaterialTheme.typography.bodyMedium)
    } else {
        val first = attempts.firstOrNull { it.dimension == latest.dimension }
        if (first != null && first.id != latest.id && latest.purpose == "attempt" && latest.dimension.isNotBlank()) {
            AnswerExcerpt(lesson, first, stringResource(R.string.nm_coach_profile_first_attempt), null, onOpenConversation)
        }
        AnswerExcerpt(lesson, latest, resultLabel(latest, verified?.second), verified?.second, onOpenConversation)
    }
    PendingChecks(state, lesson)
}

/** 评分必须能指回未失效的原话和题目；延迟复核还要满足时间及前次作答要求。 */
private fun validTurn(state: CoachState, lesson: CoachSession, evidence: CoachEvidence): CoachTurn? {
    if (!evidence.met || evidence.disputed) return null
    if (runCatching { CoachTeachingProtocol.validateEvidence(lesson, evidence) }.isFailure) return null
    val turn = lesson.turns.singleOrNull { it.id == evidence.turnId } ?: return null
    if (turn.reviewKind == "delayed" && !CoachTeachingProtocol.isValidDelayedReview(state, lesson, turn)) return null
    return turn
}

/** 现实行动始终标为自述，未通过核对的无提示回答也不写成已独立完成。 */
@Composable
private fun resultLabel(turn: CoachTurn, evidence: CoachEvidence?): String {
    if (turn.context == "reported_real") return stringResource(R.string.nm_coach_profile_context_real)
    if (turn.support == "hinted") return stringResource(R.string.nm_coach_profile_hint_attempt)
    if (evidence == null) return stringResource(R.string.nm_coach_profile_last_attempt)
    val dimension = when (turn.dimension) {
        "understanding" -> R.string.nm_coach_profile_dim_understanding
        "application" -> R.string.nm_coach_profile_dim_application
        else -> return stringResource(R.string.nm_coach_profile_last_attempt)
    }
    return stringResource(if (turn.reviewKind == "delayed") R.string.nm_coach_profile_revisit
        else R.string.nm_coach_profile_independent, stringResource(dimension))
}

/** 首屏摘录不改写原话，长内容可以通过消息定位阅读全文。 */
@Composable
private fun AnswerExcerpt(lesson: CoachSession, turn: CoachTurn, label: String, evidence: CoachEvidence?,
    onOpenConversation: (String, String?) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    SelectionContainer {
        Text(evidence?.quote ?: turn.text, style = MaterialTheme.typography.bodyLarge,
            maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
    if (evidence != null) Text(evidence.reason, style = MaterialTheme.typography.bodyMedium,
        maxLines = 4, overflow = TextOverflow.Ellipsis)
    SourceMessageLink(lesson.chatSessionId, turn.originMessageId, onOpenConversation)
}

/** 同一专题会跨单元使用，必须用本课单元号统计待验证项。 */
@Composable
private fun PendingChecks(state: CoachState, lesson: CoachSession) {
    val progress = remember(state, lesson.topicId, lesson.unitId) {
        runCatching { CoachTeachingProtocol.progress(state, lesson.topicId, lesson.unitId) }.getOrNull()
    } ?: return
    val labels = listOfNotNull(
        R.string.nm_coach_profile_dim_understanding.takeUnless { progress.hasUnderstanding },
        R.string.nm_coach_profile_dim_application.takeUnless { progress.hasApplication },
        R.string.nm_coach_profile_dim_delayed.takeUnless { progress.hasDelayedReview },
    )
    if (labels.isEmpty()) return
    val names = labels.map { stringResource(it) }.joinToString("·")
    Text(stringResource(R.string.nm_coach_profile_pending, names), style = MaterialTheme.typography.bodyMedium)
}

/** 部分应用已有依据时，只列出同一单元仍缺少有效报告的现实行动。 */
@Composable
internal fun PendingPractice(state: CoachState, track: CoachTrack) {
    val pending = remember(state, track) {
        val topic = CoachSkillProfile.topic(state, track.course.id)
        val lessons = CoachSkillProfile.lessons(state, track.course.id).filter {
            it.unitId == track.currentUnitId && it.topicId == topic?.id
        }
        val criteria = track.course.units.singleOrNull { it.id == track.currentUnitId }?.criteria.orEmpty()
        val confirmed = lessons.flatMap { lesson ->
            lesson.evidence.filter { validTurn(state, lesson, it) != null }.map { it.criterionId }
        }.toSet()
        criteria.filter { it.requiresRealAction && it.id !in confirmed }
    }
    pending.forEach { ReadingLine(R.string.nm_coach_profile_real_task, it.description) }
}
