package io.github.nanomuse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.ui.home.HomeBus
import io.github.nanomuse.ui.home.HomeTab
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.home.rememberActiveGoalCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import java.time.LocalDate
import java.time.LocalTime

private data class StartPoint(val icon: ImageVector, val label: String, val tab: HomeTab, val courseId: String? = null)

/**
 * The main chat before its first message (docs/design.md): a greeting for the time of day and at
 * most three places to start, taken from today's tasks, the goals in progress, the coach and the
 * 碎片 page; each opens its tab. "All ideas" under them opens the ideas page.
 */
@Composable
fun ChatEmptyState(onOpenIdeas: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val accountEpoch by AccountData.epoch.collectAsState()
    val operation = remember(accountEpoch) { runCatching { AccountData.captureOperation() }.getOrNull() }
    val course by produceState<io.github.nanomuse.coach.CoachTrack?>(null, accountEpoch) {
        value = null
        try {
            val service = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.nanomuse.coach.CoachRuntime.service(context.applicationContext)
            }
            service.state.collect { state ->
                if (operation?.isCurrent() == true) value = state.tracks.filter { !it.paused }.maxByOrNull { it.lastPracticedAt }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { value = null }
    }
    val hour = remember { LocalTime.now().hour }
    val greeting = stringResource(when (hour) {
        in 5..11 -> R.string.nm_empty_morning
        in 12..17 -> R.string.nm_empty_afternoon
        else -> R.string.nm_empty_evening
    })
    val todayCount = rememberTodayTaskCount()
    val goalCount = rememberActiveGoalCount()
    val points = buildList {
        if (todayCount > 0) add(StartPoint(HomeTab.TODO.icon, pluralStringResource(R.plurals.nm_empty_todos, todayCount, todayCount), HomeTab.TODO))
        if (goalCount > 0) add(StartPoint(HomeTab.GOALS.icon, pluralStringResource(R.plurals.nm_empty_goals, goalCount, goalCount), HomeTab.GOALS))
        add(StartPoint(HomeTab.FEED.icon,
            course?.let { stringResource(R.string.nm_empty_coach_course, it.course.title) } ?: stringResource(HomeTab.FEED.label),
            HomeTab.FEED, course?.course?.id))
        add(StartPoint(HomeTab.MOSAIC.icon, stringResource(R.string.nm_empty_mosaic), HomeTab.MOSAIC))
    }.take(3)
    // The list already insets its rows; the greeting and the cards share the bubbles' and the
    // composer's edges instead of a second inset of their own.
    Column(
        modifier.fillMaxWidth().padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(greeting, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.nm_empty_sub), style = MaterialTheme.typography.bodyMedium, color = MuseTones.muted)
        Spacer(Modifier.size(2.dp))
        points.forEach { point ->
            Surface(
                onClick = {
                    if (operation?.isCurrent() == true) {
                        point.courseId?.let { io.github.nanomuse.ui.coach.CoachUi.openSkill(context, it) }
                        HomeBus.showTab(point.tab)
                    }
                },
                shape = RoundedCornerShape(16.dp),
                color = MuseTones.surface2,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(point.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MuseTones.muted)
                    Spacer(Modifier.width(12.dp))
                    Text(point.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MuseTones.muted)
                }
            }
        }
        // Shifted by the button's own 12dp padding so its words start on the cards' edge.
        TextButton(onClick = onOpenIdeas, modifier = Modifier.offset(x = (-12).dp)) { Text(stringResource(R.string.nm_empty_all_ideas) + " ›", color = MuseTones.action) }
    }
}

/** Open tasks planned or due today or earlier, for the "tasks for today" start point. */
@Composable
private fun rememberTodayTaskCount(): Int {
    val context = LocalContext.current
    val epoch by AccountData.epoch.collectAsState()
    val store = remember(epoch) { runCatching { TodoStore.get(context) }.getOrNull() } ?: return 0
    val tasks by remember(store) {
        store.observeTasks().catch { if (it is CancellationException) throw it; emit(emptyList()) }
    }.collectAsState(emptyList())
    val today = LocalDate.now().toEpochDay()
    return tasks.count { task ->
        task.status != "done" && listOfNotNull(task.dueDay, task.scheduledDay).any { it <= today }
    }
}
