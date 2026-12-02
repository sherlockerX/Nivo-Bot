package io.github.nanomuse.speech

import com.openminis.app.speech.VoiceTextSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证朗读文本、进度恢复和播放回调在纯Kotlin层的约定。 */
class ReplySpeechStateTest {
    @Test
    fun `preparation keeps prose and removes closed and unfinished code fences`() {
        val source = "读 **正文** 3.14。 ```kotlin\nhidden().code()\n``` " +
            "阅读 [指南](https://example.com/guide)。 ```sql\nunspoken query"

        assertEquals(
            "读 正文 3.14。 阅读 指南。",
            ReplySpeechContent.prepare(source, VoiceTextSanitizer.LinkPhrases()),
        )
    }

    @Test
    fun `preparation uses localized link wording in the saved coordinate space`() {
        val phrases = VoiceTextSanitizer.LinkPhrases(linkToHost = "%s的链接", bareLink = "链接")

        assertEquals(
            "参考 docs.example.com的链接。",
            ReplySpeechContent.prepare("参考 [](https://docs.example.com/read)。", phrases),
        )
    }

    @Test
    fun `resume restores the start of the last spoken range across sessions`() {
        val text = "Alpha beta gamma"
        val betaOffset = text.indexOf("beta")
        val session = ReplySpeechSession(text)
        assertEquals(ReplySpeechStatus.IDLE, session.status)
        val playback = requireNotNull(session.start())
        assertEquals(0, playback.offset)
        assertEquals(ReplySpeechStatus.PLAYING, session.status)
        assertTrue(session.recordProgress(playback, betaOffset))
        assertTrue(session.pause())
        assertEquals(ReplySpeechStatus.PAUSED, session.status)
        assertEquals(ReplySpeechBookmark(betaOffset, completed = false), session.bookmark)

        val restored = ReplySpeechSession(text, session.bookmark)
        assertEquals(ReplySpeechStatus.PAUSED, restored.status)
        assertEquals(betaOffset, requireNotNull(restored.start()).offset)
    }

    @Test
    fun `callbacks from earlier playback and other sessions leave the active playback intact`() {
        val text = "Alpha beta gamma"
        val session = ReplySpeechSession(text)
        val earlier = requireNotNull(session.start())
        assertNull(session.start())
        assertTrue(session.pause(earlier))
        val resumed = requireNotNull(session.start())
        val unrelated = requireNotNull(ReplySpeechSession(text).start())

        assertFalse(session.recordProgress(earlier, text.indexOf("beta")))
        assertFalse(session.recordProgress(unrelated, text.indexOf("beta")))
        assertFalse(session.pause(earlier))
        assertFalse(session.complete(earlier))
        assertEquals(ReplySpeechStatus.PLAYING, session.status)
        assertTrue(session.recordProgress(resumed, text.indexOf("gamma")))

        val restarted = requireNotNull(session.start(restart = true))
        assertEquals(0, restarted.offset)
        assertFalse(session.complete(resumed))
        assertTrue(session.complete(restarted))
    }

    @Test
    fun `completion survives reopening until explicitly restarted`() {
        val text = "Alpha beta"
        val session = ReplySpeechSession(text)
        assertTrue(session.complete(requireNotNull(session.start())))
        assertEquals(ReplySpeechBookmark(text.length, completed = true), session.bookmark)

        val restored = ReplySpeechSession(text, session.bookmark)
        assertEquals(ReplySpeechStatus.COMPLETED, restored.status)
        assertNull(restored.start())
        assertEquals(0, requireNotNull(restored.start(restart = true)).offset)
        assertEquals(ReplySpeechBookmark(0, completed = false), restored.bookmark)
    }

    @Test
    fun `progress never skips a surrogate pair or advances to an unconfirmed end`() {
        val text = "Alpha 𠀀 beta"
        val pairStart = text.indexOf("𠀀")
        val session = ReplySpeechSession(text)
        val playback = requireNotNull(session.start())

        assertTrue(session.recordProgress(playback, pairStart + 1))
        assertFalse(session.recordProgress(playback, pairStart - 1))
        assertFalse(session.recordProgress(playback, text.length))
        assertFalse(session.recordProgress(playback, text.length + 1))
        assertEquals(pairStart, session.offset)
        assertEquals(
            pairStart,
            requireNotNull(ReplySpeechSession(text, ReplySpeechBookmark(pairStart + 1, false)).start()).offset,
        )
    }

    @Test
    fun `invalid saved offsets safely start from the beginning`() {
        val text = "Alpha beta"
        val invalid = listOf(
            ReplySpeechBookmark(-1, completed = false),
            ReplySpeechBookmark(text.length, completed = false),
            ReplySpeechBookmark(text.length + 1, completed = false),
            ReplySpeechBookmark(1, completed = true),
            ReplySpeechBookmark(text.length + 1, completed = true),
        )

        for (bookmark in invalid) {
            val restored = ReplySpeechSession(text, bookmark)
            assertEquals(ReplySpeechStatus.IDLE, restored.status)
            assertEquals(0, requireNotNull(restored.start()).offset)
        }
    }

    @Test
    fun `messages without speakable text stay idle`() {
        val prepared = ReplySpeechContent.prepare("```kotlin\nnoVoice()\n```", VoiceTextSanitizer.LinkPhrases())
        assertEquals("", prepared)

        val session = ReplySpeechSession(prepared)
        assertNull(session.start())
        assertNull(session.start(restart = true))
        assertEquals(ReplySpeechStatus.IDLE, session.status)
    }
}
