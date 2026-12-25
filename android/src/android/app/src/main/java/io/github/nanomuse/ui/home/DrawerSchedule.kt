package io.github.nanomuse.ui.home

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.scheduled.ScheduledTaskStore
import io.github.nanomuse.account.AccountData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** 旁聊系统组的管理与新建入口；空组只提供这两项操作。 */
internal data class DrawerScheduleActions(val showing: Boolean, val compact: Boolean,
    val onOpen: () -> Unit, val onNew: () -> Unit)

/** 点击组名折叠任务对话，时钟进入管理，加号创建计划。 */
@Composable
internal fun DrawerSchedule(actions: DrawerScheduleActions, count: Int, expanded: Boolean, toggle: () -> Unit) {
    val (showing, compact, onOpen, onNew) = actions
    val title = stringResource(R.string.scheduled_tasks_title)
    val summary = if (showing && !compact) rememberScheduleSummary() else null
    val clickLabel = if (count == 0) title else stringResource(if (expanded) R.string.group_collapse else R.string.group_expand)
    Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth()
        .clip(RoundedCornerShape(24.dp)).background(MuseTones.surface2),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = if (count == 0) onOpen else toggle)
            .padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val icon = when {
                count == 0 -> Icons.Outlined.Schedule
                expanded -> Icons.Filled.KeyboardArrowDown
                else -> Icons.AutoMirrored.Filled.KeyboardArrowRight
            }
            Icon(icon, null, Modifier.size(20.dp), tint = MuseTones.ink)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge,
                    color = MuseTones.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compact) Text(scheduleCaption(summary, hasHistory = count > 0), style = MaterialTheme.typography.bodySmall,
                    color = MuseTones.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (count > 0) Text(count.toString(), style = MaterialTheme.typography.labelLarge, color = MuseTones.ink)
        }
        if (count > 0) IconButton(onClick = onOpen, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Outlined.Schedule, title, Modifier.size(20.dp), tint = MuseTones.ink)
        }
        IconButton(onClick = onNew, modifier = Modifier.padding(end = 4.dp).size(48.dp)) {
            Icon(Icons.Outlined.Add, stringResource(R.string.scheduled_task_new),
                Modifier.background(MuseTones.surface, CircleShape).padding(6.dp).size(20.dp), tint = MuseTones.ink)
        }
    }
}

/** 仅抽屉可见时订阅；账号变更后丢弃旧摘要，时间跨过计划点时再计算。 */
@Composable
private fun rememberScheduleSummary(): ScheduleSummary? {
    val context = LocalContext.current.applicationContext
    val epoch by AccountData.epoch.collectAsState()
    return key(epoch) {
        produceState<ScheduleSummary?>(null, context) {
            val store = withContext(Dispatchers.IO) { ScheduledTaskStore(context) }
            store.observe().flowOn(Dispatchers.IO).collectLatest { tasks ->
                do {
                    val now = System.currentTimeMillis()
                    val result = withContext(Dispatchers.Default) { scheduleSummary(tasks, now) }
                    value = result
                    val trigger = result.nextTime ?: break
                    delay((trigger - now + 1).coerceIn(1L, 60_000L))
                } while (true)
            }
        }.value
    }
}

@Composable
private fun scheduleCaption(summary: ScheduleSummary?, hasHistory: Boolean): String {
    if (summary == null) return ""
    // 删除计划不会删除历史对话，空计划时仍应说明下方的记录来自哪里。
    if (summary.total == 0) return stringResource(
        if (hasHistory) R.string.nm_drawer_schedule_history else R.string.nm_drawer_schedule_empty,
    )
    val next = summary.nextTime ?: return stringResource(R.string.enabled) + " · " + summary.enabled + "/" + summary.total
    val flags = DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH or
        (if (DateUtils.isToday(next)) 0 else DateUtils.FORMAT_SHOW_DATE)
    val time = DateUtils.formatDateTime(LocalContext.current, next, flags)
    return listOfNotNull(time, summary.label?.takeIf { it.isNotBlank() }).joinToString(" · ")
}
