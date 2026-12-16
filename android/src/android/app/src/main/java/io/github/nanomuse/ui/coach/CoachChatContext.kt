package io.github.nanomuse.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.coach.CoachRequestState
import io.github.nanomuse.coach.canContinue
import io.github.nanomuse.coach.pendingFeedbackId

/** 上下文由当前聊天的权威专题绑定确定，普通聊天不继承全局课程选择。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CoachChatContext(
    onOpen: (() -> Unit)?,
    request: CoachRequestState? = null,
    chatSessionId: String = "",
    isMainChat: Boolean = false,
    onEndLesson: ((String) -> Unit)? = null,
    onStartLesson: (() -> Unit)? = null,
    isStreaming: Boolean = false,
    onShortcut: ((String, String?, String) -> Unit)? = null,
    hasDraft: Boolean = false,
    isLessonBusy: Boolean = false,
    lessonError: String? = null,
) {
    val state by rememberCoachConversationState()
    val topic = state.topics.singleOrNull { chatSessionId.isNotBlank() && it.chatSessionId == chatSessionId }
    val session = topic?.let { bound ->
        state.sessions.firstOrNull { it.id == bound.activeSessionId && it.topicId == bound.id }
            ?: state.sessions.lastOrNull { it.topicId == bound.id }
    }
    val draft = if (isMainChat && topic == null) state.drafts.lastOrNull { it.status != "activated" } else null
    val relatedRequest = request?.takeIf { current ->
        if (topic != null) session?.id == current.sessionId
        else isMainChat && current.sessionId == null
    }
    if (topic == null && draft == null && relatedRequest?.error == null) return
    var isExpanded by rememberSaveable(chatSessionId, topic?.id) { mutableStateOf(false) }
    val unit = session?.course?.units?.firstOrNull { it.id == session.unitId }
    val track = state.tracks.singleOrNull { it.course.id == topic?.courseId }
    val isBound = topic?.status == "active" && track?.paused == false
    val isCurrent = isBound && session != null && topic.activeSessionId == session.id && session.canContinue(track)
    val canAct = !isStreaming && !isLessonBusy && relatedRequest?.isRunning != true
    val canTeach = isCurrent && session.status == "active" && onShortcut != null
    val feedbackId = session?.pendingFeedbackId()?.takeIf { canTeach }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
            (lessonError ?: relatedRequest?.error)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val titleWidth = maxWidth * 0.38f
                FlowRow(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    if (topic != null || draft != null) TextButton(
                        onClick = { isExpanded = !isExpanded },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(max = titleWidth),
                    ) {
                        Text(unit?.title ?: topic?.title ?: draft?.course?.title ?: stringResource(R.string.nm_coach_explore),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
                        Icon(if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                    }
                    if (onOpen != null && (topic != null || draft != null)) TextButton(onClick = {
                        topic?.let { CoachUi.selectedCourseId.value = it.courseId }
                        CoachUi.open(if (topic != null || draft == null) "results" else "courses")
                        onOpen()
                    }, contentPadding = PaddingValues(horizontal = 6.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.nm_coach_chat_archive))
                    }
                    if (isBound && (!isCurrent || session.status == "paused") && onStartLesson != null) {
                        TextButton(enabled = canAct,
                            onClick = onStartLesson, contentPadding = PaddingValues(horizontal = 6.dp),
                            modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(if (isCurrent) R.string.nm_coach_chat_resume_lesson else R.string.nm_coach_chat_next_lesson))
                        }
                    }
                    if (feedbackId != null && onShortcut != null) {
                        val prompt = stringResource(R.string.nm_coach_chat_resume_feedback)
                        TextButton(enabled = canAct && !hasDraft,
                            onClick = { onShortcut(session.id, feedbackId, prompt) },
                            contentPadding = PaddingValues(horizontal = 6.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(prompt)
                        }
                    } else if (isCurrent && session.status != "paused" && onEndLesson != null) {
                        TextButton(enabled = canAct,
                            onClick = { onEndLesson(session.id) }, contentPadding = PaddingValues(horizontal = 6.dp),
                            modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.nm_coach_chat_end_today))
                        }
                    }
                }
            }
            if (isExpanded) {
                topic?.takeIf { it.title != unit?.title && it.title != session?.course?.title }?.let {
                    Text(it.title, style = MaterialTheme.typography.labelLarge)
                }
                session?.let {
                    Text(it.course.title + "·" + (unit?.title ?: it.unitId),
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(unit?.focus ?: draft?.text.orEmpty(), style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (canTeach && feedbackId == null) {
                    FlowRow {
                        for (label in listOf(R.string.nm_coach_chat_explain, R.string.nm_coach_chat_counterexample,
                            R.string.nm_coach_chat_continue_teaching)) {
                            val prompt = stringResource(label)
                            TextButton(enabled = canAct && !hasDraft,
                                onClick = { onShortcut(session.id, null, prompt) },
                                contentPadding = PaddingValues(horizontal = 6.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(prompt)
                            }
                        }
                    }
                }
            }
            if (isLessonBusy) {
                Text(stringResource(if (isCurrent) R.string.nm_coach_chat_saving else R.string.nm_coach_chat_preparing),
                    style = MaterialTheme.typography.bodySmall)
            } else if (session?.status == "complete") {
                val summary = when {
                    session.lessonSummary?.sourceInvalidated == true -> stringResource(R.string.nm_coach_chat_summary_invalidated)
                    session.summary.isBlank() -> stringResource(R.string.nm_coach_chat_empty_lesson)
                    else -> session.summary
                }
                Text(summary, style = MaterialTheme.typography.bodySmall, maxLines = if (isExpanded) 4 else 2,
                    overflow = TextOverflow.Ellipsis)
            } else if (canTeach && hasDraft && (isExpanded || feedbackId != null)) {
                Text(stringResource(R.string.nm_coach_chat_keep_draft), style = MaterialTheme.typography.bodySmall)
            } else if (feedbackId != null && canAct && relatedRequest?.error == null) {
                Text(stringResource(R.string.nm_coach_chat_feedback_pending), style = MaterialTheme.typography.bodySmall)
            }
            if (session?.assessment != null) {
                Text(stringResource(R.string.nm_coach_chat_independent_check),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
