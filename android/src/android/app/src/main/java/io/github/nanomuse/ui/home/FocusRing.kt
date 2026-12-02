package io.github.nanomuse.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.focus.FocusStore
import kotlinx.coroutines.delay

/**
 * How far the focus session in progress has come, for the ring around the bar's Focus glyph
 * (docs/design.md): 0 to 1 for a countdown, 1 for a stopwatch (no end to measure against), null
 * when nothing is running or paused. A running session moves the ring once a second.
 */
@Composable
fun rememberFocusRing(): Float? {
    val context = LocalContext.current
    val epoch by AccountData.epoch.collectAsState()
    val store = remember(epoch) { runCatching { FocusStore.get(context) }.getOrNull() } ?: return null
    val rows by remember(store) { store.observe() }.collectAsState(initial = emptyList())
    val active = rows.firstOrNull { it.deletedAt == null && (it.status == "running" || it.status == "paused") }
        ?: return null
    if (active.mode == "stopwatch" || active.targetMs <= 0) return 1f
    var elapsed by remember(active.id) { mutableLongStateOf(FocusStore.elapsed(active, context)) }
    LaunchedEffect(active) {
        elapsed = FocusStore.elapsed(active, context)
        while (active.status == "running") {
            delay(1_000)
            elapsed = FocusStore.elapsed(active, context)
        }
    }
    return (elapsed.toFloat() / active.targetMs).coerceIn(0f, 1f)
}
