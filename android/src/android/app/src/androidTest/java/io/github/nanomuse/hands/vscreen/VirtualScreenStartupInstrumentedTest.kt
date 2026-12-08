package io.github.nanomuse.hands.vscreen

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.offload.ShizukuManager
import io.github.nanomuse.hands.vscreen.platform.VirtualScreenClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在已授权的隔离模拟器中验证真实Shizuku绑定，不用假Binder替代进程启动。 */
@RunWith(AndroidJUnit4::class)
class VirtualScreenStartupInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** 每次都建立新服务，覆盖初次绑定、释放后重连和迟到清理。 */
    @Test
    fun should_connectAndRelease_when_startingRepeatedly() {
        requireIsolatedInstallation()
        repeat(3) { index ->
            val client = VirtualScreenClient()
            val started = SystemClock.elapsedRealtime()
            try {
                client.connect(context).getOrThrow()
                Log.i(TAG, "stage=connected attempt=$index elapsedMs=${SystemClock.elapsedRealtime() - started}")
            } finally {
                client.close()
            }
        }
    }

    /** 创建显示后检查系统中的真实对象、租约、空屏观察与释放结果。 */
    @Test
    fun should_createAndRemoveDisplay_when_serviceIsReady() {
        requireIsolatedInstallation()
        val client = VirtualScreenClient()
        val reader = ScreenFrameReader(480, 800)
        val displays = context.getSystemService(DisplayManager::class.java)
        try {
            client.connect(context).getOrThrow()
            val info = client.create(reader.surface, 480, 800, 160, "startup-device-test").getOrThrow()
            Log.i(TAG, "stage=created displayId=${info.displayId} flags=${info.flags}")
            assertTrue(info.displayId > 0)
            assertEquals(1, info.removeMode)
            assertNotNull(displays.getDisplay(info.displayId))
            client.lease(1, SystemClock.elapsedRealtime() + 4_000).getOrThrow()
            assertEquals(info.displayId, client.observeTop().getOrThrow().displayId)
            client.revoke().getOrThrow()
            client.release().getOrThrow()
            val deadline = SystemClock.elapsedRealtime() + 3_000
            while (displays.getDisplay(info.displayId) != null && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(30)
            }
            assertTrue(displays.getDisplay(info.displayId) == null)
            Log.i(TAG, "stage=released displayId=${info.displayId}")
        } finally {
            client.close()
            reader.close()
        }
    }

    /** 禁止测试误操作正式安装或在权限未就绪时把环境失败当作产品回归。 */
    private fun requireIsolatedInstallation() {
        assertTrue("Only the isolated test installation is allowed", context.packageName.endsWith(".uitest"))
        ShizukuManager.refresh()
        assertTrue("Authorize Shizuku for the isolated test installation first", ShizukuManager.isReady())
    }

    private companion object {
        const val TAG = "VirtualScreenDeviceTest"
    }
}
