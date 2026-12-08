package io.github.nanomuse.hands.vscreen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.openminis.app.logging.AppLogger
import com.openminis.app.offload.ShizukuManager
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.focus.lock.LockAutomation
import io.github.nanomuse.guard.TapWords
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.vscreen.platform.VirtualScreenClient
import io.github.nanomuse.hands.vscreen.platform.ScreenExpectation
import io.github.nanomuse.hands.vscreen.platform.TopInfo
import io.github.nanomuse.hands.vscreen.policy.*
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 某次实际副屏观察，调用方使用后负责回收bitmap。 */
data class ScreenObservation(
    val bitmap: Bitmap,
    val snapshotId: String,
    val controlEpoch: Long,
    val packageName: String?,
    val width: Int,
    val height: Int,
)

/** 原Hands唯一的手机屏幕实现，所有动作在宿主和服务两层核验。 */
class VirtualScreenController(
    private val context: Context,
    val ownerSessionId: String,
    val runId: String,
) : AutoCloseable {
    private val client = VirtualScreenClient()
    private val account = AccountData.captureOperation()
    private val stateLock = Any()
    private val leaseLock = Any()
    private val actionLock = Any()
    private val power = context.getSystemService(PowerManager::class.java)
    private val thermal = ScreenThermalMonitor(
        readStatus = { power.currentThermalStatus },
        onChange = { decision, exceptionClass ->
            val status = decision.status?.toString() ?: "unavailable"
            val failure = exceptionClass?.let { " exception=$it" }.orEmpty()
            AppLogger.info("VirtualScreenThermal", "status=$status mode=${decision.mode}$failure")
        },
    )
    private val capture = ScreenCapture(
        minimumIntervalMs = { thermal.current.captureIntervalMs },
        checkReady = {
            checkHost()
            check(control in setOf(ScreenControl.OBSERVING, ScreenControl.RUNNING)) { "CONTROL_CHANGED" }
        },
    )
    private val closed = AtomicBoolean(false)
    private val inputsCancelled = AtomicBoolean(false)
    private var frames: ScreenFrameReader? = null
    private var state = ScreenLeaseState()
    private var observedStamp: ObservedScreenStamp? = null
    private var ledger = ScreenActionLedger()
    private var invalidation: AutoCloseable? = null
    private val heartbeat = Executors.newSingleThreadScheduledExecutor { action ->
        Thread(action, "nivo-screen-lease").apply { isDaemon = true }
    }
    @Volatile var failure: String? = null
        private set
    @Volatile private var currentPackage: String? = null

    /** 控制状态用于原Hands页面显示，不作为工具调用者自行填写的权限。 */
    val control: ScreenControl get() = if (inputsCancelled.get()) ScreenControl.STOPPED else synchronized(stateLock) { state.control }
    val controlEpoch: Long get() = synchronized(stateLock) { state.lease?.epoch ?: 0 }
    val displayId: Int get() = synchronized(stateLock) { state.lease?.displayId ?: -1 }

    /** 系统热压力较高时降低预览复制频率，不把缓存预览当作AI的新观察。 */
    val previewIntervalMs: Long get() = thermal.current.previewIntervalMs

    /** 仅表示本次读取的系统性能限制，不代表任何摄氏温度。 */
    val hasReducedThermalWork: Boolean get() = thermal.current.mode == ScreenThermalMode.REDUCED

    /** 创建固定方向的显示；不复制主屏，也不接受缺失销毁语义的降级。 */
    fun connect() {
        require(ScreenDisplayCapabilities.canProbe(Build.VERSION.SDK_INT)) { "INDEPENDENT_FOCUS_UNAVAILABLE" }
        checkHost()
        val reader = ScreenFrameReader(WIDTH, HEIGHT)
        reader.previewIntervalMs = previewIntervalMs
        frames = reader
        try {
            client.connect(context).getOrThrow()
            val info = client.create(reader.surface, WIDTH, HEIGHT, DENSITY, runId).getOrThrow()
            val now = SystemClock.elapsedRealtime()
            synchronized(stateLock) {
                state = ScreenLeaseState.start(
                    ScreenLease(runId, ownerSessionId, info.displayId, info.generation, 1, now + MAX_SESSION_MS),
                    ScreenViewport(WIDTH, HEIGHT), ScreenPreferences.allowedPackages(context), now,
                )
            }
            invalidation = account.onInvalidated { ScreenRuntime.stopSession(ownerSessionId) }
            renew()
            heartbeat.scheduleWithFixedDelay({
                synchronized(leaseLock) {
                    val epoch = controlEpoch
                    runCatching { renew() }.onFailure { problem ->
                        pauseIfEpoch(epoch, problem.message ?: "PERMISSION_REVOKED")
                    }
                }
            }, 1, 1, TimeUnit.SECONDS)
        } catch (problem: Throwable) {
            close()
            // 创建中取消可能早于reader赋值，仍须释放本次局部资源。
            reader.close()
            frames = null
            client.close()
            throw problem
        }
    }

    private fun checkHost() {
        check(!closed.get()) { "DISPLAY_CLOSED" }
        check(!inputsCancelled.get()) { "CONTROL_CHANGED" }
        frames?.requireHealthy()
        account.requireCurrent()
        check(Hands.enabled(context)) { "HANDS_DISABLED" }
        check(ShizukuManager.isReady()) { "SHIZUKU_REQUIRED" }
        LockAutomation.requireAllowed(context)
        // 首期未获目标机息屏验收前暂停，不点亮主屏或越过锁屏。
        check(power.isInteractive) { "INPUT_BLOCKED_SCREEN_OFF" }
        if (Build.VERSION.SDK_INT >= 29) {
            // 系统等级表示热压力，SEVERE先降载，CRITICAL及以上仍撤销输入。
            val decision = thermal.refresh()
            frames?.previewIntervalMs = decision.previewIntervalMs
            decision.failureCode?.let { error(it) }
        }
    }

    private fun renew(): Unit = synchronized(leaseLock) {
        val lease = synchronized(stateLock) {
            if (state.control == ScreenControl.PAUSED || state.control == ScreenControl.STOPPED) return
            checkNotNull(state.lease)
        }
        // 暂停已经撤销过输入，只有人工继续才重新检查，避免每秒重复Binder撤销。
        checkHost()
        val now = SystemClock.elapsedRealtime()
        check(now < lease.expiresAtElapsed) { "TASK_BUDGET_EXHAUSTED" }
        client.lease(lease.epoch, minOf(now + 4_000, lease.expiresAtElapsed)).getOrThrow()
    }

    /** 每次观察核对任务实际落点，返回画面副本并签发独立快照。 */
    fun observe(): ScreenObservation = synchronized(actionLock) {
        checkHost()
        check(control == ScreenControl.OBSERVING || control == ScreenControl.RUNNING) { "CONTROL_CHANGED" }
        val expectedLease = synchronized(stateLock) { checkNotNull(state.lease) }
        val top = client.observeTop().getOrThrow()
        val packageName = top.component?.packageName ?: error("DISPLAY_TARGET_UNCONFIRMED")
        requirePackage(packageName)
        val bitmap = capture.capture(expectedLease.displayId)
        try {
            checkGeometry()
            val after = client.observeTop().getOrThrow()
            check(after.taskId == top.taskId && after.component == top.component) { "REREAD_REQUIRED" }
            val now = SystemClock.elapsedRealtime()
            val snapshot = synchronized(stateLock) {
                check(state.lease == expectedLease) { "CONTROL_CHANGED" }
                ScreenSnapshot(UUID.randomUUID().toString(), checkNotNull(state.lease),
                    checkNotNull(state.viewport), packageName, now).also {
                    state = state.recordObservation(it, now)
                    observedStamp = stamp(top, bitmap, now)
                }
            }
            currentPackage = packageName
            return ScreenObservation(bitmap, snapshot.id, snapshot.lease.epoch, packageName, bitmap.width, bitmap.height)
        } catch (problem: Throwable) {
            bitmap.recycle()
            throw problem
        }
    }

    private fun checkGeometry() {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
            ?: error("DISPLAY_TARGET_UNCONFIRMED")
        check(display.rotation == 0) { "VIEWPORT_CHANGED" }
    }

    private fun requirePackage(packageName: String) {
        check(packageName in ScreenPreferences.allowedPackages(context)) { "APP_NOT_AUTHORIZED" }
        check(packageName != context.packageName && packageName != "com.android.systemui") { "UNSUPPORTED_APP" }
    }

    /** 确认当前页面仍对应最近观察，审批等待后也须通过。 */
    fun validateObservation(expectedSnapshotId: String? = null) = synchronized(actionLock) {
        checkHost()
        checkGeometry()
        val before = synchronized(stateLock) { state }
        val snapshot = before.lastSnapshot ?: error("REREAD_REQUIRED")
        check(expectedSnapshotId == null || expectedSnapshotId == snapshot.id) { "REREAD_REQUIRED" }
        val previousStamp = synchronized(stateLock) { observedStamp } ?: error("REREAD_REQUIRED")
        val top = client.observeTop().getOrThrow()
        val packageName = top.component?.packageName ?: error("DISPLAY_TARGET_UNCONFIRMED")
        requirePackage(packageName)
        val bitmap = capture.capture(snapshot.lease.displayId)
        try {
            val after = client.observeTop().getOrThrow()
            check(after == top) { "REREAD_REQUIRED" }
            check(ScreenObservationGuard.matches(previousStamp, stamp(top, bitmap, SystemClock.elapsedRealtime()),
                SystemClock.elapsedRealtime())) { "REREAD_REQUIRED" }
        } finally { bitmap.recycle() }
        synchronized(stateLock) {
            check(state.lease == before.lease && state.lastSnapshot?.id == snapshot.id) { "CONTROL_CHANGED" }
            val now = SystemClock.elapsedRealtime()
            val lease = checkNotNull(state.lease)
            val request = ScreenInputRequest(lease, snapshot.id, snapshot.viewport.revision,
                packageName, minOf(now + 1_000, lease.expiresAtElapsed), UUID.randomUUID().toString(), "input")
            ScreenPolicy.validate(state, request, now)?.let { error(it.name) }
            state = state.advanceClock(now)
        }
    }

    private fun stamp(top: TopInfo, bitmap: Bitmap, now: Long): ObservedScreenStamp {
        check(bitmap.width == WIDTH && bitmap.height == HEIGHT) { "VIEWPORT_CHANGED" }
        val thumbnail = Bitmap.createScaledBitmap(bitmap, 32, 56, true)
        val colors = IntArray(32 * 56)
        try { thumbnail.getPixels(colors, 0, 32, 0, 0, 32, 56) } finally { thumbnail.recycle() }
        return ObservedScreenStamp(top.taskId, top.component?.flattenToString().orEmpty(), WIDTH, HEIGHT, now, colors)
    }

    /** 仅启动用户授权的应用，服务负责确认主屏争用和实际落点。 */
    fun openApp(packageName: String, expectedEpoch: Long? = null) = synchronized(actionLock) {
        checkHost()
        requirePackage(packageName)
        check(control == ScreenControl.RUNNING || control == ScreenControl.OBSERVING) { "CONTROL_CHANGED" }
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: error("UNSUPPORTED_APP")
        val component = intent.component ?: error("UNSUPPORTED_APP")
        launch("app:$packageName", expectedEpoch) { expectation -> client.launch(component, expectation = expectation).getOrThrow() }
    }

    /** 外链只接受明确解析后的网页查看，不透传任意Intent或extras。 */
    fun openIntent(intent: Intent) = synchronized(actionLock) {
        checkHost()
        check(control == ScreenControl.RUNNING || control == ScreenControl.OBSERVING) { "CONTROL_CHANGED" }
        check(intent.action == Intent.ACTION_VIEW && intent.data?.scheme in setOf("http", "https")) {
            "USER_ACTION_REQUIRED"
        }
        check(intent.extras == null || intent.extras?.isEmpty == true) { "USER_ACTION_REQUIRED" }
        check(intent.clipData == null && intent.selector == null) { "USER_ACTION_REQUIRED" }
        val resolved = intent.resolveActivity(context.packageManager) ?: error("UNSUPPORTED_APP")
        requirePackage(resolved.packageName)
        launch("uri:${intent.data}") { expectation -> client.launch(resolved, intent.data, expectation).getOrThrow() }
    }

    private fun invalidateSnapshot(epoch: Long) = synchronized(stateLock) {
        if (state.lease?.epoch == epoch && state.control in setOf(ScreenControl.RUNNING, ScreenControl.OBSERVING)) {
            state = state.copy(control = ScreenControl.OBSERVING, lastSnapshot = null)
            observedStamp = null
        }
    }

    /** 读出的节点严格限于当前副屏应用窗口。 */
    fun roots(): List<AccessibilityNodeInfo> {
        validateObservation()
        return VirtualAccessibility.roots(displayId, currentPackage)
    }

    /** 当前包名只来自经确认的副屏顶部任务。 */
    fun topPackage(): String? = currentPackage

    /** 定向触摸不在主屏绘制模拟光圈。 */
    fun tap(x: Int, y: Int, durationMs: Long = 60) {
        act("tap:$x:$y:$durationMs") { client.tap(x, y, durationMs, it).getOrThrow() }
    }

    /** 双击作为单个动作登记，第二次注入仍须通过同一观察与租约检查。 */
    fun doubleTap(x: Int, y: Int) {
        act("double:$x:$y") {
            client.tap(x, y, 40, it).getOrThrow()
            Thread.sleep(80)
            client.tap(x, y, 40, it).getOrThrow()
        }
    }

    /** 滑动中的撤销由服务侧逐点检查租约。 */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350) {
        act("swipe:$x1:$y1:$x2:$y2:$durationMs") { client.swipe(x1, y1, x2, y2, durationMs, it).getOrThrow() }
    }

    /** 只有副屏返回与确认按键，不开放全局Home或电源。 */
    fun key(code: Int) {
        check(ScreenPolicy.isAllowedKey(code)) { "ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY" }
        act("key:$code") {
            if (code == KeyEvent.KEYCODE_BACK) client.back(it).getOrThrow() else client.enter(it).getOrThrow()
        }
    }

    /** 中文和多行优先使用经核验的节点输入，不能借剪贴板改动主屏。 */
    fun typeText(text: String) {
        act("text:$text") { expectation -> setText(text, expectation, allowSecret = false) }
    }

    private fun setText(text: String, expectation: ScreenExpectation, allowSecret: Boolean) {
        require(text.length <= 16_384) { "TEXT_TOO_LONG" }
        val roots = VirtualAccessibility.roots(displayId, currentPackage)
        val node = VirtualAccessibility.focused(roots) ?: run {
            @Suppress("DEPRECATION")
            roots.forEach { it.recycle() }
            error("INPUT_FIELD_REQUIRED")
        }
        try {
            val hint = "${node.hintText?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()}"
            check(allowSecret || (!node.isPassword && !TapWords.looksSecret(hint))) { "USER_ACTION_REQUIRED" }
            check(node.refresh() && node.isEditable && node.packageName?.toString() == currentPackage) { "REREAD_REQUIRED" }
            val targetWindowId = node.windowId
            check(roots.count { it.windowId == targetWindowId } == 1) { "REREAD_REQUIRED" }
            check(node.window?.let { it.id == targetWindowId && it.displayId == displayId } == true) { "REREAD_REQUIRED" }
            client.validateTarget(expectation).getOrThrow()
            val values = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            synchronized(stateLock) {
                checkHost()
                check(state.lease?.generation == expectation.generation && state.lease?.epoch == expectation.epoch &&
                    state.control in setOf(ScreenControl.RUNNING, ScreenControl.HUMAN_TAKEOVER)) { "CONTROL_CHANGED" }
                check(node.refresh() && node.windowId == targetWindowId && node.packageName?.toString() == currentPackage) { "REREAD_REQUIRED" }
                check(node.window?.let { it.id == targetWindowId && it.displayId == displayId } == true) { "REREAD_REQUIRED" }
                // 节点动作不支持display参数；前后核验降低争用窗口，但不是跨系统调用的原子锁。
                check(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, values)) { "INPUT_UNSUPPORTED" }
            }
            client.validateTarget(expectation).getOrThrow()
        } catch (problem: Throwable) {
            pauseIfEpoch(expectation.epoch)
            throw problem
        } finally {
            @Suppress("DEPRECATION")
            node.recycle()
            @Suppress("DEPRECATION")
            roots.forEach { it.recycle() }
        }
    }

    private fun act(payload: String, action: (ScreenExpectation) -> Unit) = synchronized(actionLock) {
        validateObservation()
        val pair = synchronized(stateLock) {
            val snapshot = checkNotNull(state.lastSnapshot)
            val stamp = checkNotNull(observedStamp)
            snapshot.id to ScreenExpectation(snapshot.lease.generation, snapshot.lease.epoch, stamp.taskId,
                ComponentName.unflattenFromString(stamp.component))
        }
        executeOnce(pair.first, payload, pair.second, action)
    }

    private fun launch(payload: String, expectedEpoch: Long? = null, action: (ScreenExpectation) -> Unit) {
        val lease = synchronized(stateLock) {
            checkNotNull(state.lease).also { check(expectedEpoch == null || it.epoch == expectedEpoch) { "CONTROL_CHANGED" } }
        }
        val top = client.observeTop().getOrThrow()
        val identity = synchronized(stateLock) {
            check(state.lease == lease && state.control in setOf(ScreenControl.RUNNING, ScreenControl.OBSERVING)) { "CONTROL_CHANGED" }
            state.lastSnapshot?.id ?: "launch:${lease.epoch}:${top.taskId}"
        }
        executeOnce(identity, payload, ScreenExpectation(lease.generation, lease.epoch, top.taskId, top.component), action)
    }

    private fun executeOnce(identity: String, payload: String, expectation: ScreenExpectation, action: (ScreenExpectation) -> Unit) {
        val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }
        val id = "$identity:$fingerprint"
        synchronized(stateLock) {
            checkHost()
            check(state.lease?.epoch == expectation.epoch && state.control in setOf(ScreenControl.RUNNING, ScreenControl.OBSERVING)) { "CONTROL_CHANGED" }
            check(ledger.entries.size < 4096) { "TASK_ACTION_LIMIT" }
            val admission = ledger.begin(id, fingerprint)
            check(admission.shouldExecute) { "ACTION_ALREADY_SUBMITTED" }
            ledger = admission.ledger
        }
        try {
            checkHost()
            action(expectation)
            synchronized(stateLock) { ledger = ledger.complete(id, ScreenActionOutcome.SUCCEEDED) }
            invalidateSnapshot(expectation.epoch)
        } catch (problem: Throwable) {
            synchronized(stateLock) { ledger = ledger.complete(id, ScreenActionOutcome.UNCERTAIN) }
            pauseIfEpoch(expectation.epoch)
            throw problem
        }
    }

    private fun pauseIfEpoch(expectedEpoch: Long, reason: String = "ACTION_STATUS_UNKNOWN"): Unit = synchronized(leaseLock) {
        if (closed.get()) return
        synchronized(stateLock) {
            if (state.lease?.epoch != expectedEpoch || state.control == ScreenControl.STOPPED) return
            state = state.pauseIfEpoch(expectedEpoch, SystemClock.elapsedRealtime())
            failure = reason
            observedStamp = null
        }
        client.revoke()
        Unit
    }

    /** 暂停同步撤销服务输入，释放旧快照。 */
    fun pause(): Unit = synchronized(leaseLock) {
        if (closed.get()) return
        synchronized(stateLock) {
            if (state.control != ScreenControl.PAUSED && state.control != ScreenControl.STOPPED) {
                state = state.pause(SystemClock.elapsedRealtime())
                observedStamp = null
            }
        }
        client.revoke()
        Unit
    }

    /** 用户继续后重新观察，不能直接续发暂停前的动作。 */
    fun resumeByHuman(): Unit = synchronized(leaseLock) {
        check(control in setOf(ScreenControl.PAUSED, ScreenControl.HUMAN_TAKEOVER)) { "CONTROL_CHANGED" }
        ScreenResumeGuard.resume(
            expectedEpoch = controlEpoch,
            prepare = { checkHost(); client.revoke().getOrThrow() },
            resumeControl = {
                synchronized(stateLock) {
                    state = state.resumeByHuman(SystemClock.elapsedRealtime())
                    checkNotNull(state.lease).epoch
                }
            },
            renew = { renew() },
            rollback = { epoch, reason -> pauseIfEpoch(epoch, reason) },
        )
        // 只有检查与续约都成功才清除原因，通知失败也会留在原页面供用户查看。
        failure = null
    }

    /** 真实用户接管入口，不在工具协议中暴露人工哨兵。 */
    fun takeOverByHuman(): Unit = synchronized(leaseLock) {
        check(control in setOf(ScreenControl.OBSERVING, ScreenControl.RUNNING,
            ScreenControl.PAUSED, ScreenControl.HUMAN_TAKEOVER)) { "CONTROL_CHANGED" }
        ScreenResumeGuard.resume(
            expectedEpoch = controlEpoch,
            prepare = { checkHost(); client.revoke().getOrThrow() },
            resumeControl = {
                synchronized(stateLock) {
                    state = state.takeOver(SystemClock.elapsedRealtime())
                    observedStamp = null
                    checkNotNull(state.lease).epoch
                }
            },
            renew = { renew() },
            rollback = { epoch, reason -> pauseIfEpoch(epoch, reason) },
        )
        failure = null
    }

    /** 仅由原Hands预览的真实触控回调调用。 */
    fun humanTap(x: Int, y: Int, expectedEpoch: Long) {
        humanAction(expectedEpoch) { client.tap(x, y, expectation = it).getOrThrow() }
    }

    /** 人工滑动只在接管状态下开放。 */
    fun humanSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350, expectedEpoch: Long) {
        humanAction(expectedEpoch) { client.swipe(x1, y1, x2, y2, durationMs, it).getOrThrow() }
    }

    /** 人工返回和确认仍定向副屏，不开放全局按键。 */
    fun humanKey(code: Int, expectedEpoch: Long) {
        check(ScreenPolicy.isAllowedKey(code)) { "ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY" }
        humanAction(expectedEpoch) { if (code == KeyEvent.KEYCODE_BACK) client.back(it).getOrThrow() else client.enter(it).getOrThrow() }
    }

    /** 人工输入不发送给模型，输入结束后由用户决定何时交还。 */
    fun humanText(text: String, expectedEpoch: Long) { humanAction(expectedEpoch) { setText(text, it, allowSecret = true) } }

    private fun humanAction(expectedEpoch: Long, action: (ScreenExpectation) -> Unit) = synchronized(actionLock) {
        checkHost()
        val lease = synchronized(stateLock) {
            check(state.control == ScreenControl.HUMAN_TAKEOVER) { "CONTROL_CHANGED" }
            checkNotNull(state.lease).also { check(it.epoch == expectedEpoch) { "CONTROL_CHANGED" } }
        }
        val top = client.observeTop().getOrThrow()
        val packageName = top.component?.packageName ?: error("DISPLAY_TARGET_UNCONFIRMED")
        requirePackage(packageName)
        currentPackage = packageName
        checkHost()
        action(ScreenExpectation(lease.generation, lease.epoch, top.taskId, top.component))
    }

    /** 预览关闭只停止渲染转换，不停止排空显示缓冲。 */
    fun setPreviewVisible(visible: Boolean) { frames?.isPreviewVisible = visible }

    /** 预览返回独立副本，由UI回收。 */
    fun preview(): Bitmap? = frames?.preview()

    /** 取消入口只发原子信号并停止续约，Binder与图像资源由后台close清理。 */
    fun cancelInputs() {
        inputsCancelled.set(true)
        heartbeat.shutdownNow()
    }

    /** 宿主结束时先撤销输入再销毁显示，不恢复主屏AI控制。 */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelInputs()
        invalidation?.close()
        synchronized(stateLock) { state = state.stop(SystemClock.elapsedRealtime()) }
        synchronized(leaseLock) { client.revoke(); client.close() }
        frames?.close()
        frames = null
    }

    companion object {
        private const val WIDTH = 720
        private const val HEIGHT = 1280
        private const val DENSITY = 240
        private const val MAX_SESSION_MS = 30 * 60_000L
    }
}
