package io.github.nanomuse.hands.vscreen.platform

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Surface
import com.openminis.app.BuildConfig
import com.openminis.app.logging.AppLogger
import com.openminis.app.offload.ShizukuManager
import rikka.shizuku.Shizuku
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 同步副屏客户端，所有方法在工作线程调用；lease/revoke可与长手势并行。
 * 宿主每秒续约，deadline使用SystemClock.elapsedRealtime，最长有效期为5秒。
 * 绑定骨架参考agent-vscreen的VScreenRemoteDisplay.kt:92-129。
 * 上游Copyright (c) 2026 kilolonion，MIT许可，完整许可见NOTICE。
 */
class VirtualScreenClient : AutoCloseable {
    private data class LocalLease(val epoch: Long, val deadline: Long)

    /** 每个回调持有独立绑定代次，旧服务死亡不会清除新服务状态。 */
    private inner class ServiceBinding(
        val attempt: ScreenBindingAttempt,
        val args: Shizuku.UserServiceArgs,
    ) : ServiceConnection {
        var remote: IBinder? = null
        var deathRecipient: IBinder.DeathRecipient? = null
        var isBindDispatched = false

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            acceptBinding(this, service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            invalidateBinding(this, "SERVICE_DISCONNECTED")
        }
    }

    private val stateLock = Any()
    private val actionLock = Any()
    private val lifecycleLock = Any()
    private val connectLock = Any()
    private val disconnectLock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val hostToken = Binder()
    private val calls = ThreadPoolExecutor(0, 3, 30, TimeUnit.SECONDS, SynchronousQueue()) { task ->
        Thread(task, "nivo-vscreen-rpc").apply { isDaemon = true }
    }
    @Volatile private var binder: IBinder? = null
    @Volatile private var screen: ScreenInfo? = null
    @Volatile private var leaseState: LocalLease? = null
    @Volatile private var observedTop: TopInfo? = null
    @Volatile private var runId: String? = null
    @Volatile private var hasClosed = false
    @Volatile private var hasHandshake = false
    private var activeBinding: ServiceBinding? = null
    private var isDisconnecting = false

    /** 绑定已有Shizuku协议后端，按包版本及协议版本淘汰旧UserService。 */
    fun connect(context: Context): Result<Unit> = result {
        checkWorkerThread()
        synchronized(connectLock) { connectService(context.applicationContext) }
    }

    private fun connectService(context: Context) {
        synchronized(lifecycleLock) {
            requireOpenLifecycle()
            if (binder?.isBinderAlive == true && hasHandshake) return
            activeBinding?.let { invalidateBinding(it, "SERVICE_DISCONNECTED") }
        }
        ShizukuManager.refresh()
        if (!ShizukuManager.isReady() || !Shizuku.pingBinder()) throw ScreenFailure("PERMISSION_REVOKED")
        if (Shizuku.getVersion() < 13) throw ScreenFailure("USER_SERVICE_UNAVAILABLE")
        val attempt = ScreenBindingAttempt(SystemClock.elapsedRealtime(), BIND_TIMEOUT_MS, BIND_TIMEOUT_CODE)
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, VirtualScreenUserService::class.java.name))
            .daemon(false).processNameSuffix("hands_vscreen").debuggable(false)
            .tag("hands-vscreen-${Process.myUid()}-${attempt.tag}")
            .version(BuildConfig.VERSION_CODE * 100 + ScreenProtocol.VERSION)
        val candidate = ServiceBinding(attempt, args)
        try {
            synchronized(lifecycleLock) {
                requireOpenLifecycle()
                activeBinding = candidate
                logBinding(candidate, "queued")
                if (!main.post { dispatchBinding(candidate) }) throw ScreenFailure("SERVICE_DISCONNECTED")
            }
            attempt.awaitConnection(SystemClock::elapsedRealtime)?.let { throw ScreenFailure(it) }
            synchronized(lifecycleLock) { requireCurrentBinding(candidate) }
            rpc(ScreenProtocol.HELLO, write = {
                it.writeInt(ScreenProtocol.VERSION); it.writeString(context.packageName); it.writeStrongBinder(hostToken)
            }, read = {
                if (it.readInt() != ScreenProtocol.VERSION) throw ScreenFailure("PROTOCOL_MISMATCH")
                if (it.readInt() !in setOf(0, 2000)) throw ScreenFailure("SERVICE_UID_UNCONFIRMED")
            })
            synchronized(lifecycleLock) {
                requireCurrentBinding(candidate)
                hasHandshake = true
            }
            logBinding(candidate, "ready")
        } catch (failure: Throwable) {
            invalidateBinding(candidate, (failure as? ScreenFailure)?.code ?: "SERVICE_DISCONNECTED", failure)
            throw failure
        }
    }

    private fun dispatchBinding(candidate: ServiceBinding) {
        val canDispatch = synchronized(lifecycleLock) {
            activeBinding === candidate && !hasClosed && !isDisconnecting &&
                candidate.attempt.beginDispatch(SystemClock.elapsedRealtime())
        }
        if (!canDispatch) {
            invalidateBinding(candidate, BIND_TIMEOUT_CODE)
            return
        }
        logBinding(candidate, "dispatched")
        try {
            // SDK回调集合不支持并发修改，绑定与清理都交给同一主线程队列。
            candidate.isBindDispatched = true
            Shizuku.bindUserService(candidate.args, candidate)
        } catch (failure: Throwable) {
            val code = if (failure is SecurityException) "PERMISSION_REVOKED" else "SERVICE_BIND_FAILED"
            invalidateBinding(candidate, code, failure)
        }
    }

    private fun acceptBinding(candidate: ServiceBinding, service: IBinder?) {
        try {
            synchronized(lifecycleLock) {
                if (activeBinding !== candidate || hasClosed || isDisconnecting) {
                    throw ScreenFailure("SERVICE_DISCONNECTED")
                }
                if (candidate.remote === service && candidate.attempt.isConnected()) return
                val remote = service?.takeIf { it.isBinderAlive } ?: throw ScreenFailure("SERVICE_DISCONNECTED")
                val death = IBinder.DeathRecipient { invalidateBinding(candidate, "SERVICE_DISCONNECTED") }
                remote.linkToDeath(death, 0)
                candidate.remote = remote
                candidate.deathRecipient = death
                if (!candidate.attempt.acceptConnected(SystemClock.elapsedRealtime())) {
                    throw ScreenFailure(BIND_TIMEOUT_CODE)
                }
                binder = remote
            }
            logBinding(candidate, "connected")
        } catch (failure: Throwable) {
            invalidateBinding(candidate, (failure as? ScreenFailure)?.code ?: "SERVICE_DISCONNECTED", failure)
        }
    }

    private fun requireOpenLifecycle() {
        if (hasClosed) throw ScreenFailure("CLIENT_CLOSED")
        if (isDisconnecting) throw ScreenFailure("BUSY")
    }

    private fun requireCurrentBinding(candidate: ServiceBinding) {
        requireOpenLifecycle()
        if (activeBinding !== candidate || !candidate.attempt.isConnected() || binder?.isBinderAlive != true) {
            throw ScreenFailure("SERVICE_DISCONNECTED")
        }
    }

    private fun invalidateBinding(candidate: ServiceBinding, code: String, failure: Throwable? = null) {
        candidate.attempt.cancel(code)
        val wasCurrent = synchronized(lifecycleLock) {
            val isCurrent = activeBinding === candidate
            if (isCurrent) {
                activeBinding = null
                clearState()
            }
            // 清理先进入主线程队列，之后才允许新的绑定进入同一队列。
            scheduleBindingCleanup(candidate)
            isCurrent
        }
        if (wasCurrent) logBinding(candidate, if (code == BIND_TIMEOUT_CODE) "timeout" else "cancelled", failure)
    }

    private fun scheduleBindingCleanup(candidate: ServiceBinding) {
        // 即使已经在主线程也延后，避免在SDK遍历回调集合时修改该集合。
        if (!main.post {
                candidate.attempt.cleanup(
                    detach = {
                        unlinkBindingDeath(candidate)
                        if (candidate.isBindDispatched) Shizuku.unbindUserService(candidate.args, candidate, false)
                    },
                    destroy = {
                        if (candidate.isBindDispatched) Shizuku.unbindUserService(candidate.args, candidate, true)
                    },
                ).onFailure { logBinding(candidate, "cleanup_failed", it) }
            }) {
            logBinding(candidate, "cleanup_queue_closed")
        }
    }

    private fun unlinkBindingDeath(candidate: ServiceBinding) {
        val remote = candidate.remote ?: return
        val death = candidate.deathRecipient ?: return
        runCatching { remote.unlinkToDeath(death, 0) }
    }

    private fun logBinding(candidate: ServiceBinding, phase: String, failure: Throwable? = null) {
        val elapsed = candidate.attempt.elapsedMs(SystemClock.elapsedRealtime())
        val exception = failure?.let { " exception=${it.javaClass.simpleName}" }.orEmpty()
        AppLogger.info(LOG_TAG, "bind=$phase elapsedMs=$elapsed$exception")
    }

    /** Surface由宿主ImageReader持有，服务收到独立引用；失败时宿主自行关闭ImageReader。 */
    fun create(surface: Surface, width: Int, height: Int, density: Int, runId: String): Result<ScreenInfo> = result {
        synchronized(actionLock) {
            requireScreenRule(ScreenServiceRules.size(width, height, density))
            if (screen != null) throw ScreenFailure("BUSY")
            val created = rpc(ScreenProtocol.CREATE, write = {
                it.writeStrongBinder(hostToken); it.writeString(runId)
                it.writeInt(width); it.writeInt(height); it.writeInt(density)
                it.writeLong(SystemClock.elapsedRealtime() + RPC_TIMEOUT_MS)
                surface.writeToParcel(it, 0)
            }, read = ScreenProtocol::readInfo)
            synchronized(stateLock) {
                screen = created; this.runId = runId; leaseState = null; observedTop = null
            }
            created
        }
    }

    /** 明确续约，不能把已撤销epoch重新激活；更换epoch后必须重新观察。 */
    fun lease(epoch: Long, deadlineElapsedMs: Long): Result<Unit> = result {
        val request = header(requireLease = false).copy(epoch = epoch, deadline = deadlineElapsedMs)
        rpc(ScreenProtocol.LEASE, write = { ScreenProtocol.writeHeader(it, request) }, read = { }, failureTarget = request)
        synchronized(stateLock) {
            if (screen?.generation != request.generation) throw ScreenFailure("CONTROL_CHANGED")
            if (leaseState?.epoch != epoch) observedTop = null
            leaseState = LocalLease(epoch, deadlineElapsedMs)
        }
    }

    /** 获取副屏顶层任务作为后续坐标动作依据；空副屏component为null。 */
    fun observeTop(): Result<TopInfo> = result {
        synchronized(actionLock) {
            val request = header(requireLease = false)
            rpc(ScreenProtocol.OBSERVE, write = { ScreenProtocol.writeHeader(it, request) }, read = ScreenProtocol::readTop, failureTarget = request)
                .also { updateObserved(request, it) }
        }
    }

    /** 节点写入前后瞬时核验短租约和任务落点，不提供跨Accessibility调用的原子保证。 */
    fun validateTarget(expectation: ScreenExpectation): Result<Unit> = result {
        synchronized(actionLock) {
            val request = header(requireLease = true, expectation)
            if (request.observedComponent == null) throw ScreenFailure("REREAD_REQUIRED")
            rpc(ScreenProtocol.VALIDATE, write = { ScreenProtocol.writeHeader(it, request) }, read = { }, failureTarget = request)
        }
    }

    /** 启动已解析的launcher，或绑定到明确组件的HTTP/HTTPS页面。 */
    fun launch(component: ComponentName, uri: Uri? = null, expectation: ScreenExpectation? = null): Result<TopInfo> = result {
        synchronized(actionLock) {
            val request = header(requireLease = true, expectation)
            rpc(ScreenProtocol.LAUNCH, write = {
                ScreenProtocol.writeHeader(it, request)
                it.writeString(component.flattenToString()); it.writeString(uri?.toString())
            }, read = ScreenProtocol::readTop, failureTarget = request).also { updateObserved(request, it) }
        }
    }

    /** 只接受宿主已解析组件、没有授权标志与extras的网页ACTION_VIEW。 */
    fun launchIntent(intent: Intent, expectation: ScreenExpectation? = null): Result<TopInfo> {
        val component = intent.component ?: return Result.failure(ScreenFailure("UNSUPPORTED_INTENT"))
        val uri = intent.data ?: return Result.failure(ScreenFailure("UNSUPPORTED_INTENT"))
        val hasUnsafeFields = intent.extras?.isEmpty == false || intent.clipData != null || intent.selector != null || intent.flags != 0
        if (intent.action != Intent.ACTION_VIEW || uri.scheme !in setOf("http", "https") || hasUnsafeFields) {
            return Result.failure(ScreenFailure("UNSUPPORTED_INTENT"))
        }
        return launch(component, uri, expectation)
    }

    /** 在副屏像素坐标处点击，durationMs较大时为有界长按。 */
    fun tap(x: Int, y: Int, durationMs: Long = 60, expectation: ScreenExpectation? = null): Result<Unit> = mutate(ScreenProtocol.TAP, expectation) {
        it.writeInt(x); it.writeInt(y); it.writeLong(durationMs)
    }

    /** 执行副屏单指滑动；撤销和过期都会取消未完成手势。 */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300, expectation: ScreenExpectation? = null): Result<Unit> = mutate(ScreenProtocol.SWIPE, expectation) {
        it.writeInt(x1); it.writeInt(y1); it.writeInt(x2); it.writeInt(y2); it.writeLong(durationMs)
    }

    /** 返回事件带有副屏displayId。 */
    fun back(expectation: ScreenExpectation? = null): Result<Unit> = mutate(ScreenProtocol.KEY, expectation) { it.writeInt(KeyEvent.KEYCODE_BACK) }

    /** 回车事件带有副屏displayId。 */
    fun enter(expectation: ScreenExpectation? = null): Result<Unit> = mutate(ScreenProtocol.KEY, expectation) { it.writeInt(KeyEvent.KEYCODE_ENTER) }

    /** 先撤销本地排队动作，再通知服务；不会等待客户端动作锁。 */
    fun revoke(): Result<Unit> = result {
        val request = header(requireLease = false)
        synchronized(stateLock) { leaseState = null; observedTop = null }
        rpc(ScreenProtocol.REVOKE, write = { ScreenProtocol.writeHeader(it, request) }, read = { }, failureTarget = request)
    }

    /** 服务释放显示后，宿主才关闭自己的ImageReader和画面线程。 */
    fun release(): Result<Unit> = result {
        if (screen == null) return@result
        val request = header(requireLease = false)
        synchronized(stateLock) { leaseState = null; observedTop = null }
        try {
            rpc(ScreenProtocol.RELEASE, write = { ScreenProtocol.writeHeader(it, request) }, read = { }, failureTarget = request)
        } finally {
            synchronized(stateLock) { screen = null; runId = null }
        }
    }

    /** 显式销毁UserService绑定；可重新connect取得全新屏幕与租约。 */
    fun disconnect(): Result<Unit> = result {
        checkWorkerThread()
        synchronized(disconnectLock) {
            val candidate = synchronized(lifecycleLock) {
                isDisconnecting = true
                activeBinding?.also { it.attempt.cancel("SERVICE_DISCONNECTED") }
            }
            try {
                release().getOrThrow()
            } finally {
                synchronized(lifecycleLock) {
                    activeBinding = null
                    clearState()
                    candidate?.let(::scheduleBindingCleanup)
                    isDisconnecting = false
                }
                candidate?.let { logBinding(it, "cancelled") }
            }
        }
    }

    /** 结束客户端生命周期；调用方应在工作线程中执行。 */
    override fun close() {
        val shouldClose = synchronized(lifecycleLock) {
            if (hasClosed) false else {
                hasClosed = true
                activeBinding?.attempt?.cancel("CLIENT_CLOSED")
                true
            }
        }
        if (!shouldClose) return
        try { disconnect() } finally { calls.shutdownNow() }
    }

    private fun mutate(code: Int, expectation: ScreenExpectation?, payload: (Parcel) -> Unit): Result<Unit> = result {
        synchronized(actionLock) {
            val request = header(requireLease = true, expectation)
            if (request.observedComponent == null) throw ScreenFailure("REREAD_REQUIRED")
            rpc(code, write = { ScreenProtocol.writeHeader(it, request); payload(it) }, read = { }, failureTarget = request)
        }
    }

    private fun header(requireLease: Boolean, expectation: ScreenExpectation? = null): ScreenHeader = synchronized(stateLock) {
        val current = screen ?: throw ScreenFailure("NO_DISPLAY")
        val active = leaseState
        if (requireLease && active == null) throw ScreenFailure("NO_LEASE")
        if (expectation != null) requireScreenRule(ScreenServiceRules.expectation(
            current.generation, expectation.generation, active?.epoch ?: 0, expectation.epoch))
        val now = SystemClock.elapsedRealtime()
        if (requireLease && now >= active!!.deadline) throw ScreenFailure("LEASE_EXPIRED")
        ScreenHeader(hostToken, runId ?: throw ScreenFailure("NO_DISPLAY"), current.displayId,
            current.generation, active?.epoch ?: 0, active?.deadline ?: now + RPC_TIMEOUT_MS,
            UUID.randomUUID().toString(), expectation?.taskId ?: observedTop?.taskId ?: -1,
            if (expectation != null) expectation.component?.flattenToString() else observedTop?.component?.flattenToString())
    }

    private fun <T> rpc(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T, failureTarget: ScreenHeader? = null): T {
        checkWorkerThread()
        if (code != ScreenProtocol.HELLO && !hasHandshake) throw ScreenFailure("SERVICE_DISCONNECTED")
        val remote = binder?.takeIf { it.isBinderAlive } ?: throw ScreenFailure("SERVICE_DISCONNECTED")
        val task = calls.submit<T> {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(ScreenProtocol.DESCRIPTOR)
                write(data)
                if (!remote.transact(code, data, reply, 0)) throw ScreenFailure("PROTOCOL_MISMATCH")
                reply.readException()
                reply.readString()?.let { throw ScreenFailure(it) }
                read(reply)
            } finally { data.recycle(); reply.recycle() }
        }
        return try {
            task.get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (failure: TimeoutException) {
            // Binder调用不能可靠取消；不重试动作，旧请求仍受服务deadline和租约约束。
            sendRevocation(remote, failureTarget)
            synchronized(stateLock) {
                val canInvalidate = failureTarget == null || ScreenServiceRules.shouldInvalidateLocal(
                    screen?.generation ?: 0, failureTarget.generation, leaseState?.epoch ?: 0, failureTarget.epoch)
                if (binder === remote && canInvalidate) { leaseState = null; observedTop = null }
            }
            throw ScreenFailure("ACTION_STATUS_UNKNOWN", cause = failure)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }

    private fun updateObserved(request: ScreenHeader, top: TopInfo) = synchronized(stateLock) {
        if (screen?.generation != request.generation || leaseState?.epoch != request.epoch.takeIf { it != 0L }) {
            throw ScreenFailure("CONTROL_CHANGED")
        }
        observedTop = top
    }

    private fun sendRevocation(remote: IBinder, request: ScreenHeader?) {
        if (request == null || request.epoch <= 0) return
        runCatching {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(ScreenProtocol.DESCRIPTOR)
                ScreenProtocol.writeHeader(data, request)
                remote.transact(ScreenProtocol.REVOKE, data, null, IBinder.FLAG_ONEWAY)
            } finally { data.recycle() }
        }
    }

    private fun clearState() = synchronized(stateLock) {
        binder = null; screen = null; runId = null; leaseState = null; observedTop = null; hasHandshake = false
    }

    private fun checkWorkerThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) throw ScreenFailure("MAIN_THREAD_CALL_UNSUPPORTED")
    }

    private fun <T> result(block: () -> T): Result<T> = runCatching(block).recoverCatching { failure ->
        throw when (failure) {
            is ScreenFailure -> failure
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                ScreenFailure("SERVICE_DISCONNECTED", cause = failure)
            }
            is SecurityException -> ScreenFailure("PERMISSION_REVOKED", cause = failure)
            else -> ScreenFailure("PLATFORM_OPERATION_FAILED", cause = failure)
        }
    }

    companion object {
        private const val LOG_TAG = "VirtualScreenBinding"
        private const val BIND_TIMEOUT_MS = 30_000L
        private const val BIND_TIMEOUT_CODE = "SERVICE_BIND_TIMEOUT"
        private const val RPC_TIMEOUT_MS = 4_000L
    }
}
