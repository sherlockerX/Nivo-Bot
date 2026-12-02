package io.github.nanomuse.ui.todo

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NextPlan
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.components.SwipeRowAction
import com.openminis.app.ui.components.SwipeRowActions
import io.github.nanomuse.todo.TodoTask
import io.github.nanomuse.ui.home.MuseTones
import java.time.LocalDate

/** The list's sections (docs/design.md): overdue, today, later, no date; completed folds away last. */
internal enum class TodoSection(@StringRes val label: Int) {
    OVERDUE(R.string.nm_todo_section_overdue), TODAY(R.string.nm_todo_section_today),
    LATER(R.string.nm_todo_section_later), NO_DATE(R.string.nm_todo_section_no_date), DONE(R.string.nm_todo_section_done),
}

/** 逾期只看截止日；计划日已到或已过、还没完成的任务算作今天要做的事。 */
internal fun todoSection(task: TodoTask, today: Long): TodoSection {
    if (task.status == "done") return TodoSection.DONE
    val due = task.dueDay
    val scheduled = task.scheduledDay
    return when {
        due != null && due < today -> TodoSection.OVERDUE
        due == today || (scheduled != null && scheduled <= today) -> TodoSection.TODAY
        due != null || scheduled != null -> TodoSection.LATER
        else -> TodoSection.NO_DATE
    }
}

/** 一行筛选chip：全部和三种状态，带真实计数；选中的用墨色，其余surface-2。再点一次取消筛选。 */
@Composable
internal fun TodoFilterChips(tasks: List<TodoTask>, selectedStatus: String?, onSelect: (String?) -> Unit) {
    val counts = remember(tasks) { tasks.groupingBy { it.status }.eachCount() }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TodoFilterChip(stringResource(R.string.nm_todo_filter_all), tasks.size, selectedStatus == null) { onSelect(null) }
        listOf("todo", "in_progress", "done").forEach { status ->
            TodoFilterChip(todoStatusLabel(status), counts[status] ?: 0, selectedStatus == status) {
                onSelect(if (selectedStatus == status) null else status)
            }
        }
    }
}

@Composable
private fun TodoFilterChip(label: String, count: Int, isSelected: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = if (isSelected) MuseTones.ink else MuseTones.surface2,
        contentColor = if (isSelected) MuseTones.onInk else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { selected = isSelected }) {
        Row(Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            Text(count.toString(), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = LocalContentColor.current.copy(alpha = .7f))
        }
    }
}

/** A section's title and count; the completed section folds and unfolds from here. */
@Composable
internal fun TodoSectionHeader(section: TodoSection, count: Int, isFolded: Boolean? = null, onToggle: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp).clip(RoundedCornerShape(8.dp))
        .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
        .heightIn(min = 36.dp).padding(horizontal = 4.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(section.label), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            color = if (section == TodoSection.OVERDUE) MuseTones.danger else MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(8.dp))
        Text(count.toString(), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MuseTones.muted)
        Spacer(Modifier.weight(1f))
        if (isFolded != null) Icon(if (isFolded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, null,
            Modifier.size(20.dp), tint = MuseTones.muted)
    }
}

/** Rows of one section share a surface-2 card: the first rounds the top, the last the bottom. */
internal fun todoRowShape(index: Int, count: Int): Shape {
    val top = if (index == 0) 16.dp else 0.dp
    val bottom = if (index == count - 1) 16.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/**
 * A task as a list row (docs/design.md): the status button, the title with one muted line of
 * date and group, the timer that opens the focus tab with this task chosen. Swiping left shows
 * done (or reopen), tomorrow and delete; every one of them is also in the task's sheet.
 */
@Composable
internal fun TodoListRow(task: TodoTask, shape: Shape, isLast: Boolean, isBusy: Boolean, onOpen: (TodoTask) -> Unit,
    onToggle: () -> Unit, onFocus: (TodoTask) -> Unit, onPostpone: () -> Unit, onDelete: () -> Unit) {
    val isDone = task.status == "done"
    val today = LocalDate.now().toEpochDay()
    val isOverdue = !isDone && task.dueDay?.let { it < today } == true
    val actions = listOfNotNull(
        SwipeRowAction(stringResource(if (isDone) R.string.nm_todo_not_started else R.string.nm_todo_confirm_done),
            if (isDone) Icons.AutoMirrored.Outlined.Undo else Icons.Outlined.CheckCircle, MuseTones.ink, MuseTones.onInk, onToggle),
        if (isDone) null else SwipeRowAction(stringResource(R.string.nm_todo_postpone), Icons.AutoMirrored.Outlined.NextPlan,
            MuseTones.action, Color.White, onPostpone),
        SwipeRowAction(stringResource(R.string.nm_todo_delete), Icons.Outlined.DeleteOutline, MuseTones.danger, Color.White, onDelete),
    )
    SwipeRowActions(actions, Modifier.fillMaxWidth().clip(shape), actionWidth = 76.dp, rowColor = MuseTones.surface2) {
        Column(Modifier.background(MuseTones.surface2)) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(task) }.padding(start = 2.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggle, enabled = !isBusy, modifier = Modifier.size(48.dp)) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(when (task.status) {
                        "done" -> Icons.Outlined.CheckCircle
                        "in_progress" -> Icons.Outlined.Timelapse
                        else -> Icons.Outlined.RadioButtonUnchecked
                    }, stringResource(if (isDone) R.string.nm_todo_not_started else R.string.nm_todo_confirm_done) + ": " + task.title,
                        Modifier.size(22.dp), tint = todoStatusColor(task.status))
                }
                Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(task.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (isDone) MuseTones.muted else MaterialTheme.colorScheme.onSurface,
                        textDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None)
                    val date = task.dueDay ?: task.scheduledDay
                    val meta = listOfNotNull(
                        date?.let { stringResource(if (task.dueDay != null) R.string.nm_todo_due_value else R.string.nm_todo_scheduled_value, todoDate(it)) },
                        task.groupName.takeIf { it.isNotBlank() },
                        if (task.status == "in_progress") todoStatusLabel(task.status) else null,
                    )
                    if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                        color = if (isOverdue) MuseTones.danger else MuseTones.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (task.isImportant || task.isUrgent) Icon(Icons.Outlined.Flag,
                    listOfNotNull(stringResource(R.string.nm_todo_important).takeIf { task.isImportant },
                        stringResource(R.string.nm_todo_urgent).takeIf { task.isUrgent }).joinToString(", "),
                    Modifier.size(17.dp), tint = if (task.isUrgent) MuseTones.danger else MuseTones.action)
                // 未完成的任务一键去专注，专注页自动选中这一项。
                if (!isDone) IconButton(onClick = { onFocus(task) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Timer, stringResource(R.string.nm_focus_for_task) + ": " + task.title, Modifier.size(21.dp),
                        tint = MuseTones.action)
                }
            }
            if (!isLast) HorizontalDivider(Modifier.padding(start = 50.dp), color = MuseTones.hairline)
        }
    }
}

/**
 * The quick-add field above the bar, the same pill as the chat composer: details on the left, the
 * ink "+" on the right once there is text. Enter saves and keeps the keyboard up for the next one.
 */
@Composable
internal fun TodoQuickComposer(title: String, onTitle: (String) -> Unit, isAdding: Boolean,
    onAdd: () -> Unit, onDetails: () -> Unit) {
    val textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    Surface(shape = RoundedCornerShape(26.dp), color = MuseTones.bubble,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDetails, enabled = !isAdding) {
                Icon(Icons.Outlined.Tune, stringResource(R.string.nm_todo_add_details), Modifier.size(20.dp), tint = MuseTones.muted)
            }
            // 保存期间只读而不禁用：禁用会让输入框失去焦点，键盘随之收起。
            BasicTextField(title, onTitle, Modifier.weight(1f).padding(vertical = 12.dp), readOnly = isAdding, maxLines = 3,
                textStyle = textStyle, cursorBrush = SolidColor(MuseTones.action),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (title.isNotBlank() && !isAdding) onAdd() }),
                decorationBox = { field ->
                    Box {
                        if (title.isEmpty()) Text(stringResource(R.string.nm_todo_quick_add), style = textStyle, color = MuseTones.muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            if (title.isNotBlank() || isAdding) IconButton(onClick = onAdd, enabled = !isAdding) {
                Box(Modifier.size(36.dp).background(MuseTones.ink, CircleShape), contentAlignment = Alignment.Center) {
                    if (isAdding) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MuseTones.onInk)
                    else Icon(Icons.Outlined.Add, stringResource(R.string.nm_todo_add), Modifier.size(20.dp), tint = MuseTones.onInk)
                }
            } else Spacer(Modifier.width(12.dp))
        }
    }
}
