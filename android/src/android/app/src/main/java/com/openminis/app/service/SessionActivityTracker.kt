package com.openminis.app.service

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Singleton that tracks two independent kinds of "session is alive":
 *
 *  - `activeSessions`: at least one [com.openminis.app.ui.chat.ChatViewModel.streamJob]
 *    is in flight (LLM call, tool execution).
 *  - `presentSessions` (T166): the user is sitting on a chat screen
 *    with the composer mounted, regardless of whether a stream is
 *    running. Drives the FG service so backgrounding the chat for a
 *    minute doesn't drop the process to adj=700 and get it reclaimed.
 *
 * The foreground service runs whenever EITHER set is non-empty, so
 * the user holds a stable adj=200 across reading, composing, and
 * streaming alike. It stops only when both are empty (user has
 * navigated back to Sessions list AND no stream is in flight).
 */
object SessionActivityTracker {

    private const val TAG = "SessionTracker"

    private val _activeSessions = MutableStateFlow<Set<String>>(emptySet())
    val activeSessions: StateFlow<Set<String>> = _activeSessions.asStateFlow()
    // nanoMuse: 每个对话独立保存结果，避免最后结束的任务覆盖其他对话状态。
    val conversationRuns = io.github.nanomuse.chat.ConversationRunLedger() // nanoMuse: 会话独立计时和已读结果。
    val taskOutcomes: StateFlow<Map<String, Boolean>> = conversationRuns.outcomes

    /**
     * T166: sessions the user is currently *present in* (composing /
     * reading), distinct from [activeSessions] which tracks streaming.
     * Drives the foreground service so the process stays at adj=200
     * the entire time the user is inside a chat — not just while the
     * stream is in flight. Without this, hitting Home from a chat
     * drops the process to adj=700 (LAST) and a Pixel 4a will reclaim
     * within minutes under any memory pressure, forcing a full
     * Activity rebuild on return.
     */
    private val _presentSessions = MutableStateFlow<Set<String>>(emptySet())
    val presentSessions: StateFlow<Set<String>> = _presentSessions.asStateFlow()

    private val _currentToolStatus = MutableStateFlow("Idle")
    val currentToolStatus: StateFlow<String> = _currentToolStatus.asStateFlow()

    /**
     * [T-android-live-update-completed] `SystemClock.elapsedRealtime()` at the
     * moment the LAST active session finished, i.e. when [activeSessions] went
     * non-empty → empty. Null while anything is still streaming, and reset to
     * null by [setActive] so a fresh run never inherits a stale finish stamp.
     *
     * Why this exists: the foreground service keeps running after the task ends
     * (the user is still *present* in the chat — see [shouldRunService]), so the
     * ongoing notification / Android 16 Live Update chip stays on screen. Its
     * elapsed timer was computed from the SERVICE start time, which meant it
     * kept ticking up long after the agent stopped working — users reported the
     * dynamic island showing a running task that had already completed.
     *
     * With this stamp the notification can freeze the timer at the real task
     * duration and swap in a completed icon + label. Mirrors iOS
     * `AgentActivityAttributes.ContentState.finishedAt`, which drives the same
     * "static total run time" resting state there.
     */
    private val _lastTaskFinishedAtMs = MutableStateFlow<Long?>(null)
    val lastTaskFinishedAtMs: StateFlow<Long?> = _lastTaskFinishedAtMs.asStateFlow()

    /**
     * [T-android-live-update-completed] `SystemClock.elapsedRealtime()` at the
     * moment the CURRENT run began — i.e. when [activeSessions] went empty →
     * non-empty. Null while nothing is running.
     *
     * The foreground service's own `startTimeMs` is stamped once in onCreate and
     * covers the whole *presence* window (the service outlives individual tasks),
     * so it answers "how long have you been in this chat", not "how long did this
     * task take". Anchoring the notification's elapsed time here instead makes
     * the displayed duration mean the run, and makes consecutive runs in one
     * sitting each start from zero rather than accumulating.
     */
    private val _currentRunStartedAtMs = MutableStateFlow<Long?>(null)
    val currentRunStartedAtMs: StateFlow<Long?> = _currentRunStartedAtMs.asStateFlow()

    /**
     * T-bg-overlay phase 1: tool name currently dispatched to the agent
     * (e.g. "shell_execute", "browser_use"). null when no tool is in
     * flight (idle, or between tool calls within a turn). The FGS
     * notification reads this to render a tool-specific icon + display
     * label without parsing [currentToolStatus]'s freeform string.
     */
    private val _currentToolName = MutableStateFlow<String?>(null)
    val currentToolName: StateFlow<String?> = _currentToolName.asStateFlow()

    /**
     * [T-android-overlay-tool-title] Model-supplied `tool_title` for the
     * tool currently in flight (e.g. "Open Baidu home page", "Take screenshot of
     * current page"). Null when the model didn't supply one OR no tool is
     * running. The overlay capsule and notification prefer this over the
     * static per-tool label ("Browser", "Shell", …) so users see the
     * actual intent of the call rather than just the tool kind.
     *
     * Populated from the dispatch loop in [com.openminis.app.ui.chat.ChatViewModel]
     * by reading the `tool_title` arg uniformly for ALL tools — so
     * browser_use (which has no per-tool status override) surfaces the
     * title alongside shell_execute and friends.
     */
    private val _currentToolTitle = MutableStateFlow<String?>(null)
    val currentToolTitle: StateFlow<String?> = _currentToolTitle.asStateFlow()

    /**
     * T-bg-overlay phase 1: true while a tool call is actively executing
     * (between dispatch and result). Drives the notification's
     * indeterminate progress bar so the user can tell at a glance whether
     * Minis is "between turns" (false → no progress) vs "doing something"
     * (true → spinning bar).
     */
    private val _isToolRunning = MutableStateFlow(false)
    val isToolRunning: StateFlow<Boolean> = _isToolRunning.asStateFlow()

    /**
     * T-overlay-glyph-typed-outcome: typed outcome of the most recently
     * completed tool call. Replaces the old text-sniffing heuristic in
     * [ToolOverlayController] (which read stale "Running: foo" status
     * text and always inferred success). Set by [clearToolRunning];
     * defaults to [ToolOutcome.Unknown] until any tool finishes.
     */
    private val _lastToolOutcome = MutableStateFlow(ToolOutcome.Unknown)
    val lastToolOutcome: StateFlow<ToolOutcome> = _lastToolOutcome.asStateFlow()

    /**
     * Snapshot of the most recently completed tool's identity + status
     * line. Captured by [clearToolRunning] right before the live
     * [currentToolName] / [currentToolTitle] / [currentToolStatus] are
     * wiped, so the floating overlay can surface what the agent just did
     * after the run ends (e.g. "browser_use — Completed" + "Opened Google.com
     * in system Chrome") instead of a bare "Done". Cleared on
     * [dismissOverlay] and on [setActive] so a fresh run starts blank.
     */
    private val _lastToolName = MutableStateFlow<String?>(null)
    val lastToolName: StateFlow<String?> = _lastToolName.asStateFlow()

    private val _lastToolTitle = MutableStateFlow<String?>(null)
    val lastToolTitle: StateFlow<String?> = _lastToolTitle.asStateFlow()

    private val _lastToolStatus = MutableStateFlow<String?>(null)
    val lastToolStatus: StateFlow<String?> = _lastToolStatus.asStateFlow()

    /**
     * [T-android-overlay-reply-status-34599] Truncated excerpt of the
     * most recent assistant reply for the currently-tracked session.
     * Published by ChatViewModel via [publishLastReply] right before
     * [setInactive] so the overlay can show "what did nanoMuse just say".
     * Null when no reply has been observed yet this session-cycle;
     * cleared when a fresh session goes active (so the previous
     * session's reply doesn't bleed into a newly-started turn).
     */
    private val _lastReplyExcerpt = MutableStateFlow<String?>(null)
    val lastReplyExcerpt: StateFlow<String?> = _lastReplyExcerpt.asStateFlow()

    /**
     * [T-android-overlay-reply-status-34599] Session ID associated with
     * [lastReplyExcerpt] and the current activity. Drives the
     * "tap-overlay → open chat" intent in [ToolOverlayController] by
     * synthesising a `minis://session/<id>` deep-link the existing
     * DeepLinkHandler already understands.
     */
    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    /** Max chars of the assistant reply we surface in the overlay. */
    private const val REPLY_EXCERPT_MAX = 72

    /**
     * [T-android-overlay-hide-camera] True while the user has launched the
     * system camera (ACTION_IMAGE_CAPTURE) from inside Minis and we're
     * waiting on the ActivityResult callback. The overlay observer in
     * [AgentForegroundService] gates `shouldShow` on this flag so the
     * floating capsule doesn't obstruct the camera viewfinder — Minis is
     * technically backgrounded during the capture (the camera Activity is
     * on top), which would otherwise satisfy the bg-only show rule from
     * #451. Cleared in the camera launcher's result callback (success,
     * cancel, or launch-failure) so a fresh bg event after the user
     * returns reactivates the overlay normally.
     */
    private val _cameraSuppressActive = MutableStateFlow(false)
    val cameraSuppressActive: StateFlow<Boolean> = _cameraSuppressActive.asStateFlow()

    fun setCameraSuppressActive(active: Boolean) {
        _cameraSuppressActive.value = active
    }

    private var appContext: Context? = null

    /**
     * The service should run iff at least one session is streaming OR
     * the user is currently present in at least one chat. Both inputs
     * are independently mutated, so we always recompute from the live
     * state flows rather than tracking a derived flag.
     */
    private fun shouldRunService(): Boolean =
        _activeSessions.value.isNotEmpty() || _presentSessions.value.isNotEmpty()

    /**
     * T50: per-session stream-cancel callbacks. Each ChatViewModel
     * registers its own [com.openminis.app.ui.chat.ChatViewModel.cancelStream]
     * here when [setActive] is called and unregisters in [setInactive].
     * The foreground service's notification "Stop" action calls
     * [cancelAllActiveStreams] which iterates this map — without it the
     * notification can only kill itself, leaving streamJobs running until
     * the OS reclaims the process. Held under the same Map lock as the
     * activeSessions flow so callers don't observe a transient state where
     * the session is "active" but has no canceller.
     */
    private val streamCancellers = mutableMapOf<String, () -> Unit>()

    /**
     * T180-bg-notif: per-session "task is finishing — was it cancelled?"
     * flag, set by [setInactive]'s callers via [setInactiveError] when
     * the streamJob unwinds because of an error (vs a clean completion).
     * Drives the success/error variant of the completion notification.
     * Cleared as soon as the listener has fired.
     */
    private val pendingErrorFlag = mutableSetOf<String>()

    /**
     * T180-bg-notif: completion listener. Wired in MinisApp.onCreate to
     * a [com.openminis.app.notification.BackgroundTaskNotifier] so when
     * an agent loop ends while the app is backgrounded, the user gets a
     * tap-to-open-session notification — mirrors iOS
     * `BackgroundKeepAliveManager.postBackgroundTaskNotification` (L274).
     *
     * Held as a single-slot setter rather than a list because there's
     * exactly one notifier per process. Keeping the tracker free of
     * direct ChatRepository / Notifier dependencies preserves its
     * "pure session-tracking" responsibility.
     */
    // nanoMuse: 保留结束任务自己的用时，避免后台查标题时读到下一轮。
    private var completionListener: ((io.github.nanomuse.chat.TaskResult) -> Unit)? = null

    /** nanoMuse: 订阅已结算的对话任务。 */
    fun setCompletionListener(listener: ((io.github.nanomuse.chat.TaskResult) -> Unit)?) {
        completionListener = listener
    }

    /**
     * [T-android-overlay-reply-status-34599] Push the most recent
     * assistant reply for [sessionId] into the overlay surface. The
     * text is collapsed to a single line and truncated to
     * [REPLY_EXCERPT_MAX] chars with an ellipsis when over budget so
     * the overlay capsule doesn't blow out horizontally. No-op when the
     * text is blank — we don't want to render an empty bubble that
     * looks like a UI bug.
     */
    fun publishLastReply(sessionId: String, fullText: String?) {
        val collapsed = fullText
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.joinToString(" ")
            ?.takeIf { it.isNotBlank() } ?: return
        val excerpt = if (collapsed.length > REPLY_EXCERPT_MAX) {
            collapsed.substring(0, REPLY_EXCERPT_MAX).trimEnd() + "…"
        } else {
            collapsed
        }
        _currentSessionId.value = sessionId
        _lastReplyExcerpt.value = excerpt
    }

    /**
     * [T-android-overlay-reply-status-34599] User explicitly dismissed
     * the floating overlay (X button or tap-to-open-chat). Clears the
     * lingered reply state so the overlay observer in
     * [AgentForegroundService] flips its `shouldShow` predicate to
     * false and pulls the view down. The session activity itself stays
     * untouched — the agent loop continues; the user just chose to
     * stop being notified about it.
     */
    fun dismissOverlay() {
        _lastReplyExcerpt.value = null
        _lastToolOutcome.value = ToolOutcome.Unknown
        _lastToolName.value = null
        _lastToolTitle.value = null
        _lastToolStatus.value = null
    }

    /**
     * Initialize with application context. Must be called once at app startup.
     */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Marks a session as active. Starts the foreground service if this is
     * the first active session. [onStop], when supplied, is the agent
     * loop's cancel callback — captured here so the notification's Stop
     * action can fan out to every running session.
     */
    @Synchronized fun setActive(sessionId: String, onStop: (() -> Unit)? = null, brief: String = "") { // nanoMuse: 保存本轮请求摘要。
        val startedAt = SystemClock.elapsedRealtime() // nanoMuse: 聊天气泡和通知使用同一起点。
        io.github.nanomuse.chat.TurnTimingStore.begin(sessionId, System.currentTimeMillis(), startedAt)
        conversationRuns.start(sessionId, startedAt, brief)
        val wasIdle = !shouldRunService()
        // [T-android-live-update-completed] Capture BEFORE mutating: a run
        // "begins" only on the empty → non-empty edge. A second concurrent
        // session joining an in-flight run must not restart the clock.
        val wasRunIdle = _activeSessions.value.isEmpty()
        _activeSessions.value = _activeSessions.value + sessionId
        if (onStop != null) {
            synchronized(streamCancellers) { streamCancellers[sessionId] = onStop }
        }
        // [T-android-overlay-reply-status-34599] Track which session is
        // driving the overlay so the tap-to-open intent lands in the
        // right chat. Clear the previous reply excerpt so the user
        // doesn't briefly see a stale reply attached to a fresh run.
        _currentSessionId.value = sessionId
        _lastReplyExcerpt.value = null
        _lastToolName.value = null
        _lastToolTitle.value = null
        _lastToolStatus.value = null
        // [T-android-live-update-completed] A new run supersedes any completed
        // resting state — drop the finish stamp so the notification goes back to
        // a live ticking timer instead of staying frozen at the previous total,
        // and re-anchor the clock so this run's duration starts from zero.
        if (wasRunIdle) {
            _lastTaskFinishedAtMs.value = null
            _currentRunStartedAtMs.value = SystemClock.elapsedRealtime()
        }
        Log.d(TAG, "Session activated: $sessionId (total: ${_activeSessions.value.size})")

        if (wasIdle) {
            startServiceIfNeeded()
        } else {
            updateService()
        }
    }

    /** nanoMuse: 脚本不能夺取正在聊天的会话状态或停止回调。 */
    @Synchronized fun tryStartExclusive(sessionId: String, onStop: () -> Unit, brief: String): Boolean {
        if (io.github.nanomuse.chat.SessionDeleteGuard.isDeleting(sessionId)) return false // nanoMuse: 删除门闩与脚本独占检查共用Tracker锁。
        if (sessionId in _activeSessions.value) return false
        setActive(sessionId, onStop, brief)
        return true
    }

    /** nanoMuse: 聊天必须提交本轮最终回答；独立脚本仍使用原有的退出结果。 */
    internal fun startChat(sessionId: String, brief: String, onStop: () -> Unit): io.github.nanomuse.chat.ChatTaskRun =
        io.github.nanomuse.chat.ChatTaskRun(sessionId, onStop).also { setActive(sessionId, it, brief) }

    /** nanoMuse: 停止后重试时，旧协程不能结束新任务或发布上一轮的回答。 */
    @Synchronized internal fun finishChat(run: io.github.nanomuse.chat.ChatTaskRun, isCancelled: Boolean) {
        if (!ownsChat(run)) return
        setInactive(run.sessionId, isCancelled)
    }

    /** nanoMuse: 忽略已取消或已被新一轮替代的错误回调。 */
    @Synchronized internal fun ownsChat(run: io.github.nanomuse.chat.ChatTaskRun): Boolean =
        streamCancellers[run.sessionId] === run

    /** nanoMuse: 释放独占必须匹配原停止回调，不能清除后来取得占用的会话。 */
    @Synchronized fun releaseExclusive(sessionId: String, owner: () -> Unit, failed: Boolean) {
        if (streamCancellers[sessionId] !== owner) return
        if (failed) markStreamError(sessionId)
        setInactive(sessionId)
    }

    /**
     * Marks a session as inactive. Stops the foreground service if no
     * sessions remain active *and* the user is no longer present in any
     * chat.
     */
    @Synchronized fun setInactive(sessionId: String, isCancelled: Boolean = false) { // nanoMuse: 手动停止不发成功通知。
        val wasActive = sessionId in _activeSessions.value
        _activeSessions.value = _activeSessions.value - sessionId
        val chatRun = synchronized(streamCancellers) { streamCancellers.remove(sessionId) } as? io.github.nanomuse.chat.ChatTaskRun
        val wasError = synchronized(pendingErrorFlag) { pendingErrorFlag.remove(sessionId) }
        // nanoMuse: 只有实际执行过的任务才能产生完成标记，限制缓存大小。
        val endedAt = SystemClock.elapsedRealtime() // nanoMuse: 完成后冻结，后续刷新不再走秒。
        val result = if (wasActive) conversationRuns.finish(sessionId, wasError, endedAt, isCancelled,
            chatRun?.takeUnless { isCancelled }?.outcome()) else null
        if (result != null) { // nanoMuse: 历史用时、对话标记和通知共享同一判定。
            val outcome = result.outcome
            io.github.nanomuse.chat.TurnTimingStore.finish(sessionId, System.currentTimeMillis(), endedAt,
                outcome == io.github.nanomuse.chat.TaskOutcome.FAILED, outcome == io.github.nanomuse.chat.TaskOutcome.STOPPED)
            if (_activeSessions.value.isEmpty() && outcome == io.github.nanomuse.chat.TaskOutcome.DONE) {
                publishLastReply(sessionId, chatRun?.finalText)
            }
        }
        Log.d(TAG, "Session deactivated: $sessionId (total: ${_activeSessions.value.size})")

        if (_activeSessions.value.isEmpty()) {
            _currentToolStatus.value = "Idle"
            _currentToolName.value = null
            _currentToolTitle.value = null
            _isToolRunning.value = false
            // [T-android-live-update-completed] Stamp the finish moment so the
            // ongoing notification can freeze its elapsed timer at the real task
            // duration instead of tracking service uptime. Only set when the
            // session was genuinely active — a defensive setInactive for a
            // never-started session must not fake a completion.
            if (wasActive) {
                _lastTaskFinishedAtMs.value = SystemClock.elapsedRealtime()
            }
            // [T-android-overlay-reply-status-34599] Preserve the last
            // tool outcome AND the last reply excerpt across stream
            // teardown so the overlay observer in
            // [AgentForegroundService] can flip into "completed" mode
            // and render ✓ / ✗ + the assistant's reply text. Cleared
            // when the user dismisses the overlay via [dismissOverlay]
            // or starts a fresh run via [setActive].
            // Tag the error outcome here if the stream finalized with
            // an error (markStreamError was called); otherwise keep
            // whatever the last tool reported (Success / Error / etc.)
            // so the glyph reflects the actual end state.
            // nanoMuse: 悬浮窗展示整轮结果，最后一次工具成功并不代表聊天成功。
            when (result?.outcome) {
                io.github.nanomuse.chat.TaskOutcome.STOPPED -> _lastToolOutcome.value = ToolOutcome.Cancelled
                io.github.nanomuse.chat.TaskOutcome.FAILED -> _lastToolOutcome.value = ToolOutcome.Error
                io.github.nanomuse.chat.TaskOutcome.DONE -> if (chatRun != null) _lastToolOutcome.value = ToolOutcome.Success
                null -> Unit
            }
        }
        // nanoMuse: 首页没有独立聊天路由。仅在前台短暂停留，不额外启动服务或发送提醒。
        if (shouldRunService()) updateService()
        else if (result != null) finishHomeNotification(result)
        else if (conversationRuns.notice(emptySet()).result == null) stopService()
        // nanoMuse: 同一任务在常驻卡片里已显示结果时，避免再发一条相同消息。
        val hasResultCard = _activeSessions.value.isEmpty() && sessionId in _presentSessions.value
        if (result != null && !isCancelled && !hasResultCard) completionListener?.invoke(result)
    }

    // nanoMuse: 不影响后台独立提醒，过期回调不能停掉新任务。
    private fun finishHomeNotification(result: io.github.nanomuse.chat.TaskResult) {
        val app = appContext as? com.openminis.app.MinisApp
        if (app?.isAppForeground() != true || io.github.nanomuse.routines.ScheduledRunScopes.isActive(result.sessionId)) {
            conversationRuns.clearResult(result.sessionId)
            stopService()
            return
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            synchronized(this) {
                if (!shouldRunService() && conversationRuns.expire(result)) stopService()
            }
        }, 6_000L)
    }

    /**
     * T180-bg-notif: caller marks the session's stream as having ended in
     * an error. Must be invoked BEFORE [setInactive] (the flag is consumed
     * inside setInactive). If never called, the completion listener fires
     * with `isError=false`.
     */
    fun markStreamError(sessionId: String) {
        synchronized(pendingErrorFlag) { pendingErrorFlag.add(sessionId) }
    }

    /**
     * T166: marks the user as present in a chat (composer is mounted,
     * messages list is rendering). Idempotent. Starts the foreground
     * service the first time presence is recorded so the process holds
     * at adj=200 across Home / app-switcher / lock-screen, even when no
     * stream is in flight.
     */
    @Synchronized fun setPresent(sessionId: String) { // nanoMuse: 与延迟收起和新任务启动串行。
        if (sessionId in _presentSessions.value) return
        val wasIdle = !shouldRunService()
        _presentSessions.value = _presentSessions.value + sessionId
        Log.d(TAG, "Presence set: $sessionId (present total: ${_presentSessions.value.size})")
        if (wasIdle) {
            startServiceIfNeeded()
        } else {
            updateService()
        }
    }

    /**
     * T166: counterpart of [setPresent]. Stops the foreground service
     * if both presence and streaming are now empty. Called from
     * MainActivity when the user leaves the chat route or the Activity
     * is paused.
     */
    @Synchronized fun setAbsent(sessionId: String) { // nanoMuse: 避免延迟收起与路由切换交错。
        if (sessionId !in _presentSessions.value) return
        _presentSessions.value = _presentSessions.value - sessionId
        conversationRuns.clearResult() // nanoMuse: 离开后不再显示上一轮完成状态。
        Log.d(TAG, "Presence cleared: $sessionId (present total: ${_presentSessions.value.size})")
        if (!shouldRunService()) {
            stopService()
        } else {
            updateService()
        }
    }

    /**
     * T166: clear all presence markers. Called only when MainActivity
     * is destroyed for real (not just paused) — Home press / lock
     * screen MUST keep presence so the FG service keeps the process
     * pinned at adj=200 across the user's brief absence. Backgrounding
     * is the entire scenario this exists to protect against.
     */
    @Synchronized fun clearPresence() { // nanoMuse: 与延迟收起共用状态锁。
        if (_presentSessions.value.isEmpty()) return
        _presentSessions.value = emptySet()
        conversationRuns.clearResult() // nanoMuse: 移除最近任务时一并清除完成提示。
        Log.d(TAG, "Presence cleared (all)")
        if (!shouldRunService()) {
            stopService()
        } else {
            updateService()
        }
    }

    /**
     * Invoke every registered stream-cancel callback. Called by
     * [AgentForegroundService] when the user taps the notification's
     * Stop action. Each VM's cancelStream() is responsible for ending
     * its streamJob + flipping canResume true (T13) so the user can
     * tap Resume later.
     *
     * Snapshot the map before iterating — the cancellers themselves
     * call back into [setInactive] which mutates [streamCancellers],
     * so iterating the live map would ConcurrentModificationException.
     */
    fun cancelAllActiveStreams() {
        val snapshot = synchronized(streamCancellers) { streamCancellers.values.toList() }
        Log.d(TAG, "cancelAllActiveStreams: dispatching to ${snapshot.size} session(s)")
        for (cancel in snapshot) {
            try {
                cancel()
            } catch (e: Exception) {
                Log.w(TAG, "stream canceller threw: ${e.message}")
            }
        }
    }

    /**
     * Returns whether a specific session is currently active.
     */
    fun isActive(sessionId: String): Boolean = sessionId in _activeSessions.value

    /**
     * Updates the current tool status displayed in the notification.
     * Legacy single-argument variant — leaves [currentToolName] and
     * [isToolRunning] untouched. New callers should prefer the overload
     * below so the notification can render a tool-specific icon and
     * progress indicator.
     */
    fun updateToolStatus(status: String) {
        _currentToolStatus.value = status
        if (_activeSessions.value.isNotEmpty()) {
            updateService()
        }
    }

    /**
     * T-bg-overlay phase 1: rich tool-status update. Pass [toolName] =
     * null + [isRunning] = false to clear (e.g. tool finished, between
     * turns). The FGS notification rebuilds when any of name / status /
     * running flag changes.
     */
    fun updateToolStatus(status: String, toolName: String?, isRunning: Boolean) {
        updateToolStatus(status, toolName, isRunning, toolTitle = null)
    }

    /**
     * [T-android-overlay-tool-title] Rich update that also carries the
     * model-supplied `tool_title`. When [toolTitle] is non-blank the
     * overlay label uses it directly (e.g. "Open Baidu home page") instead of the
     * static per-tool label ("Browser"). Pass null/blank to fall back to
     * the per-tool label (existing behavior).
     */
    fun updateToolStatus(status: String, toolName: String?, isRunning: Boolean, toolTitle: String?) {
        _currentToolStatus.value = status
        _currentToolName.value = toolName
        _currentToolTitle.value = toolTitle?.takeIf { it.isNotBlank() }
        _isToolRunning.value = isRunning
        // [T-overlay-glyph-typed-outcome] Starting a new tool clears the
        // previous outcome so the overlay glyph (which reads
        // lastToolOutcome) does not leak the prior result into the new
        // tool's "running" state.
        if (isRunning) _lastToolOutcome.value = ToolOutcome.Unknown
        if (_activeSessions.value.isNotEmpty()) {
            updateService()
        }
    }

    /**
     * T-bg-overlay phase 1: clear tool-running state without touching
     * [currentToolStatus]. Called when a tool block flips to
     * SUCCESS/FAILED/TIMEOUT/CANCELLED so the notification stops
     * showing an active progress bar.
     */
    fun clearToolRunning(outcome: ToolOutcome = ToolOutcome.Unknown) {
        if (!_isToolRunning.value && _currentToolName.value == null) return
        // Snapshot identity + status before wiping the live values so the
        // overlay's post-completion render has something concrete to show.
        // Only retain a status string when it's a real tool-status line
        // (not the "Idle" placeholder).
        _lastToolName.value = _currentToolName.value
        _lastToolTitle.value = _currentToolTitle.value
        _lastToolStatus.value = _currentToolStatus.value
            ?.takeIf { it.isNotBlank() && !it.equals("Idle", ignoreCase = true) }
        _currentToolName.value = null
        _currentToolTitle.value = null
        _isToolRunning.value = false
        _lastToolOutcome.value = outcome
        if (_activeSessions.value.isNotEmpty()) {
            updateService()
        }
    }

    private fun startServiceIfNeeded() {
        val context = appContext ?: run {
            Log.w(TAG, "Context not initialized, cannot start service")
            return
        }
        AgentForegroundService.startService(
            context,
            sessionCountForNotification(),
            statusForNotification(),
        )
    }

    private fun updateService() {
        if (AgentForegroundService.hasStatusObserver) return // nanoMuse: 已运行的服务按最新状态刷新，不再重启。
        val context = appContext ?: return
        AgentForegroundService.startService(
            context,
            sessionCountForNotification(),
            statusForNotification(),
        )
    }

    /**
     * Notification session count = streaming sessions if any, otherwise
     * presence count. The user sees "1 session — Streaming…" while a
     * turn runs, and "1 session — In session" while they're composing
     * but idle. Two-bucket display keeps the count honest without
     * double-counting a session that's both present and streaming.
     */
    private fun sessionCountForNotification(): Int =
        if (_activeSessions.value.isNotEmpty()) _activeSessions.value.size
        else _presentSessions.value.size

    /**
     * Tool status fallback: when nothing is streaming, expose "In session"
     * (or "Idle" if the user isn't even in a chat). The FG service is
     * still running because of presence, but the notification shouldn't
     * imply a tool is executing.
     *
     * T180-bg-notif: localize via context resources when the active set
     * is non-empty — the notification reads "1 task running" / "N tasks
     * running" instead of falling through to the per-tool English status.
     * Tool-specific status strings (e.g. "browser_use") still surface as
     * `_currentToolStatus.value` when set; otherwise we synthesize
     * "%d task(s) running".
     */
    private fun statusForNotification(): String {
        val ctx = appContext
        val activeCount = _activeSessions.value.size
        return when {
            activeCount > 0 -> {
                val tool = _currentToolStatus.value
                if (tool.isNotBlank() && tool != "Idle") {
                    tool
                } else if (ctx != null) {
                    if (activeCount == 1) {
                        ctx.getString(com.openminis.app.R.string.notif_one_task_running)
                    } else {
                        ctx.getString(com.openminis.app.R.string.notif_n_tasks_running, activeCount)
                    }
                } else {
                    if (activeCount == 1) "1 task running" else "$activeCount tasks running"
                }
            }
            _presentSessions.value.isNotEmpty() ->
                ctx?.getString(com.openminis.app.R.string.notif_in_session) ?: "In session"
            else -> "Idle"
        }
    }

    private fun stopService() {
        val context = appContext ?: run {
            Log.w(TAG, "Context not initialized, cannot stop service")
            return
        }
        AgentForegroundService.stopService(context)
        Log.d(TAG, "All sessions complete, service stopped")
    }
}
