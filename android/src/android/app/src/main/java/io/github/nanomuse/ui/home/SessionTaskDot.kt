package io.github.nanomuse.ui.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.service.SessionActivityTracker
import com.openminis.app.ui.chat.animationsDisabled

/** 对话右侧显示运行和完成状态，只为正在执行的行创建动画。 */
@Composable
fun SessionTaskDot(sessionId: String) {
    val running by SessionActivityTracker.activeSessions.collectAsState()
    val outcomes by SessionActivityTracker.taskOutcomes.collectAsState()
    val isRunning = sessionId in running
    val isFailed = outcomes[sessionId] == false
    val context = LocalContext.current
    if (!isRunning && sessionId !in outcomes) return
    val description = stringResource(when {
        isRunning -> R.string.nm_task_running
        isFailed -> R.string.nm_task_failed
        else -> R.string.nm_task_completed
    })
    // With system animations off the running dot stays solid instead of pulsing.
    val still = remember { animationsDisabled(context) }
    val alpha = if (isRunning && !still) {
        rememberInfiniteTransition(label = "sessionTask").animateFloat(
            initialValue = 0.25f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "pulse",
        ).value
    } else 1f
    Box(Modifier.padding(end = 8.dp).size(9.dp).graphicsLayer { this.alpha = alpha }
        .background(when { isRunning -> MuseTones.warning; isFailed -> MuseTones.danger; else -> MuseTones.success }, CircleShape)
        .semantics { contentDescription = description })
}
