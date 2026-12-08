package io.github.nanomuse.hands.vscreen.platform

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import com.openminis.app.BuildConfig
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Shizuku加载的有限Binder服务；不是Android Service，不在Manifest中导出。
 * 每个服务进程只持有一块屏幕，宿主死亡后撤销输入并释放显示。
 * Binder结构参考agent-vscreen，Copyright (c) 2026 kilolonion，MIT许可，见NOTICE。
 */
class VirtualScreenUserService @JvmOverloads constructor(private val base: Context? = null) : Binder() {
    private data class Lease(val epoch: Long = 0, val deadline: Long = 0, val isAllowed: Boolean = false)

    /** 控制代际作为不可变快照整体替换，避免多个volatile字段交叉读写。 */
    private class Session(
        val runId: String,
        val owned: PrivilegedDisplay.Owned,
        val resourceDeadline: ResourceDeadline,
    ) {
        @Volatile var lease = Lease()
        val acceptedRequests = LinkedHashSet<String>()
    }

    private val displayPlatform = PrivilegedDisplay(base)
    private val tasks = PrivilegedTasks()
    private val input = PrivilegedInput()
    private val actionLock = Any()
    private val stateLock = Any()
    private val cleanup = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "nivo-vscreen-cleanup").apply { isDaemon = true }
    }
    @Volatile private var session: Session? = null
    @Volatile private var host: IBinder? = null
    @Volatile private var hostPid = -1
    private var hostDeath: IBinder.DeathRecipient? = null

    init {
        // 服务独立检查资源寿命，宿主被后台冻结但Binder仍存活时也会到期释放。
        cleanup.scheduleWithFixedDelay({
            if (host?.isBinderAlive == false) invalidateHost()
            val current = session
            if (current?.resourceDeadline?.isExpired(SystemClock.elapsedRealtime()) == true) {
                // release先撤销输入，再等待动作退出，不持有stateLock等待actionLock。
                runCatching { release(current) }
            }
        }, 250, 250, TimeUnit.MILLISECONDS)
    }

    /** 所有普通事务先核对系统查询出的应用UID，再清除调用身份执行特权动作。 */
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) { reply?.writeString(ScreenProtocol.DESCRIPTOR); return true }
        if (code == ScreenProtocol.DESTROY) return destroyService()
        if (code !in ScreenProtocol.HELLO..ScreenProtocol.VALIDATE) return super.onTransact(code, data, reply, flags)
        if (reply == null && code != ScreenProtocol.REVOKE) return false
        data.enforceInterface(ScreenProtocol.DESCRIPTOR)
        checkCallingApp()
        if (data.dataSize() > 65_536) throw SecurityException("Oversized request")
        val callerPid = getCallingPid()
        val identity = clearCallingIdentity()
        val result = Parcel.obtain()
        try {
            dispatch(code, data, result, callerPid)
            if (data.dataAvail() != 0) throw ScreenFailure("INVALID_PROTOCOL")
            reply?.writeNoException()
            reply?.writeString(null)
            reply?.appendFrom(result, 0, result.dataSize())
        } catch (failure: Throwable) {
            reply?.writeNoException()
            reply?.writeString(errorCode(failure))
        } finally {
            result.recycle()
            restoreCallingIdentity(identity)
        }
        return true
    }

    private fun dispatch(code: Int, data: Parcel, reply: Parcel, callerPid: Int) {
        if (code == ScreenProtocol.HELLO) { hello(data, reply, callerPid); return }
        if (code == ScreenProtocol.CREATE) { create(data, reply, callerPid); return }
        val header = ScreenProtocol.readHeader(data)
        val current = checkSession(header, callerPid)
        if (code in setOf(ScreenProtocol.LEASE, ScreenProtocol.OBSERVE, ScreenProtocol.REVOKE,
                ScreenProtocol.RELEASE, ScreenProtocol.VALIDATE)) requireEnd(data)
        when (code) {
            ScreenProtocol.LEASE -> renew(current, header)
            ScreenProtocol.OBSERVE -> ScreenProtocol.writeTop(reply, synchronized(actionLock) {
                checkResourceDeadline(current)
                displayPlatform.validate(current.owned)
                tasks.top(header.displayId).also { it.packageName?.let(tasks::checkUserConflict) }
            })
            ScreenProtocol.REVOKE -> revoke(current, header.epoch)
            ScreenProtocol.RELEASE -> release(current)
            ScreenProtocol.VALIDATE -> synchronized(actionLock) {
                checkLive(current, header)
                checkObservedTop(current, header)
                checkLease(current, header)
            }
            else -> action(code, data, reply, current, header)
        }
    }

    private fun hello(data: Parcel, reply: Parcel, callerPid: Int) {
        if (data.readInt() != ScreenProtocol.VERSION || data.readString() != BuildConfig.APPLICATION_ID) {
            throw ScreenFailure("PROTOCOL_MISMATCH")
        }
        val token = data.readStrongBinder() ?: throw ScreenFailure("INVALID_PROTOCOL")
        requireEnd(data)
        synchronized(stateLock) {
            if (host != null && host != token) throw ScreenFailure("BUSY")
            if (host == null) {
                val death = IBinder.DeathRecipient { invalidateHost() }
                token.linkToDeath(death, 0)
                host = token
                hostPid = callerPid
                hostDeath = death
            }
        }
        reply.writeInt(ScreenProtocol.VERSION)
        reply.writeInt(Process.myUid())
    }

    private fun create(data: Parcel, reply: Parcel, callerPid: Int) {
        checkHost(data.readStrongBinder(), callerPid)
        val runId = data.readString().orEmpty()
        val width = data.readInt()
        val height = data.readInt()
        val density = data.readInt()
        val deadline = data.readLong()
        val surface = Surface.CREATOR.createFromParcel(data)
        var hasTransferred = false
        try {
            requireEnd(data)
            if (runId.isBlank() || runId.length > 128 || runId.any { it.isISOControl() }) throw ScreenFailure("INVALID_RUN_ID")
            val now = SystemClock.elapsedRealtime()
            if (now >= deadline || deadline - now > ScreenServiceRules.MAX_LEASE_MS) throw ScreenFailure("ACTION_EXPIRED")
            synchronized(actionLock) {
                if (session != null) throw ScreenFailure("BUSY")
                checkHost(host, callerPid)
                val owned = displayPlatform.create(surface, width, height, density)
                val created = Session(runId, owned, ResourceDeadline.start(now))
                session = created
                hasTransferred = true
                if (host?.isBinderAlive != true || SystemClock.elapsedRealtime() >= deadline) {
                    release(created)
                    throw ScreenFailure("ACTION_EXPIRED")
                }
                ScreenProtocol.writeInfo(reply, owned.info)
            }
        } finally {
            if (!hasTransferred) surface.release()
        }
    }

    private fun renew(current: Session, header: ScreenHeader) = synchronized(stateLock) {
        if (session !== current || host?.isBinderAlive != true) throw ScreenFailure("CONTROL_CHANGED")
        checkResourceDeadline(current)
        val previous = current.lease
        requireScreenRule(ScreenServiceRules.renew(previous.epoch, header.epoch, previous.deadline,
            header.deadline, SystemClock.elapsedRealtime(), previous.isAllowed))
        current.lease = Lease(header.epoch, header.deadline, true)
    }

    private fun action(code: Int, data: Parcel, reply: Parcel, current: Session, header: ScreenHeader) = synchronized(actionLock) {
        checkLive(current, header)
        if (header.requestId.isBlank() || header.requestId.length > 80 || !current.acceptedRequests.add(header.requestId)) {
            throw ScreenFailure("ACTION_STATUS_UNKNOWN")
        }
        if (current.acceptedRequests.size > 256) current.acceptedRequests.remove(current.acceptedRequests.first())
        if (code == ScreenProtocol.LAUNCH) {
            launch(data, reply, current, header)
            return@synchronized
        }
        val isLive = { checkLive(current, header); checkObservedTop(current, header); checkLease(current, header) }
        // 每个真实事件仍完整核验，等待分片只读租约，避免Binder查询累计拉长按压。
        val isLeaseLive = { checkLease(current, header) }
        isLive()
        when (code) {
            ScreenProtocol.TAP -> {
                val x = data.readInt(); val y = data.readInt(); val duration = data.readLong()
                requireEnd(data)
                point(current, x, y)
                input.gesture(header.displayId, x, y, x, y, duration, isLive, isLeaseLive)
            }
            ScreenProtocol.SWIPE -> {
                val x1 = data.readInt(); val y1 = data.readInt(); val x2 = data.readInt(); val y2 = data.readInt()
                val duration = data.readLong()
                requireEnd(data)
                point(current, x1, y1); point(current, x2, y2)
                input.gesture(header.displayId, x1, y1, x2, y2, duration, isLive, isLeaseLive)
            }
            ScreenProtocol.KEY -> {
                val keyCode = data.readInt()
                requireEnd(data)
                input.key(header.displayId, keyCode, isLive)
            }
            else -> throw ScreenFailure("INVALID_PROTOCOL")
        }
    }

    private fun launch(data: Parcel, reply: Parcel, current: Session, header: ScreenHeader) {
        val component = data.readString()?.let(ComponentName::unflattenFromString)
            ?: throw ScreenFailure("INVALID_COMPONENT")
        val uri = data.readString()?.let(Uri::parse)
        requireEnd(data)
        val before = tasks.top(header.displayId)
        requireScreenRule(ScreenServiceRules.observation(header.observedTaskId, before.taskId,
            header.observedComponent, before.component?.flattenToString()))
        validateLaunchTarget(component, uri)
        val top = tasks.launch(header.displayId, component, uri, applicationUserId()) { checkLive(current, header) }
        ScreenProtocol.writeTop(reply, top)
    }

    private fun validateLaunchTarget(component: ComponentName, uri: Uri?) {
        val packageManager = base?.packageManager ?: throw ScreenFailure("PACKAGE_QUERY_UNAVAILABLE")
        val info = packageManager.getActivityInfo(component, 0)
        if (!info.exported || !info.enabled || !info.applicationInfo.enabled) throw ScreenFailure("UNSUPPORTED_APP")
        if (uri == null) {
            val launcher = packageManager.getLaunchIntentForPackage(component.packageName)?.component
            if (launcher != component) throw ScreenFailure("UNSUPPORTED_INTENT")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(component.packageName)
        val matches = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        if (matches.none { ComponentName(it.activityInfo.packageName, it.activityInfo.name) == component }) {
            throw ScreenFailure("UNSUPPORTED_INTENT")
        }
    }

    private fun checkObservedTop(current: Session, header: ScreenHeader) {
        val actual = tasks.top(header.displayId)
        val expected = header.observedComponent?.let(ComponentName::unflattenFromString)
        requireScreenRule(ScreenServiceRules.top(expected?.packageName, actual.packageName, false))
        requireScreenRule(ScreenServiceRules.observation(header.observedTaskId, actual.taskId,
            header.observedComponent, actual.component?.flattenToString()))
        tasks.checkUserConflict(actual.packageName ?: throw ScreenFailure("REREAD_REQUIRED"))
        if (current.owned.virtualDisplay.display.rotation != 0) throw ScreenFailure("VIEWPORT_CHANGED")
    }

    private fun point(current: Session, x: Int, y: Int) =
        requireScreenRule(ScreenServiceRules.point(x, y, current.owned.info.width, current.owned.info.height))

    private fun checkLive(current: Session, header: ScreenHeader) {
        checkLease(current, header)
        displayPlatform.validate(current.owned)
        checkLease(current, header)
    }

    private fun checkLease(current: Session, header: ScreenHeader) {
        if (session !== current || host?.isBinderAlive != true) throw ScreenFailure("CONTROL_CHANGED")
        checkResourceDeadline(current)
        val lease = current.lease
        requireScreenRule(ScreenServiceRules.input(lease.epoch, header.epoch, lease.deadline,
            header.deadline, SystemClock.elapsedRealtime(), lease.isAllowed))
    }

    /** 输入租约可以续签，显示资源的总时限始终由特权服务独立执行。 */
    private fun checkResourceDeadline(current: Session) {
        if (current.resourceDeadline.isExpired(SystemClock.elapsedRealtime())) {
            throw ScreenFailure("TASK_BUDGET_EXHAUSTED")
        }
    }

    private fun checkSession(header: ScreenHeader, callerPid: Int): Session {
        checkHost(header.host, callerPid)
        val current = session ?: throw ScreenFailure("NO_DISPLAY")
        if (header.runId != current.runId) throw ScreenFailure("CONTROL_CHANGED")
        requireScreenRule(ScreenServiceRules.target(current.owned.info.displayId, header.displayId,
            current.owned.info.generation, header.generation))
        return current
    }

    private fun checkHost(token: IBinder?, callerPid: Int) {
        if (token == null || token != host || !token.isBinderAlive || callerPid != hostPid) {
            throw ScreenFailure("HOST_UNCONFIRMED")
        }
    }

    private fun checkCallingApp() {
        val caller = getCallingUid()
        // UID来自包管理器查找本APK包名，不能把第一个连接者当作可信宿主。
        val expected = runCatching { base?.packageManager?.getPackageUid(BuildConfig.APPLICATION_ID, 0) }.getOrNull()
        if (expected == null || expected < 0 || caller != expected) throw SecurityException("Unauthorized caller")
    }

    private fun requireEnd(data: Parcel) {
        if (data.dataAvail() != 0) throw ScreenFailure("INVALID_PROTOCOL")
    }

    private fun applicationUserId(): Int = (base?.applicationInfo?.uid ?: throw ScreenFailure("PACKAGE_QUERY_UNAVAILABLE")) / 100_000

    private fun revoke(current: Session, requestedEpoch: Long? = null) {
        synchronized(stateLock) {
            if (requestedEpoch != null && !ScreenServiceRules.canRevoke(current.lease.epoch, requestedEpoch)) return
            current.lease = current.lease.copy(isAllowed = false)
        }
        // 先更新可见状态再等待动作锁，长按和拖动才能观察到撤销并自行CANCEL。
        synchronized(actionLock) { }
    }

    private fun release(current: Session) {
        revoke(current)
        synchronized(actionLock) {
            if (session !== current) return
            session = null
            displayPlatform.release(current.owned)
        }
    }

    private fun invalidateHost() {
        val current = session
        if (current != null) synchronized(stateLock) { current.lease = current.lease.copy(isAllowed = false) }
        runCatching { cleanup.execute {
            current?.let { runCatching { release(it) } }
            synchronized(stateLock) {
                hostDeath?.let { runCatching { host?.unlinkToDeath(it, 0) } }
                host = null; hostPid = -1; hostDeath = null
            }
        } }
    }

    private fun destroyService(): Boolean {
        val caller = getCallingUid()
        if (caller != 0 && caller != 2000 && caller != Process.myUid()) checkCallingApp()
        session?.let { release(it) }
        cleanup.shutdownNow()
        kotlin.system.exitProcess(0)
    }

    private fun errorCode(failure: Throwable): String {
        val cause = if (failure is InvocationTargetException) failure.targetException else failure
        return when (cause) {
            is ScreenFailure -> cause.code
            is SecurityException -> "PERMISSION_REVOKED"
            is ReflectiveOperationException -> "PLATFORM_API_UNAVAILABLE"
            else -> "PLATFORM_OPERATION_FAILED"
        }
    }
}
