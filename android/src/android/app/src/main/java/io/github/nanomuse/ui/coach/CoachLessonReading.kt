package io.github.nanomuse.ui.coach

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.coach.CoachBuiltInUnits
import io.github.nanomuse.coach.CoachCourse
import io.github.nanomuse.coach.CoachLessonGuide
import io.github.nanomuse.coach.CoachUnit

/** 展开入口让标题按屏宽换行，读屏同时播报当前状态。 */
@Composable
internal fun ProfileDisclosure(title: String, isExpanded: Boolean, onClick: () -> Unit) {
    val description = stringResource(if (isExpanded) R.string.nm_coach_explanation_expanded
        else R.string.nm_coach_explanation_collapsed)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { stateDescription = description },
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold)
        Icon(if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 仅用核过来源的单元展示教学例子；不在档案里提前展示独立验证题或教练提示。 */
@Composable
internal fun UnitReading(course: CoachCourse, unit: CoachUnit) {
    // 内置课文与讲义同为中文，切换界面语言只改变标签，不能删去课程内容。
    val note = remember(course, unit.id) { CoachLessonGuide.note(course, unit.id) }
    val target = remember(course, unit.id) {
        if (note != null) {
            CoachBuiltInUnits.target(course.builtInSourceId, unit.id, unit.source)
        } else null
    }
    val goal = target?.principle ?: unit.focus
    if (goal.isNotBlank() && goal != unit.title) ReadingLine(R.string.nm_coach_profile_goal, goal)
    if (target != null) ReadingLine(R.string.nm_coach_profile_example, target.scenario)
    if (note != null) {
        ReadingLine(R.string.nm_coach_profile_mechanism, note.mechanism)
        ReadingLine(R.string.nm_coach_profile_boundary, note.boundary)
        ReadingLine(R.string.nm_coach_profile_contrast, note.contrast)
    }
}

/** 预习仅在本地切换展示，绝不通过开始练习或推进命令修改进度。 */
@Composable
internal fun NextUnitPreview(course: CoachCourse, next: CoachUnit) {
    var isExpanded by rememberSaveable(course.id, course.version, next.id) { mutableStateOf(false) }
    var isSourceVisible by rememberSaveable(course.id, course.version, next.id) { mutableStateOf(false) }
    val requester = remember { BringIntoViewRequester() }
    var shouldReveal by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(requester), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ProfileDisclosure(stringResource(R.string.nm_coach_profile_preview_next, next.title), isExpanded) {
            isExpanded = !isExpanded
            shouldReveal = isExpanded
            isSourceVisible = false
        }
        if (isExpanded) UnitReading(course, next)
    }
    if (isExpanded && next.source.isNotBlank()) {
        ProfileDisclosure(stringResource(R.string.nm_coach_source), isSourceVisible) {
            isSourceVisible = !isSourceVisible
        }
        if (isSourceVisible) SelectionContainer { Text(next.source, style = MaterialTheme.typography.bodyMedium) }
    }
    // 只在主动展开时滚到新增内容，恢复页面或从聊天返回时保持原有阅读位置。
    LaunchedEffect(shouldReveal) {
        if (!shouldReveal) return@LaunchedEffect
        withFrameNanos { }
        requester.bringIntoView()
        shouldReveal = false
    }
}

/** 短标签独立成行，给长句和大字号留出整行宽度。 */
@Composable
internal fun ReadingLine(label: Int, body: String) {
    if (body.isBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer { Text(body, style = MaterialTheme.typography.bodyMedium) }
    }
}
