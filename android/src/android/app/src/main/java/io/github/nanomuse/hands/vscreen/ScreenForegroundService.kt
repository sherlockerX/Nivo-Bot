package io.github.nanomuse.hands.vscreen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.openminis.app.MainActivity
import com.openminis.app.R
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.HandsRuns
import io.github.nanomuse.hands.HandsTaskState
import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import io.github.nanomuse.ui.hands.FloatingScreenPreview
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 原手机操作的任务通知与前台生命周期，不使用主屏常亮或自动重启任务。 */
class ScreenForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runId: String? = null
    private var notificationJob: Job? = null
    private var isCompleted = false
    private var preview: FloatingScreenPreview? = null

    /** 仅通过显式Intent控制，不导出Binder。 */
    override fun onBind(intent: Intent?) = null

    /** 旧通知只能影响其所属任务，系统重建服务不重新运行操作。 */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incoming = intent?.getStringExtra(EXTRA_RUN)
        if (incoming.isNullOrBlank()) { stopSelf(startId); return START_NOT_STICKY }
        if (intent.action == ACTION_START) {
            startRun(incoming, startId)
        } else if (incoming == runId) {
            if (intent.action == ACTION_COMPLETE) {
                isCompleted = true
                preview?.close()
                preview = null
                stopSelf(startId)
            } else {
                scope.launch(Dispatchers.IO) { control(incoming, intent.action) }
            }
        } else if (runId == null) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startRun(incoming: String, startId: Int) {
        val pending = starts[incoming] ?: run { if (runId == null) stopSelf(startId); return }
        if (pending.isCancelled || !ScreenRuntime.isStarting(incoming)) {
            pending.problem = "CONTROL_CHANGED"
            pending.done.countDown()
            if (runId == null) stopSelf(startId)
            return
        }
        if (runId != null && runId != incoming && !isCompleted) {
            // 旧run显式完成之前，controller短暂为空也不能替换它的通知。
            pending.problem = "BUSY"
            pending.done.countDown()
            return
        }
        try {
            runId = incoming
            isCompleted = false
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            if (pending.isCancelled || !ScreenRuntime.isStarting(incoming)) {
                pending.problem = "CONTROL_CHANGED"
                isCompleted = true
                stopSelf(startId)
                return
            }
            preview?.close()
            preview = FloatingScreenPreview(this, incoming).also { it.start() }
            notificationJob?.cancel()
            notificationJob = scope.launch {
                while (isActive) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
                    delay(1_000)
                }
            }
            pending.isStarted = true
        } catch (_: Exception) {
            preview?.close()
            preview = null
            pending.problem = "FOREGROUND_START_FAILED"
            stopSelf(startId)
        } finally { pending.done.countDown() }
    }

    private fun control(id: String, action: String?) {
        val command = when (action) { ACTION_PAUSE -> "pause"; ACTION_RESUME -> "resume"; ACTION_STOP -> "stop"; else -> return }
        if (command == "stop") {
            HandsRuns.stop(id)
        } else if (HandsRuns.currentRunId() == id && Hands.active.value) {
            runCatching { HandsRuns.control(id, command) }
        } else {
            val controller = ScreenRuntime.current()?.takeIf { it.runId == id } ?: return
            runCatching {
                when (command) {
                    "pause" -> controller.pause()
                    "resume" -> controller.resumeByHuman()
                    "stop" -> ScreenRuntime.release(id)
                }
            }
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.nm_hands_title), NotificationManager.IMPORTANCE_LOW))
        val id = runId.orEmpty()
        val open = Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse(Hands.DEEP_LINK)).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(this, NOTIFICATION_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val task = HandsTaskState.snapshot.value?.takeIf { it.runId == id }
        val isPaused = task?.status in setOf("paused", "needs_user", "human") ||
            ScreenRuntime.current()?.control in setOf(ScreenControl.PAUSED, ScreenControl.HUMAN_TAKEOVER)
        val stateText = when {
            !Settings.canDrawOverlays(this) -> R.string.nm_hands_need_overlay_fix
            isPaused -> R.string.nm_screen_status_paused
            else -> R.string.nm_screen_status_running
        }
        return NotificationCompat.Builder(this, CHANNEL).also { io.github.nanomuse.status.NotificationBrand.apply(it, this) }
            .setContentTitle(getString(R.string.nm_hands_title)).setContentText(getString(stateText))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(stateText)))
            .setContentIntent(content).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(0, getString(if (isPaused) R.string.nm_screen_resume else R.string.nm_screen_pause),
                actionIntent(id, if (isPaused) ACTION_RESUME else ACTION_PAUSE))
            .addAction(0, getString(R.string.nm_screen_stop), actionIntent(id, ACTION_STOP))
            .setCategory(NotificationCompat.CATEGORY_SERVICE).build()
    }

    private fun actionIntent(id: String, action: String): PendingIntent {
        val intent = Intent(this, ScreenForegroundService::class.java).setAction(action)
            .setData(Uri.parse("nivo-screen://control/$id/$action")).putExtra(EXTRA_RUN, id)
        return PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** 服务异常结束时撤销对应输入；完成旧任务不能误停随后启动的任务。 */
    override fun onDestroy() {
        preview?.close()
        preview = null
        scope.cancel()
        val id = runId
        if (!isCompleted && id != null) {
            HandsRuns.stop(id, "foreground service stopped")
            ScreenRuntime.releaseAsync(id)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "nivo_hands_vscreen"
        private const val NOTIFICATION_ID = 48230
        private const val EXTRA_RUN = "run_id"
        private const val ACTION_START = "nivo.screen.START"
        private const val ACTION_COMPLETE = "nivo.screen.COMPLETE"
        private const val ACTION_PAUSE = "nivo.screen.PAUSE"
        private const val ACTION_RESUME = "nivo.screen.RESUME"
        private const val ACTION_STOP = "nivo.screen.STOP"
        private class PendingStart {
            val done = CountDownLatch(1)
            @Volatile var isStarted = false
            @Volatile var isCancelled = false
            @Volatile var problem: String? = null
        }
        private val starts = ConcurrentHashMap<String, PendingStart>()

        /** 在工作线程确认系统接受前台服务后，才允许创建副屏。 */
        fun start(context: Context, runId: String) {
            check(Looper.myLooper() != Looper.getMainLooper()) { "MAIN_THREAD_CALL_UNSUPPORTED" }
            check(ScreenRuntime.isStarting(runId)) { "CONTROL_CHANGED" }
            val pending = PendingStart()
            check(starts.putIfAbsent(runId, pending) == null) { "BUSY" }
            var hasStarted = false
            try {
                check(ScreenRuntime.isStarting(runId)) { "CONTROL_CHANGED" }
                ContextCompat.startForegroundService(context, Intent(context, ScreenForegroundService::class.java)
                    .setAction(ACTION_START).putExtra(EXTRA_RUN, runId))
                check(pending.done.await(6, TimeUnit.SECONDS) && pending.isStarted && !pending.isCancelled) {
                    pending.problem ?: "FOREGROUND_START_TIMEOUT"
                }
                hasStarted = true
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } finally {
                if (!hasStarted) {
                    pending.isCancelled = true
                    stop(context, runId)
                }
                starts.remove(runId, pending)
            }
        }

        /** 停止时唤醒尚未得到系统回执的启动线程，不等待主线程或Binder。 */
        internal fun cancelPending(runId: String) {
            starts[runId]?.let {
                it.isCancelled = true
                it.problem = "CONTROL_CHANGED"
                it.done.countDown()
            }
        }

        /** 由runId限定结束指令，不对整个服务执行无条件stopService。 */
        fun stop(context: Context, runId: String) {
            runCatching { context.startService(Intent(context, ScreenForegroundService::class.java)
                .setAction(ACTION_COMPLETE).putExtra(EXTRA_RUN, runId)) }
        }
    }
}
