package io.github.nanomuse.hands.vscreen

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer

/** 持续排空显示缓冲，仅在观察或预览需要时复制帧，避免隐藏预览后堵塞显示。 */
internal class ScreenFrameReader(private val width: Int, private val height: Int) : AutoCloseable {
    init {
        require(width in 240..2160 && height in 240..4096 && width.toLong() * height <= MAX_PIXELS) {
            "INVALID_DISPLAY_CONFIG"
        }
    }

    private val monitor = Object()
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
    private val thread = HandlerThread("nivo-screen-frames").apply {
        try { start() } catch (problem: Throwable) { reader.close(); throw problem }
    }
    private var latest: Bitmap? = null
    private var pending: Image? = null
    private var packedPixels: ByteBuffer? = null
    private var lastCopiedAt = 0L
    private var closed = false
    private var failureCode: String? = null
    @Volatile var isPreviewVisible = false
    /** 转换与读取共用当前热策略间隔，不能由UI拉取绕过降频。 */
    @Volatile var previewIntervalMs = 250L

    /** 由特权显示持有同一个Surface，创建后不临时拆卸。 */
    val surface: Surface get() = reader.surface

    init {
        try {
            reader.setOnImageAvailableListener({ onImageAvailable(it) }, Handler(thread.looper))
        } catch (problem: Throwable) {
            try { reader.close() } finally { thread.quitSafely() }
            throw problem
        }
    }

    private fun onImageAvailable(source: ImageReader) {
        val acquired = runCatching { source.acquireLatestImage() }
        if (acquired.isFailure) {
            synchronized(monitor) { if (!closed) fail("FRAME_UNAVAILABLE") }
            return
        }
        val image = acquired.getOrNull() ?: return
        synchronized(monitor) {
            if (closed || failureCode != null) { image.close(); return@synchronized }
            // 三个缓冲只持有一个最新帧，替换时立即关闭旧帧，静态页面也不会丢掉最后一帧。
            pending?.close()
            pending = image
            if (isPreviewVisible && isPreviewDue()) convertPending()
            monitor.notifyAll()
        }
    }

    private fun convertPending() {
        val image = pending ?: return
        pending = null
        try {
            image.use { updateFrame(it) }
        } catch (_: OutOfMemoryError) {
            fail("FRAME_MEMORY_UNAVAILABLE")
        } catch (_: Exception) {
            fail("FRAME_FORMAT_UNSUPPORTED")
        }
    }

    private fun isPreviewDue(): Boolean = latest == null ||
        SystemClock.elapsedRealtime() - lastCopiedAt >= previewIntervalMs

    private fun updateFrame(image: Image) {
        check(image.width == width && image.height == height) { "FRAME_FORMAT_UNSUPPORTED" }
        val plane = image.planes.firstOrNull() ?: error("FRAME_FORMAT_UNSUPPORTED")
        val rowBytes = width * 4
        val stride = plane.rowStride
        val source = plane.buffer.duplicate()
        val requiredBytes = stride.toLong() * (height - 1) + rowBytes
        check(plane.pixelStride == 4 && stride >= rowBytes && stride.toLong() * height <= MAX_PIXELS * 4) {
            "FRAME_FORMAT_UNSUPPORTED"
        }
        check(requiredBytes <= source.limit()) { "FRAME_FORMAT_UNSUPPORTED" }
        val packed = packedPixels ?: ByteBuffer.allocate(rowBytes * height).also { packedPixels = it }
        packed.clear()
        // 逐行去掉padding，兼容最后一行没有尾部padding的ImageReader缓冲，不放大位图分配。
        repeat(height) { row ->
            source.limit(source.capacity())
            source.position(row * stride)
            source.limit(row * stride + rowBytes)
            packed.put(source)
        }
        packed.flip()
        val next = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            next.copyPixelsFromBuffer(packed)
        } catch (problem: Throwable) {
            next.recycle()
            throw problem
        }
        latest?.recycle()
        latest = next
        lastCopiedAt = SystemClock.elapsedRealtime()
        monitor.notifyAll()
    }

    private fun fail(code: String) {
        failureCode = failureCode ?: code
        pending?.close()
        pending = null
        latest?.recycle()
        latest = null
        packedPixels = null
        monitor.notifyAll()
    }

    /** 宿主心跳主动检查；失败后监听器继续排空Surface，等待宿主销毁显示。 */
    fun requireHealthy() = synchronized(monitor) {
        check(!closed) { "DISPLAY_CLOSED" }
        failureCode?.let { error(it) }
    }

    private fun copyLatest(): Bitmap? = try {
        latest?.let {
            it.copy(Bitmap.Config.ARGB_8888, false) ?: run {
                fail("FRAME_MEMORY_UNAVAILABLE")
                error("FRAME_MEMORY_UNAVAILABLE")
            }
        }
    } catch (problem: OutOfMemoryError) {
        fail("FRAME_MEMORY_UNAVAILABLE")
        throw IllegalStateException("FRAME_MEMORY_UNAVAILABLE", problem)
    }

    /** 读取最新实际帧；静态页面没有新帧时保留原内容，不能伪造页面发生变化。 */
    fun capture(timeoutMs: Long = 5_000): Bitmap = synchronized(monitor) {
        requireHealthy()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (pending == null && latest == null && !closed && failureCode == null) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) error("FRAME_UNAVAILABLE")
            monitor.wait(remaining.coerceAtMost(100))
        }
        requireHealthy()
        convertPending()
        requireHealthy()
        checkNotNull(copyLatest()) { "FRAME_UNAVAILABLE" }
    }

    /** 预览取得独立副本，不产生AI可复用的观察凭证。 */
    fun preview(): Bitmap? = synchronized(monitor) {
        if (closed) null else {
            requireHealthy()
            if (isPreviewDue()) convertPending()
            requireHealthy()
            copyLatest()
        }
    }

    /** 先停止回调再释放Surface和线程，唤醒所有等待抓帧的调用。 */
    override fun close() {
        synchronized(monitor) {
            if (closed) return
            closed = true
            pending?.close()
            pending = null
            latest?.recycle()
            latest = null
            packedPixels = null
            monitor.notifyAll()
        }
        try {
            reader.setOnImageAvailableListener(null, null)
        } finally {
            try { reader.close() } finally { thread.quitSafely() }
        }
    }

    companion object {
        private const val MAX_PIXELS = 8_294_400L
    }
}
