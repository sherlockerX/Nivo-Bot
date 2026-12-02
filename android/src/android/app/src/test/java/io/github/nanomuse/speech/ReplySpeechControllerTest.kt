package io.github.nanomuse.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用可控播放器验证界面操作、打断回调和书签恢复之间的真实调用顺序。 */
class ReplySpeechControllerTest {
    @Test
    fun `pause resumes the retained engine and survives controller recreation`() {
        val storage = MemoryStorage()
        val controller = ReplySpeechController(storage)
        val engine = FakeEngine()
        val request = request("first")
        controller.read(request, engine)
        engine.observer.onPosition(6)
        controller.pause()
        assertEquals(ReplySpeechStatus.PAUSED, controller.status(request))
        controller.read(request, engine)
        assertEquals(1, engine.playCount)
        assertEquals(1, engine.resumeCount)
        engine.observer.onPosition(11)
        controller.release()

        val restored = ReplySpeechController(storage)
        val nextEngine = FakeEngine()
        restored.read(request, nextEngine)
        assertEquals(11, nextEngine.startOffset)
    }

    @Test
    fun `switching replies ignores late callbacks and restores each bookmark`() {
        val controller = ReplySpeechController(MemoryStorage())
        val engine = FakeEngine()
        val first = request("first")
        val second = request("second")
        controller.read(first, engine)
        val oldObserver = engine.observer
        oldObserver.onPosition(6)
        controller.read(second, engine)
        oldObserver.onCompleted()
        oldObserver.onPosition(17)
        assertEquals(ReplySpeechStatus.PAUSED, controller.status(first))
        assertEquals(ReplySpeechStatus.PLAYING, controller.status(second))
        assertEquals(6, controller.offset(first))
        controller.read(first, engine)
        assertEquals(6, engine.startOffset)
    }

    @Test
    fun `interruption persists progress and never marks playback complete`() {
        val storage = MemoryStorage()
        val controller = ReplySpeechController(storage)
        val engine = FakeEngine()
        val request = request("first")
        controller.read(request, engine)
        engine.observer.onPosition(6)
        engine.interrupt()
        engine.observer.onCompleted()
        assertEquals(ReplySpeechStatus.PAUSED, controller.status(request))
        assertEquals(ReplySpeechBookmark(6, false), storage.read(request.key))
        controller.read(request, engine)
        engine.observer.onCompleted()
        assertEquals(ReplySpeechStatus.COMPLETED, controller.status(request))
        assertTrue(requireNotNull(storage.read(request.key)).completed)
        controller.read(request, engine)
        assertEquals(1, engine.playCount)
        controller.read(request, engine, restart = true)
        assertEquals(0, engine.startOffset)
        assertFalse(requireNotNull(storage.read(request.key)).completed)
    }

    @Test
    fun `lost retained audio restarts at the saved text position`() {
        val controller = ReplySpeechController(MemoryStorage())
        val engine = FakeEngine()
        val request = request("first")
        controller.read(request, engine)
        engine.observer.onPosition(6)
        controller.pause()
        engine.canResume = false
        controller.read(request, engine)
        assertEquals(2, engine.playCount)
        assertEquals(6, engine.startOffset)
        assertEquals(ReplySpeechStatus.PLAYING, controller.status(request))
    }

    @Test
    fun `other controller bookmarks refresh paused views without reviving released playback`() {
        val storage = MemoryStorage()
        val first = ReplySpeechController(storage)
        val engine = FakeEngine()
        val request = request("first")
        first.read(request, engine)
        val earlierObserver = engine.observer
        first.release()
        val second = ReplySpeechController(storage)
        second.read(request, FakeEngine().also { it.canResume = false })
        storage.write(request.key, ReplySpeechBookmark(11, false))
        assertEquals(11, first.offset(request))
        earlierObserver.onPosition(17)
        assertEquals(ReplySpeechBookmark(11, false), storage.read(request.key))
    }

    @Test
    fun `persisted identity restores a streamed reply after history uses a different display id`() {
        val storage = MemoryStorage()
        val first = ReplySpeechController(storage)
        val engine = FakeEngine()
        val key = ReplySpeechKey.create("owner", "chat", "database-row", "Alpha beta gamma")
        val streamed = ReplySpeechRequest(key, "assistant_live", "Alpha beta gamma")
        first.read(streamed, engine)
        engine.observer.onPosition(6)
        first.release()

        val historical = ReplySpeechRequest(key, "database-row", "Alpha beta gamma")
        val reopened = ReplySpeechController(storage)
        val newEngine = FakeEngine()
        reopened.read(historical, newEngine)
        assertEquals(6, newEngine.startOffset)
        assertEquals(ReplySpeechStatus.PLAYING, reopened.status(historical))
    }

    private fun request(messageId: String): ReplySpeechRequest {
        val text = "Alpha beta gamma delta."
        return ReplySpeechRequest(ReplySpeechKey.create("owner", "chat", messageId, text), messageId, text)
    }

    private class MemoryStorage : ReplySpeechBookmarkStorage {
        private val values = mutableMapOf<ReplySpeechKey, ReplySpeechBookmark>()
        override fun read(key: ReplySpeechKey) = values[key]
        override fun write(key: ReplySpeechKey, bookmark: ReplySpeechBookmark) { values[key] = bookmark }
        override fun remove(key: ReplySpeechKey) { values.remove(key) }
    }

    private class FakeEngine : ReplySpeechEngine {
        lateinit var observer: ReplySpeechObserver
        var playCount = 0
        var resumeCount = 0
        var startOffset = 0
        var canResume = true
        override var isPaused = false

        override fun play(text: String, startOffset: Int, observer: ReplySpeechObserver) {
            this.observer = observer
            this.startOffset = startOffset
            playCount++
            isPaused = false
        }

        override fun pause() { interrupt() }
        override fun resume(): Boolean {
            if (!canResume || !isPaused) return false
            resumeCount++
            isPaused = false
            return true
        }
        override fun stop() { interrupt() }
        fun interrupt() {
            isPaused = true
            observer.onInterrupted()
        }
    }
}
