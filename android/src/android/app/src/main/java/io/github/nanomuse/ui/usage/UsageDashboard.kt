package io.github.nanomuse.ui.usage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.usage.*
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val dateFormat get() = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private fun count(value: Long) = NumberFormat.getIntegerInstance().format(value)
private fun span(start: LocalDate, end: LocalDate): String = when {
    start == end -> start.format(dateFormat)
    else -> start.format(dateFormat) + " – " + end.format(dateFormat)
}

/** 统一处理读取和重试；切换会话后立刻清空上一个快照。 */
@Composable
internal fun <T : Any> UsageLoader(source: Any, load: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember(source) { mutableIntStateOf(0) }
    var snapshot by remember(source, attempt) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(source, attempt) {
        snapshot = try {
            Result.success(load())
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            Result.failure(error)
        }
    }
    val loaded = snapshot?.getOrNull()
    when {
        loaded != null -> content(loaded)
        snapshot == null -> LoadingUsage()
        else -> Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.nm_tokens_failed))
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.nm_tokens_retry)) }
        }
    }
}

@Composable
private fun LoadingUsage() {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.nm_tokens_loading))
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** 设置和会话共用周期导航、趋势与缓存统计。 */
@Composable
internal fun UsageDashboard(history: UsageHistory, session: Boolean, breakdown: @Composable (UsageReport) -> Unit = {}) {
    var period by rememberSaveable { mutableStateOf(UsagePeriod.ALL) }
    var offset by rememberSaveable { mutableLongStateOf(0L) }
    val today = LocalDate.now()
    val start = period.shift(today, offset)
    val selected = period
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = if (session) 0.dp else 16.dp)) {
        Row(Modifier.fillMaxWidth().clip(CircleShape).background(colors.surfaceContainerHigh)
            .padding(4.dp).selectableGroup()) {
            UsagePeriod.entries.forEach { item ->
                val active = selected == item
                val label = when (item) {
                    UsagePeriod.DAY -> R.string.nm_tokens_period_day
                    UsagePeriod.WEEK -> R.string.nm_tokens_period_week
                    UsagePeriod.MONTH -> R.string.nm_tokens_period_month
                    UsagePeriod.ALL -> R.string.nm_tokens_period_all
                }
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                    .background(if (active) colors.primary else Color.Transparent)
                    .selectable(active, role = Role.Tab) { period = item; offset = 0L },
                    contentAlignment = Alignment.Center) {
                    Text(stringResource(label), style = MaterialTheme.typography.titleSmall,
                        color = if (active) colors.onPrimary else colors.onSurfaceVariant)
                }
            }
        }
        if (selected != UsagePeriod.ALL) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { offset-- }, enabled = history.earliest?.isBefore(start) == true) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.nm_tokens_previous))
                }
                Text(span(start, selected.shift(start, 1).minusDays(1)), Modifier.weight(1f),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = { offset++ }, enabled = offset < 0L) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.nm_tokens_next))
                }
            }
        } else Spacer(Modifier.height(14.dp))
    }
    key(history, selected, start) {
        val report by produceState<UsageReport?>(null) {
            value = withContext(Dispatchers.Default) { history.report(selected, start) }
        }
        val ready = report
        if (ready == null) LoadingUsage() else {
            Column(Modifier.fillMaxWidth().padding(horizontal = if (session) 0.dp else 16.dp)) {
                UsageOverview(ready, session, selected, offset != 0L) { offset = 0L }
            }
            if (ready.samples.isNotEmpty()) breakdown(ready)
        }
    }
}

@Composable
private fun UsageOverview(report: UsageReport, session: Boolean, period: UsagePeriod, past: Boolean, reset: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val sum = report.counts
    val accent = colors.primary
    val output = if (androidx.compose.foundation.isSystemInDarkTheme()) Color(0xFF72DACA) else Color(0xFF008377)
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, RoundedCornerShape(24.dp))
        .padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (session) R.string.nm_tokens_session else R.string.nm_tokens_global),
                modifier = Modifier.weight(1f), style = type.bodySmall, color = colors.onSurfaceVariant)
            if (past) TextButton(onClick = reset) { Text(stringResource(R.string.nm_tokens_current)) }
        }
        if (report.samples.isNotEmpty()) {
            Text(stringResource(R.string.nm_tokens_total), style = type.labelLarge)
            Text(count(sum.total), style = type.headlineLarge, fontWeight = FontWeight.Bold)
            if (period == UsagePeriod.ALL) Text(span(report.first, report.last), style = type.bodySmall)
            if (!session) Text(stringResource(R.string.nm_tokens_period_count, report.days, report.sessions),
                style = type.bodySmall, color = colors.onSurfaceVariant)
            UsageTrend(report.bins, accent, output)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric(Modifier.weight(1f), accent, stringResource(R.string.nm_tokens_cached_input), sum.input)
                Metric(Modifier.weight(1f), output, stringResource(R.string.nm_tokens_output), sum.output)
            }
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = .6f))
            CacheRow(R.string.token_usage_cache_read, count(sum.read))
            CacheRow(R.string.token_usage_cache_write, count(sum.write))
            CacheRow(R.string.nm_tokens_cache, if (sum.input == 0L) "—" else String.format("%.1f%%", 100.0 * sum.read / sum.input))
        } else {
            Text(stringResource(R.string.nm_tokens_empty), Modifier.padding(vertical = 18.dp), style = type.titleMedium)
        }
        if (report.skipped > 0) Text(stringResource(R.string.nm_tokens_skipped, report.skipped),
            color = colors.error, style = type.bodySmall)
    }
}

@Composable
private fun CacheRow(label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun Metric(modifier: Modifier, color: Color, label: String, value: Long) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(9.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
        Text(count(value), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

private fun UsageBin.axisLabel() = hour?.let { String.format("%02d:00", it) }
    ?: first.format(DateTimeFormatter.ofPattern("M/d"))

@Composable
private fun UsageTrend(bins: List<UsageBin>, inputColor: Color, outputColor: Color) {
    if (bins.isEmpty()) return
    val peak = bins.maxOf { it.counts.total }.coerceAtLeast(1L)
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val by = when {
        bins.first().hour != null -> R.string.nm_tokens_by_hour
        bins.first().last != bins.first().first -> R.string.nm_tokens_by_range
        else -> R.string.nm_tokens_by_day
    }
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape).clickable { expanded = !expanded }
        .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(by), Modifier.weight(1f), style = type.labelLarge)
        Text(stringResource(R.string.nm_tokens_details), style = type.labelLarge, color = colors.primary)
        Icon(if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null, tint = colors.primary)
    }
    Row(Modifier.fillMaxWidth().height(88.dp), verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        bins.forEach { bin ->
            val height = (88 * bin.counts.total.toDouble() / peak).toFloat().dp
            Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
                if (bin.counts.total == 0L) {
                    Box(Modifier.widthIn(max = 26.dp).fillMaxWidth().height(2.dp).background(colors.outlineVariant))
                } else {
                    Column(Modifier.widthIn(max = 26.dp).fillMaxWidth().height(maxOf(3.dp, height))
                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))) {
                        if (bin.counts.output > 0) Box(Modifier.weight(bin.counts.output.toFloat()).fillMaxWidth().background(outputColor))
                        if (bin.counts.input > 0) Box(Modifier.weight(bin.counts.input.toFloat()).fillMaxWidth().background(inputColor))
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(0, bins.lastIndex / 2, bins.lastIndex).distinct().forEach { index ->
            Text(bins[index].axisLabel(), style = type.labelSmall, color = colors.onSurfaceVariant)
        }
    }
    if (expanded) {
        bins.filter { it.counts.total > 0 }.forEach { bin ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(if (bin.hour != null) bin.axisLabel() else span(bin.first, bin.last), style = type.labelLarge)
                Text(stringResource(R.string.nm_tokens_chart_info, count(bin.counts.input), count(bin.counts.output)),
                    style = type.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
