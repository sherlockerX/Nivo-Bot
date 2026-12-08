package io.github.nanomuse.hands.vscreen.platform

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Looper
import android.os.Process
import android.view.Display
import android.view.Surface
import io.github.nanomuse.hands.vscreen.policy.ScreenDisplayCapabilities
import java.lang.reflect.InvocationTargetException
import java.security.SecureRandom

/**
 * 在Shizuku进程中创建并核验副屏。
 * 显示构造与ShellContext适配参考agent-vscreen的VScreenDisplayService.kt:1573-1622。
 * 上游Copyright (c) 2026 kilolonion，MIT许可，完整许可见NOTICE。
 */
internal class PrivilegedDisplay(private val context: Context?) {
    private val random = SecureRandom()
    private val ime = PrivilegedIme()
    private val manager: DisplayManager by lazy {
        val base = context ?: systemContext()
        val shell = if (Build.VERSION.SDK_INT >= 31) AttributionShellContext(base) else ShellContext(base)
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply {
            isAccessible = true
        }.newInstance(shell)
    }

    /** 同时保存服务持有的Surface副本，以确定释放顺序。 */
    data class Owned(val virtualDisplay: VirtualDisplay, val surface: Surface, val info: ScreenInfo)

    /** 创建后仍须验证系统返回的移除策略与焦点能力，任一缺失即释放空屏。 */
    fun create(surface: Surface, width: Int, height: Int, density: Int): Owned {
        requireScreenRule(ScreenServiceRules.size(width, height, density))
        if (!surface.isValid) throw ScreenFailure("INVALID_SURFACE")
        if (!ScreenDisplayCapabilities.canProbe(Build.VERSION.SDK_INT)) {
            throw ScreenFailure("INDEPENDENT_FOCUS_UNAVAILABLE")
        }
        val flags = requestedFlags()
        val display = manager.createVirtualDisplay("Nivo Hands", width, height, density, surface, flags)
            ?: throw ScreenFailure("DISPLAY_CREATE_FAILED")
        try {
            val actual = display.display
            if (actual.displayId <= 0 || !actual.isValid) throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
            val removeMode = readDisplayInt(actual, "getRemoveMode", "DESTROY_CONTENT_UNAVAILABLE")
            if (removeMode != 1) throw ScreenFailure("DESTROY_CONTENT_UNAVAILABLE")
            val owner = readDisplayInt(actual, "getOwnerUid", "DISPLAY_TARGET_UNCONFIRMED")
            if (owner != Process.myUid()) throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
            validateFocus(actual)
            requireCapability("IME_ISOLATION_UNAVAILABLE") { ime.configure(actual.displayId) }
            var generation = 0L
            while (generation == 0L) generation = random.nextLong().and(Long.MAX_VALUE)
            return Owned(display, surface, ScreenInfo(actual.displayId, generation, actual.flags,
                flags, width, height, density, removeMode))
        } catch (failure: Throwable) {
            display.release()
            throw failure
        }
    }

    /** 不能把VirtualDisplay创建flags当作Display.flags进行判断。 */
    private fun validateFocus(display: Display) {
        ScreenDisplayCapabilities.focusFailure(display.flags) { readFlag(Display::class.java, it) }
            ?.let { throw ScreenFailure(it) }
    }

    /** 只请求满足隔离条件的一组flags，拒绝自动降级到共享焦点。 */
    private fun requestedFlags(): Int {
        val result = ScreenDisplayCapabilities.requestedFlags { readFlag(DisplayManager::class.java, it) }
        result.failureCode?.let { throw ScreenFailure(it) }
        return result.flags
    }

    /** 字段不可访问或类型错误都视为该能力不可确认，不猜测厂商常量。 */
    private fun readFlag(type: Class<*>, name: String): Int? = try {
        type.getField(name).getInt(null)
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** 将隐藏接口缺失映射到相应能力错误；真实权限拒绝仍由服务统一处理。 */
    private fun <T> requireCapability(errorCode: String, action: () -> T): T = try {
        action()
    } catch (failure: InvocationTargetException) {
        val cause = failure.targetException
        if (cause is Error) throw cause
        if (cause is SecurityException) throw cause
        if (cause is ScreenFailure) throw cause
        throw ScreenFailure(errorCode, cause = cause)
    } catch (failure: ReflectiveOperationException) {
        throw ScreenFailure(errorCode, cause = failure)
    }

    /** 读不出显示器身份或移除策略时，按对应能力不可确认处理。 */
    private fun readDisplayInt(display: Display, method: String, errorCode: String): Int =
        requireCapability(errorCode) {
            Display::class.java.getMethod(method).invoke(display) as? Int ?: throw ScreenFailure(errorCode)
        }

    /** 每次动作前确认对象、焦点隔离和输入法策略仍然有效。 */
    fun validate(owned: Owned) {
        val display = owned.virtualDisplay.display
        if (!display.isValid || display.displayId != owned.info.displayId || display.displayId <= 0) {
            throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
        }
        if (readDisplayInt(display, "getOwnerUid", "DISPLAY_TARGET_UNCONFIRMED") != Process.myUid()) {
            throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
        }
        if (readDisplayInt(display, "getRemoveMode", "DESTROY_CONTENT_UNAVAILABLE") != 1) {
            throw ScreenFailure("DESTROY_CONTENT_UNAVAILABLE")
        }
        validateFocus(display)
        requireCapability("IME_ISOLATION_UNAVAILABLE") { ime.validate(display.displayId) }
    }

    /** 释放显示后再放开从Binder接收的Surface引用。 */
    fun release(owned: Owned) {
        try { owned.virtualDisplay.release() } finally { owned.surface.release() }
    }

    /** Shizuku没有普通Application生命周期，需要显式获得系统Context。 */
    @Suppress("DEPRECATION")
    private fun systemContext(): Context {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val activityThread = Class.forName("android.app.ActivityThread")
        val current = activityThread.getMethod("currentActivityThread").invoke(null)
            ?: activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(current) as Context
    }

    /** 创建显示时包名必须匹配特权进程的shell身份。 */
    private open class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = "com.android.shell"
        override fun getOpPackageName(): String = "com.android.shell"
        override fun getApplicationContext(): Context = this
    }

    /** API31以上同时设置调用归属；root不能伪称属于shell包。 */
    private class AttributionShellContext(base: Context) : ShellContext(base) {
        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(Process.myUid()).apply {
            if (Process.myUid() != 0) setPackageName("com.android.shell")
        }.build()
    }
}
