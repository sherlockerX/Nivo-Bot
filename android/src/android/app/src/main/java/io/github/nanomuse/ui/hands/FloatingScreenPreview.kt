package io.github.nanomuse.ui.hands

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.openminis.app.R
import com.openminis.app.logging.AppLogger
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.HandsRuns
import io.github.nanomuse.hands.HandsTaskState
import io.github.nanomuse.hands.vscreen.ScreenRuntime
import io.github.nanomuse.hands.vscreen.VirtualScreenController
import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 前台服务拥有预览生命周期，离开设置页、返回聊天都不会关闭画面。 */
class FloatingScreenPreview(private val context: Context, private val runId: String) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val account = AccountData.captureOperation()
    private val state = FloatingPreviewState()
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val window = FloatingPreviewWindow(context, state, object : FloatingPreviewActions {
        override fun epoch(): Long = ScreenRuntime.current()?.takeIf { it.runId == runId }?.controlEpoch ?: -1
        override fun control(action: String) = performControl(action)
        override fun gesture(start: PreviewPoint, end: PreviewPoint, durationMs: Long, epoch: Long, isSwipe: Boolean) {
            perform { screen ->
                if (isSwipe) screen.humanSwipe(start.x, start.y, end.x, end.y, durationMs, expectedEpoch = epoch)
                else screen.humanTap(start.x, start.y, expectedEpoch = epoch)
            }
        }
    })
    @Volatile private var isClosed = false
    private var isBusy = false
    private var problem: String? = null
    private var invalidation: AutoCloseable? = null

    /** 绑定同一前台任务，迟到的旧服务不能展示后来任务的画面。 */
    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        invalidation = account.onInvalidated { Handler(Looper.getMainLooper()).post { close() } }
        scope.launch {
            ScreenRuntime.screen.collectLatest { screen ->
                hide(screen = null)
                state.bind(screen?.runId?.takeIf { it == runId })
                if (screen == null || screen.runId != runId || !account.isCurrent()) return@collectLatest
                try { refresh(screen) } finally { screen.setPreviewVisible(false); hide(screen = null) }
            }
        }
    }

    private fun canShow(screen: VirtualScreenController): Boolean = !isClosed && account.isCurrent() &&
        ScreenRuntime.screen.value === screen && screen.control != ScreenControl.STOPPED &&
        Settings.canDrawOverlays(context) && power.isInteractive && !keyguard.isKeyguardLocked

    private suspend fun refresh(screen: VirtualScreenController) {
        var lastFrameAt = 0L
        while (scope.isActive && !isClosed) {
            if (!canShow(screen)) {
                hide(screen)
                delay(250)
                continue
            }
            try {
                val keyboardBounds = withContext(Dispatchers.IO) { FloatingPreviewKeyboard.bounds() }
                if (!canShow(screen)) { hide(screen); continue }
                window.show(keyboardBounds)
                val isVisible = window.isExpanded
                screen.setPreviewVisible(isVisible)
                updateStatus(screen)
                if (isVisible && SystemClock.elapsedRealtime() - lastFrameAt >= screen.previewIntervalMs) {
                    copyFrame(screen)
                    lastFrameAt = SystemClock.elapsedRealtime()
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (problem != failure.message) AppLogger.warning("FloatingPreview", "window unavailable: ${failure.javaClass.simpleName}")
                problem = failure.message
                hide(screen)
            }
            delay(250)
        }
    }

    private suspend fun copyFrame(screen: VirtualScreenController) {
        val token = state.token()
        var pending: Bitmap? = null
        try {
            // Bitmap复制无法中断；用独立所有权接住取消后的结果，避免丢失资源或重新显示。
            withContext(NonCancellable + Dispatchers.IO) { pending = screen.preview() }
            val bitmap = pending ?: return
            if (canShow(screen) && window.isExpanded && state.accepts(token)) {
                window.display(bitmap)
                pending = null
            }
        } finally { pending?.recycle() }
    }

    private fun updateStatus(screen: VirtualScreenController) {
        val task = HandsTaskState.snapshot.value?.takeIf { it.runId == runId }
        val text = when {
            problem != null -> context.getString(R.string.nm_screen_status_failed)
            task?.question != null -> context.getString(R.string.nm_screen_floating_answer)
            screen.hasReducedThermalWork -> context.getString(R.string.nm_screen_thermal_reduced)
            else -> context.getString(handsStatusLabel(task, screen.control))
        }
        window.update(screen.control, text, isBusy, task?.question != null)
    }

    private fun performControl(action: String) {
        if (action == "stop") {
            // 停止立即撤销当前run，不等待上一项UI动作，也不借用新的控制器。
            if (account.isCurrent() && !isClosed) HandsRuns.stop(runId)
            close()
            return
        }
        perform { screen ->
            if (HandsRuns.currentRunId() == runId && Hands.active.value) HandsRuns.control(runId, action)
            else when (action) {
                "pause" -> screen.pause()
                "resume" -> screen.resumeByHuman()
                "takeover" -> screen.takeOverByHuman()
            }
        }
    }

    private fun perform(operation: (VirtualScreenController) -> Unit) {
        if (isBusy || isClosed) return
        val expected = ScreenRuntime.screen.value?.takeIf { it.runId == runId } ?: return
        if (!canShow(expected)) return
        isBusy = true
        problem = null
        updateStatus(expected)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    account.requireCurrent()
                    check(ScreenRuntime.screen.value === expected && !isClosed) { "CONTROL_CHANGED" }
                    operation(expected)
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                problem = failure.message
            } finally {
                isBusy = false
                if (!isClosed && ScreenRuntime.screen.value === expected) updateStatus(expected)
            }
        }
    }

    private fun hide(screen: VirtualScreenController?) {
        screen?.setPreviewVisible(false)
        state.invalidateFrames()
        window.close()
    }

    /** 结束服务、账号切换或用户停止时立即移除窗口并取消刷新。 */
    override fun close() {
        if (isClosed) return
        isClosed = true
        state.bind(null)
        scope.cancel()
        invalidation?.close()
        invalidation = null
        ScreenRuntime.current()?.takeIf { it.runId == runId }?.setPreviewVisible(false)
        window.close()
    }
}
