package io.github.nanomuse.ui.hands

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.HandsOperator
import io.github.nanomuse.hands.HandsRuns
import io.github.nanomuse.hands.HandsTaskSnapshot
import io.github.nanomuse.hands.HandsTaskState
import io.github.nanomuse.hands.vscreen.ScreenRuntime
import io.github.nanomuse.hands.vscreen.VirtualScreenController
import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 页面仅保留控制状态，避免停止后残留上次接管状态。 */
private data class PreviewFrame(
    val control: ScreenControl? = null,
    val failure: String? = null,
    val hasReducedThermalWork: Boolean = false,
)

/** 原页面中的任务控制，真实接管与AI控制使用不同入口。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandsScreenControls() {
    val controller by ScreenRuntime.screen.collectAsState()
    val latestTask by HandsTaskState.snapshot.collectAsState()
    val isActive by Hands.active.collectAsState()
    val task = latestTask?.takeIf { controller == null || controller?.runId == it.runId }
    val frame by rememberControlState(controller)
    val isHuman = frame.control == ScreenControl.HUMAN_TAKEOVER
    val isPaused = frame.control == ScreenControl.PAUSED || task?.status == "paused"
    val scope = rememberCoroutineScope()
    var isSending by remember(controller?.runId, task?.runId) { mutableStateOf(false) }
    var error by remember(controller?.runId, task?.runId) { mutableStateOf<String?>(null) }
    var answer by remember(task?.runId, task?.question) { mutableStateOf("") }
    var manualText by remember(controller?.runId) { mutableStateOf("") }
    val hasTask = isActive && task != null
    val hasControl = controller != null || hasTask

    fun perform(operation: () -> Unit) {
        if (isSending) return
        scope.launch {
            isSending = true
            error = null
            try { withContext(Dispatchers.IO) { operation() } }
            catch (problem: Exception) {
                if (problem is CancellationException) throw problem
                error = problem.message ?: problem.javaClass.simpleName
            } finally { isSending = false }
        }
    }

    fun control(action: String, response: String? = null) {
        val expectedController = controller
        val expectedTask = task?.takeIf { hasTask }
        perform {
            if (expectedTask != null) HandsRuns.control(expectedTask.runId, action, response)
            else if (expectedController != null) {
                check(ScreenRuntime.current() === expectedController) { "RUN_NOT_ACTIVE" }
                when (action) {
                    "pause" -> expectedController.pause()
                    "resume" -> expectedController.resumeByHuman()
                    "takeover" -> expectedController.takeOverByHuman()
                    "stop" -> ScreenRuntime.release(expectedController.runId)
                }
            }
        }
    }

    fun manual(operation: (VirtualScreenController, Long) -> Unit) {
        val expected = controller
        // 固定真实触发时的控制权，排队期间交还再接管也不能让旧手势获得新权限。
        val expectedEpoch = expected?.controlEpoch ?: 0L
        perform {
            val current = expected ?: error("RUN_NOT_ACTIVE")
            check(ScreenRuntime.current() === current && current.control == ScreenControl.HUMAN_TAKEOVER) { "CONTROL_CHANGED" }
            operation(current, expectedEpoch)
        }
    }

    SettingsSection(header = stringResource(R.string.nm_screen_current)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(handsStatusLabel(task, frame.control)), style = MaterialTheme.typography.titleMedium)
            task?.takeIf { it.step > 0 }?.let { Text(stringResource(R.string.nm_screen_step, it.step),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            taskText(task)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            (error ?: frame.failure?.takeIf { isPaused } ?: taskProblem(task))?.let { HandsProblemText(it) }
            if (frame.hasReducedThermalWork && !isPaused) {
                Text(stringResource(R.string.nm_screen_thermal_reduced),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (hasControl) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isPaused || isHuman) {
                        Button(onClick = { control("resume") }, enabled = !isSending && task?.question == null) {
                            Text(stringResource(if (isHuman) R.string.nm_screen_return else R.string.nm_screen_resume))
                        }
                    } else {
                        TextButton(onClick = { control("pause") }, enabled = !isSending) { Text(stringResource(R.string.nm_screen_pause)) }
                    }
                    if (!isHuman && controller != null) TextButton(onClick = { control("takeover") }, enabled = !isSending) {
                        Text(stringResource(R.string.nm_screen_takeover))
                    }
                    TextButton(onClick = { control("stop") }, enabled = !isSending) {
                        Text(stringResource(R.string.nm_screen_stop), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            task?.question?.let { question ->
                Text(question, style = MaterialTheme.typography.bodyLarge)
                OutlinedTextField(value = answer, onValueChange = { answer = it.take(4_000) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.nm_screen_answer)) }, minLines = 2, maxLines = 5)
                Button(onClick = { control("resume", answer) }, enabled = hasTask && !isSending && answer.isNotBlank()) {
                    Text(stringResource(R.string.nm_screen_answer_continue))
                }
            }
        }
        Text(stringResource(R.string.nm_screen_floating_detail), modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (isHuman) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nm_screen_preview_hint), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { manual { screen, epoch -> screen.humanKey(4, expectedEpoch = epoch) } }, enabled = !isSending) {
                        Text(stringResource(R.string.nm_screen_back))
                    }
                    TextButton(onClick = { manual { screen, epoch -> screen.humanKey(66, expectedEpoch = epoch) } }, enabled = !isSending) {
                        Text(stringResource(R.string.nm_screen_enter))
                    }
                }
                OutlinedTextField(value = manualText, onValueChange = { manualText = it.take(16_384) },
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nm_screen_manual_text)) }, maxLines = 4)
                Button(onClick = { val text = manualText; manual { screen, epoch -> screen.humanText(text, expectedEpoch = epoch) } },
                    enabled = !isSending && manualText.isNotEmpty()) {
                    Text(stringResource(R.string.nm_screen_send_text))
                }
            }
        }
    }
}

/** 页面仅观察任务状态，小窗独立管理图像刷新，避免页面离开时关闭小窗画面。 */
@Composable
private fun rememberControlState(controller: VirtualScreenController?): State<PreviewFrame> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(PreviewFrame(control = controller?.control), controller, lifecycle) {
        value = PreviewFrame(control = controller?.control)
        val current = controller ?: return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                value = PreviewFrame(current.control, current.failure, current.hasReducedThermalWork)
                delay(250)
            }
        }
    }
}

/** 设置页与小窗共用状态文案，等待回答不能误显示为正在操作。 */
internal fun handsStatusLabel(task: HandsTaskSnapshot?, control: ScreenControl?): Int = when {
    control == ScreenControl.HUMAN_TAKEOVER -> R.string.nm_screen_status_takeover
    task?.question != null -> R.string.nm_screen_status_waiting
    control == ScreenControl.PAUSED -> R.string.nm_screen_status_paused
    else -> when (task?.status) {
        "preparing" -> R.string.nm_screen_status_preparing
        "human" -> R.string.nm_screen_status_takeover
        "paused" -> R.string.nm_screen_status_paused
        "needs_user", "waiting_user" -> R.string.nm_screen_status_waiting
        "done" -> R.string.nm_screen_status_done
        "stopped" -> R.string.nm_screen_status_stopped
        "failed", "focus_locked", "infeasible" -> R.string.nm_screen_status_failed
        null -> if (control == null) R.string.nm_screen_status_idle else R.string.nm_screen_status_running
        else -> R.string.nm_screen_status_running
    }
}

private fun taskText(task: HandsTaskSnapshot?): String? = HandsErrorText.completedAnswer(
    task?.status, (task?.result?.outcome as? HandsOperator.Outcome.Done)?.answer)

private fun taskProblem(task: HandsTaskSnapshot?): String? {
    if (task == null || task.status in setOf("done", "stopped") || task.question != null) return null
    return when (val outcome = task.result?.outcome) {
        is HandsOperator.Outcome.Infeasible -> outcome.message
        is HandsOperator.Outcome.Failed -> outcome.message
        is HandsOperator.Outcome.FocusLocked -> "focus_locked"
        else -> task.message.takeIf {
            task.status in setOf("failed", "infeasible", "focus_locked") ||
                (task.status == "paused" && HandsErrorText.code(it) != null)
        }
    }
}

/** 常见阻塞使用完整处理提示，调试代码只有用户展开后才显示。 */
@Composable
internal fun HandsProblemText(message: String) {
    val code = remember(message) { HandsErrorText.code(message) }
    var showDetails by remember(message) { mutableStateOf(false) }
    val resource = when (HandsErrorText.kind(message)) {
        HandsErrorKind.APP_WITH_USER -> R.string.nm_screen_problem_app_with_user
        HandsErrorKind.SHIZUKU -> R.string.nm_screen_problem_shizuku
        HandsErrorKind.SERVICE_START -> R.string.nm_screen_problem_service_start
        HandsErrorKind.SCREEN_OFF -> R.string.nm_screen_problem_screen_off
        HandsErrorKind.THERMAL -> R.string.nm_screen_problem_thermal
        HandsErrorKind.THERMAL_UNAVAILABLE -> R.string.nm_screen_problem_thermal_unavailable
        HandsErrorKind.APP_AUTHORIZATION -> R.string.nm_screen_problem_authorization
        HandsErrorKind.UNSUPPORTED -> R.string.nm_screen_problem_unsupported
        HandsErrorKind.USER_ACTION -> R.string.nm_screen_problem_user_action
        HandsErrorKind.FOCUS_LOCKED -> R.string.nm_screen_problem_focus_locked
        HandsErrorKind.GENERIC -> R.string.nm_screen_problem_generic
    }
    Text(stringResource(resource), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium)
    if (code != null) {
        TextButton(onClick = { showDetails = !showDetails }) { Text(stringResource(R.string.nm_screen_error_details)) }
        if (showDetails) Text(code, style = MaterialTheme.typography.labelSmall)
    }
}
