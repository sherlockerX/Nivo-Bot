package io.github.nanomuse.hands.vscreen

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.os.SystemClock
import com.openminis.app.accessibility.MinisAccessibilityService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 每次从指定副屏重新截图，预览缓存从不作为新观察凭证。 */
internal class ScreenCapture(
    private val minimumIntervalMs: () -> Long = { 400L },
    private val checkReady: () -> Unit = {},
) {
    private val pacer = ScreenCapturePacer(SystemClock::elapsedRealtime) { Thread.sleep(it) }

    /** 主线程只接收平台回调，昂贵的硬件位图复制在有界工作线程完成。 */
    @Synchronized
    fun capture(displayId: Int): Bitmap {
        require(displayId > 0) { "PRIMARY_SCREEN_AUTOMATION_UNSUPPORTED" }
        pacer.awaitTurn(minimumIntervalMs, checkReady)
        // 等待可能跨越服务重连，临近实际截图时重新获取当前无障碍服务。
        val service = MinisAccessibilityService.getInstance() ?: error("ACCESSIBILITY_REQUIRED")
        val request = ScreenCaptureRequest<HardwareBuffer, Bitmap>(conversionExecutor, Bitmap::recycle)
        val deadline = SystemClock.elapsedRealtime() + CAPTURE_TIMEOUT_MS
        try {
            service.takeScreenshot(displayId, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    // 框架持有buffer直到回调执行，因此不能将可拒绝任务的转换器直接交给框架。
                    request.submit(result.hardwareBuffer) { buffer ->
                        val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            ?: error("FRAME_FORMAT_UNSUPPORTED")
                        try {
                            wrapped.copy(Bitmap.Config.ARGB_8888, false) ?: error("FRAME_FORMAT_UNSUPPORTED")
                        } finally {
                            wrapped.recycle()
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    request.fail("FRAME_UNAVAILABLE_$errorCode")
                }
            })
            val remainingMs = deadline - SystemClock.elapsedRealtime()
            check(remainingMs > 0) { "FRAME_TIMEOUT" }
            val bitmap = request.await(remainingMs)
            if (SystemClock.elapsedRealtime() >= deadline) {
                bitmap.recycle()
                error("FRAME_TIMEOUT")
            }
            return bitmap
        } finally {
            request.close()
        }
    }

    private companion object {
        const val CAPTURE_TIMEOUT_MS = 5_000L

        // 进程共享、无等待队列；耗时native复制结束前拒绝新转换，避免反复超时堆积缓冲。
        // 页面关闭不终止此执行器，迟到任务仍能释放资源；空闲线程会在30秒后回收。
        val conversionExecutor = ThreadPoolExecutor(
            0, 1, 30, TimeUnit.SECONDS, SynchronousQueue(),
            { action -> Thread(action, "nivo-screen-copy").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
    }
}