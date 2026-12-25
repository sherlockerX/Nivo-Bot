package com.openminis.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import io.github.nanomuse.status.NotificationBrand // nanoMuse: 桌面图标联动。
import io.github.nanomuse.status.TaskNotification
import io.github.nanomuse.status.TaskTimerLayout // nanoMuse: 右侧计时优先于实时更新。
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.openminis.app.MinisApp
import com.openminis.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.nanomuse.status.LiveStatus
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground service that displays a persistent notification while agent sessions
 * are actively running. Shows session count, current tool name, and elapsed time.
 */
class AgentForegroundService : Service() {

    companion object {
        /**
         * [T-STALL-DIAG] How many times onStartCommand has run in THIS process.
         * A START_STICKY revival lands in a fresh process, so a value of 1 with
         * `revival=true` proves the system re-created the service after the
         * process died — distinguishing that from an ordinary in-process
         * restart (which would show an increasing count).
         */
        private val onStartCommandCalls = java.util.concurrent.atomic.AtomicInteger(0)

        /**
         * [T-STALL-DIAG] Process-start reference so every diagnostic line can
         * report how long THIS process has been alive. Pairs with the pid to
         * tell "same dirty process the user failed to kill" apart from "clean
         * cold start" when comparing against `adb shell ps`.
         */
        private val processStartElapsedMs = android.os.SystemClock.elapsedRealtime()

        private const val TAG = "AgentForegroundService"
        private const val CHANNEL_ID = TaskNotification.CHANNEL_ID // nanoMuse: 与外观页的通知预览共用渠道。
        private const val NOTIFICATION_ID = 9001

        // [T-bg-overlay phase 2 fix] Separate channel + notification id
        // for the SYSTEM_ALERT_WINDOW permission nudge so it can have a
        // higher importance than the ongoing FGS status row (which is
        // intentionally LOW so it doesn't make sound on every tool).
        private const val OVERLAY_NUDGE_CHANNEL_ID = "overlay_permission_nudge"
        private const val OVERLAY_NUDGE_NOTIFICATION_ID = 9002

        private const val EXTRA_SESSION_COUNT = "session_count"
        private const val EXTRA_TOOL_STATUS = "tool_status"

        private const val ACTION_STOP = "com.openminis.app.STOP_AGENT_SERVICE"

        // nanoMuse: 启动、提升和停止统一登记，停止不会抢在startForeground之前。
        private const val EXTRA_START_SEQUENCE = "nm_start_sequence"
        private val gate = io.github.nanomuse.chat.ForegroundServiceGate()
        // nanoMuse: 已提升的服务通过状态流更新，无需每个工具事件都重新启动前台服务。
        @Volatile internal var hasStatusObserver = false
            private set

        /**
         * Starts or updates the foreground service with current status.
         */
        fun startService(context: Context, sessionCount: Int, toolStatus: String): Boolean {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                putExtra(EXTRA_SESSION_COUNT, sessionCount)
                putExtra(EXTRA_TOOL_STATUS, toolStatus)
            }
            // nanoMuse: Android限制后台启动时明确失败，不让异常终止整个应用。
            return gate.start { sequence ->
                intent.putExtra(EXTRA_START_SEQUENCE, sequence)
                io.github.nanomuse.chat.tryForegroundStart(start = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                }, onRejected = { Log.w(TAG, "Foreground service start was denied", it) })
            }
        }

        /**
         * Stops the foreground service.
         * nanoMuse: 还有启动没有完成提升时只登记，由服务提升后自行停止。
         */
        fun stopService(context: Context) {
            hasStatusObserver = false // nanoMuse: 正在停止时，新任务仍走首次启动约定。
            val intent = Intent(context, AgentForegroundService::class.java)
            gate.stop { context.stopService(intent) }
        }
    }

    /** nanoMuse: 只在任务运行期间持有，服务销毁时释放。 */
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * T-bg-overlay phase 2: floating tool-status overlay manager + its
     * collector scope. The overlay is *aspirational* — visible only when:
     *   1. User toggled `backgroundOverlayEnabled` ON, AND
     *   2. SYSTEM_ALERT_WINDOW is granted, AND
     *   3. App is currently backgrounded, AND
     *   4. A tool is in flight (isToolRunning), OR was recently in flight
     *      and we're in the 30-second linger window.
     * Falls back silently to Phase 1 notification when any precondition
     * fails. Bound to the service lifetime so onDestroy tears everything
     * down deterministically.
     */
    private var overlayController: ToolOverlayController? = null
    private val overlayScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // nanoMuse: 同一次状态转换会触发多个观察器，合并更新，保留最后的终态。
    private var pendingRefresh: Job? = null
    private var lastPostAt = 0L
    private var lingerJob: Job? = null

    // [T-android-overlay-completion-pending] X9: linger a completed-state
    // capsule after the busy edge, but ONLY when the turn ended while the
    // app was backgrounded (and the overlay was eligible to show). Scoping
    // the flag to that exact busy→idle edge is what keeps the old
    // pre-show-if-busy regression out: lastOutcome / lastReplyExcerpt
    // persist across turns in the tracker, so any rule that consults them
    // without an edge guard re-pops the capsule on every later home-screen
    // visit. The flag clears on user dismissal (tap-to-open / X) and on
    // foreground (the user saw the reply in-app).
    private var hasCompletionPending = false
    private var wasBusy = false

    override fun onCreate() {
        super.onCreate()
        // Safe-mode bail-out. When CrashFrequencyDetector tripped in
        // MinisApp.onCreate, the Application skipped its lateinit init
        // for repositories — but a sticky FG service that was running
        // pre-crash will still be re-created by the system on the next
        // process spawn. Reading MinisApp.backgroundSettingsRepository
        // from ToolOverlayController.<init> here would throw
        // UninitializedPropertyAccessException and write a second crash
        // log, which is exactly the "detection logic recursively
        // crashing" pattern. Skip the overlay observer and let
        // onStartCommand satisfy the FG-deadline + stopSelf.
        if (com.openminis.app.crash.CrashFrequencyDetector.isSafeMode()) {
            Log.w(TAG, "safe-mode ON — skipping overlay/wake-lock bring-up")
            createNotificationChannel()
            return
        }
        createNotificationChannel()
        // nanoMuse: 只为实际执行的会话和定时任务保活，不为单纯阅读持续唤醒手机。
        overlayScope.launch {
            io.github.nanomuse.chat.RunWakePolicy.observe(SessionActivityTracker.activeSessions,
                io.github.nanomuse.routines.ScheduledRunScopes.hasRunningTask, ::acquireWakeLock, ::releaseWakeLock)
        }
        startOverlayObserver()
        // nanoMuse: 普通卡片和系统秒表自行走时，只刷新实时更新中无法放置独立秒表的多任务列表。
        overlayScope.launch {
            val power = getSystemService(PowerManager::class.java)
            val settings = (applicationContext as? MinisApp)?.takeIf { it.subsystemsReady() }
                ?.backgroundSettingsRepository?.dynamicIslandEnabled ?: MutableStateFlow(false)
            combine(SessionActivityTracker.conversationRuns.runs, settings, NotificationBrand.changes,
                SessionActivityTracker.presentSessions) { runs, enabled, style, _ ->
                // nanoMuse: 右侧计时由系统控件更新，切换布局后立即停止逐秒发送。
                val layout = (style ?: NotificationBrand.choice(this@AgentForegroundService)).layout
                runs.values.minOfOrNull { it.startedAt }?.takeIf {
                    io.github.nanomuse.status.TaskIconPolicy.needsListRefresh(runs.size, enabled && layout != TaskTimerLayout.RIGHT)
                }
            }.collectLatest { startedAt ->
                refreshOngoingNotification()
                if (startedAt == null) return@collectLatest
                while (isActive) {
                    delay(io.github.nanomuse.status.TaskIconPolicy.nextDelay(startedAt, SystemClock.elapsedRealtime()))
                    if (!power.isInteractive) continue
                    if (isLiveUpdateEnabled()) refreshOngoingNotification()
                }
            }
        }
        Log.d(TAG, "Service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // [T-STALL-DIAG] Revival probe. `intent == null` means the SYSTEM
        // re-created this service under START_STICKY after the process died —
        // the suspected "dirty shell" path behind "killing the app doesn't
        // help". Log the call ordinal, whether this is a revival, and the
        // in-memory tracker state, which is what a revived process CANNOT have
        // restored (SessionActivityTracker is a plain object + StateFlow).
        //
        // Reading `activeSessions` empty on a revival is the smoking gun: the
        // service is being kept alive for streams that no longer exist.
        val call = onStartCommandCalls.incrementAndGet()
        val active = SessionActivityTracker.activeSessions.value
        println(
            "[T-STALL-DIAG] FGS onStartCommand#$call pid=${android.os.Process.myPid()} " +
                "revival=${intent == null} flags=$flags startId=$startId " +
                "activeSessions=${active.size}[${active.joinToString(",")}] " +
                "processAliveMs=${android.os.SystemClock.elapsedRealtime() - processStartElapsedMs} " +
                "slots=${SessionConcurrencyManager.diagSnapshot()}",
        )
        // Safe-mode: system restarted us under START_STICKY (intent==null)
        // after a crash. Satisfy the 5-second startForeground deadline
        // with a stub notification, then unwind. The crash share dialog
        // owns the UX from here; running a background service in this
        // state would re-trip the lateinit access that brought us down.
        if (com.openminis.app.crash.CrashFrequencyDetector.isSafeMode()) {
            try {
                val stub = androidx.core.app.NotificationCompat.Builder(this, CHANNEL_ID)
                    // nanoMuse: 可见名称读取本地化品牌或助手身份，保留底层标识。
                    .setContentTitle(getString(com.openminis.app.R.string.app_name))
                    .also { NotificationBrand.apply(it, this) } // nanoMuse: 安全模式也沿用用户选择的通知标记。
                    .setOngoing(false)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        stub,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, stub)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "safe-mode stub startForeground failed: ${t.message}")
            }
            startHandled(intent, startId) // nanoMuse
            stopSelf(startId) // nanoMuse: 只在没有更新的启动时停止，新的启动由它自己的回调收尾。
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            // T50: the notification's Stop action — also cancel every
            // running agent loop. Without this, stopSelf() alone leaves
            // streamJobs running until the OS reclaims the process; the
            // user taps Stop and sees the notification go away but tools
            // keep firing in the background. SessionActivityTracker holds
            // the per-session cancel callbacks registered by each VM at
            // streamJob start.
            SessionActivityTracker.cancelAllActiveStreams()
            stopService(this) // nanoMuse: 与其他停止请求走同一处，等待中的启动先完成提升。
            return START_NOT_STICKY
        }

        val notification = buildNotification() // nanoMuse: 读取当前任务快照，不用排队的历史参数。

        // nanoMuse: 开机广播等来源可能获准创建服务，却在提升前台时被系统拒绝。
        val isPromoted = promoteToForeground(notification, startId)
        // nanoMuse: 首次必须立即提升；后续更新共用节流时钟。
        hasStatusObserver = isPromoted
        lastPostAt = SystemClock.elapsedRealtime()
        startHandled(intent, startId) // nanoMuse: 前台约定已履行，执行等待中的停止。
        return if (isPromoted) START_STICKY else START_NOT_STICKY
    }

    /** nanoMuse: 交还这次启动的序号；系统重建服务时没有序号，按已履行处理。 */
    private fun startHandled(intent: Intent?, startId: Int) {
        val sequence = intent?.getLongExtra(EXTRA_START_SEQUENCE, 0L) ?: 0L
        gate.promoted(sequence) { stopSelf(startId) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** nanoMuse: 系统拒绝时停止本服务，不更换服务类型绕过系统限制。 */
    private fun promoteToForeground(notification: Notification, startId: Int? = null): Boolean =
        io.github.nanomuse.chat.tryForegroundStart(start = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }, onRejected = {
            Log.w(TAG, "Foreground promotion was denied; stopping service", it)
            // nanoMuse: 带启动编号时只停止这一次，不影响还没送达的新启动。
            if (startId != null) stopSelf(startId) else stopService(this)
        })

    /**
     * Swipe-from-recents handler. Default Service behaviour on some OEM
     * builds is to silently end the service when the task is removed
     * even if it's a foreground service — we lose the streamJob, the
     * notification disappears, and the user thinks "Stop" was tapped.
     *
     * Re-anchor the service to its own intent and call startForeground
     * again. AOSP keeps it alive across task removal as long as at least
     * one active session is registered; if zero sessions remain (the
     * task removal raced a natural completion), [stopSelf] cleans up.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // [T-STALL-DIAG] Record the FULL keep-alive decision. The branch taken
        // here decides whether a swipe-away leaves a service behind that the
        // system will later revive with START_STICKY.
        val activeAtRemoval = SessionActivityTracker.activeSessions.value
        println(
            "[T-STALL-DIAG] FGS onTaskRemoved pid=${android.os.Process.myPid()} " +
                "activeSessions=${activeAtRemoval.size}[${activeAtRemoval.joinToString(",")}] " +
                "decision=${if (activeAtRemoval.isEmpty()) "stopSelf" else "KEEP-ALIVE"} " +
                "slots=${SessionConcurrencyManager.diagSnapshot()}",
        )
        // T166: swiping from recents kills the Activity but the FG
        // service should survive iff a stream is still running. Pure
        // presence (user was reading a chat, then swiped away) is no
        // longer a reason to keep alive — they explicitly dismissed
        // the app, so clear presence here and re-evaluate.
        SessionActivityTracker.clearPresence()
        if (SessionActivityTracker.activeSessions.value.isEmpty()) {
            Log.d(TAG, "onTaskRemoved with no active sessions, stopping self")
            stopService(this) // nanoMuse: 等待中的启动先完成提升。
            return
        }
        Log.d(TAG, "onTaskRemoved with ${SessionActivityTracker.activeSessions.value.size} active session(s) — keeping service alive")
        // Re-issue the foreground notification with current state so the
        // OS sees us as a "live" foreground service after the task tear-
        // down. Without this, OEM ROMs sometimes downgrade us to a plain
        // background service and reclaim within ~60 s.
        val notification = buildNotification() // nanoMuse: 划走后沿用当前任务。
        promoteToForeground(notification) // nanoMuse: 划走后的再次提升也服从相同系统限制。
    }

    // [T-android-overlay-landscape-width-rotation-drift] A Service receives
    // raw configuration changes regardless of any manifest configChanges
    // filter. Forward orientation flips / multi-window resizes to the
    // overlay controller so the WindowManager capsule (which is not
    // recreated on rotation) re-clamps itself back into the new screen
    // bounds and picks up the new capped width.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlayController?.onConfigurationChanged()
        refreshOngoingNotification() // nanoMuse: 明暗主题、字号和屏幕宽度变化后重绘计时。
    }

    override fun onDestroy() {
        hasStatusObserver = false // nanoMuse: 禁止销毁后补发旧卡片。
        releaseWakeLock()
        try {
            overlayController?.hide()
        } catch (_: Throwable) {}
        overlayController = null
        overlayScope.cancel()
        super.onDestroy()
        Log.d(TAG, "Service destroyed")
    }

    /**
     * T-bg-overlay phase 2: collect the (foreground, toolName, toolStatus,
     * isToolRunning, toggle) tuple and reflect it into the overlay. We
     * combine() inside the service so the collector dies cleanly with
     * onDestroy and we never leak views across service restarts.
     *
     * Linger behaviour: when [SessionActivityTracker.isToolRunning] flips
     * false (tool finished), we don't hide immediately — Phase 2 spec
     * wants 30 s of "task ended" feedback while the app stays
     * backgrounded. Foreground transitions always hide instantly so the
     * overlay doesn't draw on top of the chat itself.
     */
    private fun startOverlayObserver() {
        val app = applicationContext as? MinisApp ?: return
        overlayController = ToolOverlayController(applicationContext).apply {
            // [T-android-overlay-reply-status-34599] Tap-to-open or X
            // dismissal clears the lingered completion state so the
            // observer's AND-gate stops re-showing the capsule on
            // subsequent emissions (e.g. a stale toolStatus flip).
            // [T-android-overlay-completion-pending] Also drop the
            // completion-pending linger — the user has either opened the
            // session or explicitly dismissed. No re-emission is needed:
            // the controller hides itself on the dismissal path, and the
            // cleared flag only matters on the NEXT applyOverlayState pass.
            onDismissByUser = {
                hasCompletionPending = false
                SessionActivityTracker.dismissOverlay()
            }
        }
        val backgroundRepo = app.backgroundSettingsRepository

        overlayScope.launch {
            combine(
                app.isAppForegroundFlow,
                SessionActivityTracker.currentToolName,
                SessionActivityTracker.currentToolStatus,
                SessionActivityTracker.isToolRunning,
                backgroundRepo.backgroundOverlayEnabled,
                SessionActivityTracker.lastToolOutcome,
                SessionActivityTracker.lastReplyExcerpt,
                SessionActivityTracker.currentSessionId,
                SessionActivityTracker.currentToolTitle,
                SessionActivityTracker.cameraSuppressActive,
                SessionActivityTracker.lastToolName,
                SessionActivityTracker.lastToolTitle,
                SessionActivityTracker.lastToolStatus,
                SessionActivityTracker.activeSessions,
                // [T-android-dynamic-island] Reactive dynamic-island toggle —
                // flipping it must appear/hide the overlay live (mutual
                // exclusion) without an app restart.
                backgroundRepo.dynamicIslandEnabled,
                NotificationBrand.changes, // nanoMuse: 切回右侧计时时停止探测系统提升，恢复可用的悬浮窗。
            ) { values: Array<Any?> ->
                @Suppress("UNCHECKED_CAST")
                val activeSessions = values[13] as Set<String>
                OverlayState(
                    isForeground = values[0] as Boolean,
                    toolName = values[1] as String?,
                    toolStatus = values[2] as String,
                    isRunning = values[3] as Boolean,
                    enabled = values[4] as Boolean,
                    lastOutcome = values[5] as ToolOutcome,
                    lastReplyExcerpt = values[6] as String?,
                    currentSessionId = values[7] as String?,
                    toolTitle = values[8] as String?,
                    cameraSuppress = values[9] as Boolean,
                    lastToolName = values[10] as String?,
                    lastToolTitle = values[11] as String?,
                    lastToolStatus = values[12] as String?,
                    hasActiveStream = activeSessions.isNotEmpty(),
                    dynamicIslandEnabled = values[14] as Boolean && // nanoMuse: 只为系统布局探测实时更新。
                        NotificationBrand.choice(this@AgentForegroundService).layout != TaskTimerLayout.RIGHT,
                )
            }.distinctUntilChanged().collect { state ->
                // nanoMuse: 高频工具进度只更新文案，系统提升探测不随进度反复重启。
                val previous = latestOverlay
                latestOverlay = state
                if (previous != null && (previous.isForeground != state.isForeground ||
                    previous.isRunning != state.isRunning || previous.toolName != state.toolName)
                ) refreshOngoingNotification() // nanoMuse: 任务数量和实时通知选项由同一状态流处理。
                val shouldProbe = Build.VERSION.SDK_INT >= 36 && state.dynamicIslandEnabled &&
                    state.enabled && !state.isForeground && !state.cameraSuppress && (state.hasActiveStream || state.isRunning)
                if (shouldProbe != probeActive.value) {
                    awaitingProbe = shouldProbe
                    probeActive.value = shouldProbe
                    systemPromoted = false
                    if (shouldProbe) return@collect
                }
                if (!shouldProbe || !awaitingProbe) applyOverlayState(state, systemPromoted)
            }
        }
        overlayScope.launch {
            probeActive.collectLatest { active ->
                awaitingProbe = active
                if (!active) return@collectLatest
                delay(450)
                while (isActive) {
                    val promoted = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        LiveStatus.promoted(this@AgentForegroundService, NOTIFICATION_ID)
                    }
                    if (awaitingProbe || promoted != systemPromoted) {
                        awaitingProbe = false
                        systemPromoted = promoted
                        latestOverlay?.let { applyOverlayState(it, promoted) }
                    }
                    delay(5000)
                }
            }
        }
    }

    private val probeActive = MutableStateFlow(false)
    private var awaitingProbe = false
    private var systemPromoted = false
    private var latestOverlay: OverlayState? = null

    private data class OverlayState(
        val isForeground: Boolean,
        val toolName: String?,
        val toolStatus: String,
        val isRunning: Boolean,
        val enabled: Boolean,
        val lastOutcome: ToolOutcome,
        val lastReplyExcerpt: String?,
        val currentSessionId: String?,
        val toolTitle: String?,
        val cameraSuppress: Boolean,
        val lastToolName: String?,
        val lastToolTitle: String?,
        val lastToolStatus: String?,
        // T-android-overlay-show-if-busy: at least one session has an
        // active streamJob (assistant generating reply). Together with
        // isRunning (tool executing) this is the only signal the overlay
        // uses to decide whether to surface — the previous "linger after
        // completion" semantics are dropped per spec.
        val hasActiveStream: Boolean,
        // [T-android-dynamic-island] User toggle for the Android 16 Live
        // Updates surface. When this is ON *and* the device is capable, the
        // floating overlay is suppressed (see applyOverlayState) so the two
        // status UIs never render simultaneously.
        val dynamicIslandEnabled: Boolean,
    )

    private fun applyOverlayState(state: OverlayState, promoted: Boolean) {
        val controller = overlayController ?: return
        val hasPerm = controller.hasOverlayPermission()
        // nanoMuse: 已确认提升的运行任务由系统呈现，完成后不补弹重复摘要。
        if (promoted) {
            controller.hide()
            lingerJob?.cancel()
            lingerJob = null
            hasCompletionPending = false
            wasBusy = false
            return
        }
        // [T-android-overlay-show-if-busy] Overlay surfaces while the
        // agent is actively working — either an assistant streamJob is
        // mid-generation OR a tool is executing.
        // [T-android-overlay-completion-pending] X9 brings back a linger,
        // but edge-scoped: when busy flips false WHILE the overlay is
        // eligible and the app is backgrounded, the capsule stays in a
        // completed/replied rendering until the user taps it (open or X).
        // A turn that ends in the foreground sets nothing, so
        // backgrounding later does NOT re-pop — that edge guard is the
        // fix for the old regression where lastOutcome / lastReplyExcerpt
        // (which persist across turns) re-popped the capsule on every
        // home-screen visit.
        val isBusy = state.hasActiveStream || state.isRunning
        if (wasBusy && !isBusy && !state.isForeground && state.enabled &&
            hasPerm && !state.cameraSuppress
        ) {
            hasCompletionPending = true
        }
        wasBusy = isBusy
        val shouldShow = state.enabled && hasPerm && !state.isForeground &&
            !state.cameraSuppress &&
            (isBusy || hasCompletionPending)
        Log.d(
            TAG,
            "applyOverlayState fg=${state.isForeground} enabled=${state.enabled} " +
                "perm=$hasPerm streaming=${state.hasActiveStream} toolRunning=${state.isRunning} " +
                "cameraSuppress=${state.cameraSuppress} completionPending=$hasCompletionPending " +
                "toolName=${state.toolName} toolTitle=${state.toolTitle} shouldShow=$shouldShow shown=${controller.isShown}",
        )
        // [T-bg-overlay phase 2 fix] Permission nudge — the user opted in
        // via the Settings toggle but Android still rejects our
        // SYSTEM_ALERT_WINDOW. Post a high-importance notification that
        // deep-links to the system overlay-permission screen.
        if (state.enabled && !hasPerm && isBusy && !state.isForeground) {
            maybePostOverlayPermissionNudge()
        }
        // Foreground / toggle-off / no-perm → hide immediately, cancel
        // any (legacy) linger timer. [T-android-overlay-foreground-hide]
        // We deliberately do NOT clear tracker state on a foreground
        // transition: the user only saw the chat, they didn't explicitly
        // dismiss the capsule. If they background the app again while a
        // tool is still running OR the post-completion linger hasn't been
        // explicitly cleared (X / tap-to-open route through
        // `onDismissByUser` → `dismissOverlay()`), the capsule should
        // reappear. Toggle-off / no-perm also leave tracker state alone
        // so a subsequent re-enable picks up where we left off.
        if (state.isForeground || !state.enabled || !hasPerm || state.cameraSuppress) {
            // [T-android-overlay-completion-pending] Foreground means the
            // user saw the reply in-app — drop the pending linger so a
            // later backgrounding doesn't re-pop a stale completion.
            // Toggle-off / no-perm / camera-suppress keep the flag, same
            // as they leave tracker state alone (see comment above): a
            // re-enable picks up where we left off.
            if (state.isForeground) hasCompletionPending = false
            lingerJob?.cancel()
            lingerJob = null
            if (controller.isShown) controller.hide()
            return
        }

        if (shouldShow) {
            lingerJob?.cancel()
            lingerJob = null
            // nanoMuse: 等待下一步时不继续显示已结束工具的动作。
            val effectiveToolName = state.toolName ?: state.lastToolName
            val effectiveToolTitle = state.toolTitle ?: state.lastToolTitle
            val effectiveStatus = state.lastToolStatus ?: state.toolStatus
            if (isBusy) {
                controller.show(
                    toolName = state.toolName.takeIf { state.isRunning },
                    statusText = state.toolStatus,
                    isRunning = true,
                    outcome = ToolOutcome.Unknown,
                    replyExcerpt = null,
                    targetSessionId = state.currentSessionId,
                    toolTitle = state.toolTitle.takeIf { state.isRunning },
                )
            } else {
                // [T-android-overlay-completion-pending] Completion linger:
                // the turn ended while backgrounded. Render the controller's
                // existing completed state (outcome glyph + localized
                // completion word + reply excerpt row + visible X); it stays
                // until tap-to-open / X clears hasCompletionPending via
                // onDismissByUser, or a foreground transition does.
                controller.show(
                    toolName = effectiveToolName,
                    statusText = effectiveStatus,
                    isRunning = false,
                    outcome = state.lastOutcome,
                    replyExcerpt = state.lastReplyExcerpt,
                    targetSessionId = state.currentSessionId,
                    toolTitle = effectiveToolTitle,
                )
            }
            return
        }

        // Not busy AND no completion pending from this round — drop the
        // overlay if it's up. [T-android-overlay-completion-pending] With
        // the edge-scoped linger above, this branch now only fires when
        // the user already dismissed the completion (or none was pending,
        // e.g. the turn ended in foreground), so the old "task finished →
        // proactively hide" semantics still hold for those cases.
        if (controller.isShown) controller.hide()
    }

    /**
     * [T-android-dynamic-island] Re-post the ongoing status notification with
     * the current session/status so a dynamic-island toggle flip switches the
     * notification style (promoted BigTextStyle or plain) without waiting for
     * the next tool tick. Uses NotificationManager.notify on the same id — the
     * service is already in the foreground for this id, so this updates it in
     * place rather than posting a duplicate.
     */
    private fun refreshOngoingNotification() {
        // nanoMuse: 系统可能丢弃短时密集的通知。一次只排一个更新，发布时重读最新任务。
        if (!hasStatusObserver || pendingRefresh?.isActive == true) return
        pendingRefresh = overlayScope.launch {
            val elapsed = SystemClock.elapsedRealtime() - lastPostAt
            delay((400L - elapsed).coerceAtLeast(0L))
            if (hasStatusObserver) postCurrentNotification()
        }
    }

    private fun postCurrentNotification() {
        try {
            // nanoMuse: 等待销毁时不再发布无任务的待命卡片。
            if (SessionActivityTracker.presentSessions.value.isEmpty() &&
                SessionActivityTracker.activeSessions.value.isEmpty() &&
                SessionActivityTracker.conversationRuns.notice(emptySet()).result == null) return
            val notification = buildNotification() // nanoMuse: 重新读取最新计时和图标。
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, notification)
            lastPostAt = SystemClock.elapsedRealtime() // nanoMuse: 快速切换时最多每400毫秒更新一次。
        } catch (t: Throwable) {
            Log.w(TAG, "refreshOngoingNotification failed: ${t.message}")
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "minis:inference",
            ).apply {
                setReferenceCounted(false)
                // nanoMuse: 即使运行状态异常也有系统超时兜底。
                acquire(io.github.nanomuse.chat.RunWakePolicy.TIMEOUT_MS)
            }
            Log.d(TAG, "WakeLock acquired (PARTIAL_WAKE_LOCK)")
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock acquire failed: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                    Log.d(TAG, "WakeLock released")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock release failed: ${e.message}")
        } finally {
            wakeLock = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = TaskNotification.channel(this) // nanoMuse: 首次预览也可创建同一静默渠道。
            // [T-bg-overlay phase 2 fix] Higher-importance channel for the
            // SYSTEM_ALERT_WINDOW permission nudge. IMPORTANCE_DEFAULT
            // gets a heads-up surface so the user actually sees that the
            // overlay they enabled needs one more grant.
            val nudgeChannel = NotificationChannel(
                OVERLAY_NUDGE_CHANNEL_ID,
                getString(R.string.bg_overlay_nudge_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.bg_overlay_nudge_channel_description)
                setShowBadge(true)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
            manager.createNotificationChannel(nudgeChannel)
        }
    }

    /**
     * [T-bg-overlay phase 2 fix] Throttle for the SAW permission nudge.
     * `true` after the first emission this service lifetime so a single
     * agent loop that calls 10 tools doesn't post 10 identical
     * heads-up notifications. Reset on service destroy so a fresh
     * launch after the user has had a chance to think about it can
     * remind them again.
     */
    private var overlayNudgePosted: Boolean = false

    private fun maybePostOverlayPermissionNudge() {
        if (overlayNudgePosted) return
        overlayNudgePosted = true
        try {
            val mgrIntent = Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:$packageName"),
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val pi = PendingIntent.getActivity(
                this,
                2,
                mgrIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(this, OVERLAY_NUDGE_CHANNEL_ID)
                .also { NotificationBrand.apply(it, this) } // nanoMuse: 权限提醒不再附带宠物。
                .setContentTitle(getString(R.string.bg_overlay_nudge_title))
                .setContentText(getString(R.string.bg_overlay_nudge_body))
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(getString(R.string.bg_overlay_nudge_body)),
                )
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .build()
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.notify(OVERLAY_NUDGE_NOTIFICATION_ID, notif)
            Log.d(TAG, "overlay permission nudge posted (SAW not granted but toggle is ON)")
        } catch (e: Throwable) {
            Log.w(TAG, "overlay permission nudge failed: ${e.message}", e)
        }
    }

    // nanoMuse: 仅系统实时通知需要原生样式，安全模式下不访问未初始化的配置。
    private fun isLiveUpdateEnabled(): Boolean {
        if (NotificationBrand.choice(this).layout == TaskTimerLayout.RIGHT) return false // nanoMuse: 保留右侧秒表。
        val app = (applicationContext as? MinisApp)?.takeIf { it.subsystemsReady() } ?: return false
        return DynamicIslandSupport.isDynamicIslandActive(this, app.backgroundSettingsRepository.dynamicIslandEnabled.value)
    }

    private fun buildNotification(): Notification {
        val notice = SessionActivityTracker.conversationRuns.notice(SessionActivityTracker.presentSessions.value)
        val target = notice.running.firstOrNull()?.sessionId ?: notice.result?.sessionId
        val pendingIntent = TaskNotification.openChat(this, target) // nanoMuse: 与展开后的每个任务行使用同一跳转逻辑。

        val stopIntent = Intent(this, AgentForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // nanoMuse: 工具执行只更新文字，图标和任务时钟保持不变。
        val tool = SessionActivityTracker.currentToolName.value?.takeIf { SessionActivityTracker.isToolRunning.value }
        val action = TaskNotification.actionLabel(this, tool) // nanoMuse: 使用本地化的动作名。
        return TaskNotification.ongoing(this, CHANNEL_ID, notice, action, pendingIntent, stopPendingIntent,
            notice.running.isNotEmpty() && isLiveUpdateEnabled())
    }
}
