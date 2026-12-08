package io.github.nanomuse.hands.vscreen.platform

import android.os.IBinder

/** 仅在Shizuku进程内设置本次副屏的输入法策略，不切换输入法或写入主屏配置。 */
internal class PrivilegedIme {
    private val windowManagerType by lazy { Class.forName("android.view.IWindowManager") }
    private val windowManager by lazy {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = serviceManager.getMethod("getService", String::class.java).invoke(null, "window")
            ?: throw ScreenFailure("IME_ISOLATION_UNAVAILABLE")
        Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: throw ScreenFailure("IME_ISOLATION_UNAVAILABLE")
    }
    private val isolation = ScreenImeIsolation(::writePolicy, ::readPolicy) { Thread.sleep(25) }

    /** 建屏完成后、启动应用前设置并核验，拒绝无声回退至主屏键盘。 */
    fun configure(displayId: Int) {
        if (!isolation.configure(displayId)) throw ScreenFailure("IME_ISOLATION_UNAVAILABLE")
    }

    /** 每次平台动作前读回策略，厂商改写或显示失效后停止输入。 */
    fun validate(displayId: Int) {
        if (!isolation.isIsolated(displayId)) throw ScreenFailure("IME_ISOLATION_UNAVAILABLE")
    }

    private fun writePolicy(displayId: Int, policy: Int) {
        windowManagerType.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType).invoke(windowManager, displayId, policy)
    }

    private fun readPolicy(displayId: Int): Int = windowManagerType
        .getMethod("getDisplayImePolicy", Int::class.javaPrimitiveType)
        .invoke(windowManager, displayId) as Int
}
