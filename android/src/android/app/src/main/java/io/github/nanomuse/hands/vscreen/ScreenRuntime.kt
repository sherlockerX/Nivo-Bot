package io.github.nanomuse.hands.vscreen

import android.content.Context
import android.os.SystemClock
import com.openminis.app.sandbox.NativeOffloadRequest
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.account.AccountOperation
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.HandsRuns
import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 原Hands与兼容CLI共用的单副屏宿主，任务归属不接受模型自行声明。 */
object ScreenRuntime {
    private val monitor = Any()
    private val starts = ScreenStartGate()
    private var pendingStart: PendingStart? = null
    private val mutableScreen = MutableStateFlow<VirtualScreenController?>(null)
    val screen: StateFlow<VirtualScreenController?> = mutableScreen.asStateFlow()
    @Volatile private var controller: VirtualScreenController? = null
    private var closingRunId: String? = null
    @Volatile private var toolRunId: String? = null
    @Volatile private var lastToolUseAt = 0L
    @Volatile private var createdAt = 0L
    @Volatile private var appContext: Context? = null
    private val cleanup = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "nivo-screen-cleanup").apply { isDaemon = true }
    }

    /** 原命令返回后只保留宿主占位与账号凭证，不延长来宾令牌。 */
    private class PendingStart(val token: ScreenStartToken, val account: AccountOperation) {
        var invalidation: AutoCloseable? = null
        var isForegroundReady = false
    }

    init {
        cleanup.scheduleWithFixedDelay({
            val current = controller ?: return@scheduleWithFixedDelay
            val now = SystemClock.elapsedRealtime()
            val hasExpired = now - createdAt >= 30 * 60_000L
            val isIdle = toolRunId == current.runId && now - lastToolUseAt >= 60_000 &&
                current.control in setOf(ScreenControl.RUNNING, ScreenControl.OBSERVING)
            // 清理绑定捕获的run，旧计时器不能停止同聊天的新屏幕。
            if (hasExpired || isIdle) HandsRuns.stop(current.runId, "screen session expired")
        }, 5, 5, TimeUnit.SECONDS)
    }

    /** 任务先建立可取消占位，随后才能认领Hands、释放旧工具屏或等待FGS。 */
    internal fun reserveTask(
        context: Context,
        sessionId: String,
        runId: String,
        validateOrigin: () -> Unit,
    ): ScreenStartToken = synchronized(monitor) {
        validateOrigin()
        check(!Hands.active.value) { "BUSY" }
        check(closingRunId == null) { "DISPLAY_CLOSING" }
        controller?.let { requireReplaceable(it, sessionId) }
        reserveLocked(context, sessionId, runId)
    }

    /** 启动的短状态发布与取消共用边界，内部不得等待Binder或前台服务。 */
    internal fun <T> withStart(token: ScreenStartToken, block: () -> T): T = synchronized(monitor) {
        requireStartLocked(token)
        block()
    }

    /** FGS成功回执与占位必须同时有效，迟到回执不能重新授权。 */
    internal fun startForeground(context: Context, token: ScreenStartToken) {
        withStart(token) { Unit }
        ScreenForegroundService.start(context, token.runId)
        synchronized(monitor) { requireStartLocked(token).isForegroundReady = true }
    }

    /** 已由宿主确认的聊天任务取得屏幕；创建及预览发布都重验占位。 */
    fun start(context: Context, sessionId: String, runId: String): VirtualScreenController {
        val token = synchronized(monitor) {
            pendingStart?.token?.takeIf { it.sessionId == sessionId && it.runId == runId }
                ?: error("SCREEN_START_NOT_RESERVED")
        }
        try {
            val next = synchronized(monitor) {
                val pending = requireStartLocked(token)
                check(pending.isForegroundReady) { "FOREGROUND_NOT_READY" }
                requireEnabled(context)
                check(closingRunId == null) { "DISPLAY_CLOSING" }
                check(controller == null) { "BUSY" }
                VirtualScreenController(context.applicationContext, sessionId, runId).also {
                    createdAt = SystemClock.elapsedRealtime()
                    controller = it
                }
            }
            next.connect()
            synchronized(monitor) {
                requireStartLocked(token)
                check(controller === next && closingRunId == null) { "CONTROL_CHANGED" }
                mutableScreen.value = next
            }
            return next
        } catch (problem: Throwable) {
            release(runId)
            throw problem
        } finally {
            finishStart(token)
        }
    }

    /** 工具只能取得真实宿主登记的会话，不借用另一会话的画面或控制权。 */
    fun forTool(context: Context, request: NativeOffloadRequest): VirtualScreenController {
        val token = synchronized(monitor) {
            val sessionId = ScreenCallRegistry.requireSession(request)
            check(!Hands.active.value) { "SCREEN_TASK_OWNS_DISPLAY" }
            check(starts.current() == null) { "DISPLAY_PREPARING" }
            controller?.let {
                check(it.ownerSessionId == sessionId) { "BUSY" }
                check(mutableScreen.value === it && closingRunId == null) { "DISPLAY_PREPARING" }
                lastToolUseAt = SystemClock.elapsedRealtime()
                return it
            }
            reserveLocked(context, sessionId, UUID.randomUUID().toString())
        }
        var hasStarted = false
        try {
            startForeground(context, token)
            val next = start(context, token.sessionId, token.runId)
            synchronized(monitor) {
                check(controller === next && mutableScreen.value === next &&
                    next.control != ScreenControl.STOPPED) { "CONTROL_CHANGED" }
                toolRunId = token.runId
                lastToolUseAt = SystemClock.elapsedRealtime()
            }
            hasStarted = true
            return next
        } finally {
            try {
                if (!hasStarted) release(token.runId)
            } finally {
                finishStart(token)
            }
        }
    }

    /** UI只取得当前宿主对象，所有人工按钮仍需校验具体runId。 */
    fun current(): VirtualScreenController? = controller

    /** FGS不根据暂时没有controller猜测旧通知是否能被替换。 */
    internal fun isStarting(runId: String): Boolean = synchronized(monitor) {
        starts.isCurrent(runId) && pendingStart?.account?.isCurrent() == true
    }

    /** 同步撤销在途启动，等待FGS的线程也会立即收到取消。 */
    internal fun cancelStart(runId: String) {
        synchronized(monitor) { starts.cancelRun(runId) }
        ScreenForegroundService.cancelPending(runId)
    }

    /** 原启动最后归还占位，关闭监听不能清除另一run的账号凭证。 */
    internal fun finishStart(token: ScreenStartToken) {
        val listener = synchronized(monitor) {
            if (pendingStart?.token !== token) return
            val previous = pendingStart
            pendingStart = null
            starts.finish(token)
            previous?.invalidation
        }
        listener?.close()
    }

    /** 释放自己的屏幕，过期finally不能释放后来启动的任务。 */
    fun release(runId: String) {
        cancelStart(runId)
        val removed = synchronized(monitor) {
            if (closingRunId == runId) return
            controller?.takeIf { it.runId == runId }?.also {
                closingRunId = runId
                mutableScreen.value = null
                if (toolRunId == runId) toolRunId = null
            }
        }
        removed?.cancelInputs()
        try {
            removed?.close()
        } finally {
            appContext?.let { ScreenForegroundService.stop(it, runId) }
            synchronized(monitor) {
                if (removed != null && controller === removed) controller = null
                if (closingRunId == runId) closingRunId = null
            }
        }
    }

    /** 自动工具屏可让位于同一聊天的新任务，人工接管及其他聊天不能被抢占。 */
    internal fun prepareTask(token: ScreenStartToken) {
        val previous = synchronized(monitor) {
            requireStartLocked(token)
            check(closingRunId == null) { "DISPLAY_CLOSING" }
            controller?.also { requireReplaceable(it, token.sessionId) }
        }
        previous?.let { release(it.runId) }
        withStart(token) { Unit }
    }

    /** 生命周期回调立即拒绝本地新输入，再由后台等待Binder与显示销毁。 */
    fun releaseAsync(runId: String) {
        cancelStart(runId)
        controller?.takeIf { it.runId == runId }?.cancelInputs()
        cleanup.execute { release(runId) }
    }

    /** 停止生成和聊天关闭同时覆盖尚未有controller或任务状态的启动。 */
    fun stopSession(sessionId: String) {
        val runIds = synchronized(monitor) {
            listOfNotNull(starts.cancelSession(sessionId),
                controller?.takeIf { it.ownerSessionId == sessionId }?.runId,
                HandsRuns.runIdForSession(sessionId)).toSet()
        }
        runIds.forEach { HandsRuns.stop(it) }
    }

    /** 设置关闭、授权撤销和账号变化撤销所有输入及在途启动。 */
    fun stopAll() {
        val runIds = synchronized(monitor) {
            listOfNotNull(starts.cancelAll(), controller?.runId, HandsRuns.currentRunId()).toSet()
        }
        runIds.forEach { HandsRuns.stop(it) }
    }

    private fun reserveLocked(context: Context, sessionId: String, runId: String): ScreenStartToken {
        requireEnabled(context)
        val account = AccountData.captureOperation().also { it.requireCurrent() }
        val token = starts.reserve(sessionId, runId)
        val pending = PendingStart(token, account)
        pendingStart = pending
        appContext = context.applicationContext
        try {
            pending.invalidation = account.onInvalidated { HandsRuns.stop(runId, "account changed") }
            requireStartLocked(token)
            return token
        } catch (problem: Throwable) {
            finishStart(token)
            throw problem
        }
    }

    private fun requireStartLocked(token: ScreenStartToken): PendingStart {
        starts.requireCurrent(token)
        val pending = pendingStart?.takeIf { it.token === token } ?: error("CONTROL_CHANGED")
        pending.account.requireCurrent()
        return pending
    }

    private fun requireEnabled(context: Context) {
        check(Hands.enabled(context)) { "HANDS_DISABLED" }
        check(ScreenPreferences.isDisclosureAccepted(context)) { "SCREEN_DISCLOSURE_REQUIRED" }
        check(ScreenPreferences.allowedPackages(context).isNotEmpty()) { "APP_AUTHORIZATION_REQUIRED" }
        AccountData.requireAvailable()
    }

    private fun requireReplaceable(current: VirtualScreenController, sessionId: String) {
        check(current.ownerSessionId == sessionId && current.runId == toolRunId &&
            current.control in setOf(ScreenControl.RUNNING, ScreenControl.OBSERVING)) { "BUSY" }
    }
}
