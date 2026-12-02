package io.github.nanomuse.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证朗读书签按完整身份查找，存储键只包含摘要。 */
class ReplySpeechBookmarksTest {
    @Test
    fun `bookmark belongs to one owner session message and text`() {
        val key = ReplySpeechKey.create("owner", "session", "message", "Read this reply.")
        val bookmark = ReplySpeechBookmark(4, completed = false)
        val storage = MemoryStorage()
        storage.write(key, bookmark)

        assertTrue(key.value.matches(Regex("[0-9a-f]{64}")))
        assertEquals(bookmark, storage.read(ReplySpeechKey.create("owner", "session", "message", "Read this reply.")))
        assertNull(storage.read(ReplySpeechKey.create("other", "session", "message", "Read this reply.")))
        assertNull(storage.read(ReplySpeechKey.create("owner", "other", "message", "Read this reply.")))
        assertNull(storage.read(ReplySpeechKey.create("owner", "session", "other", "Read this reply.")))
        assertNull(storage.read(ReplySpeechKey.create("owner", "session", "message", "Read that reply.")))
        storage.remove(key)
        assertNull(storage.read(key))
    }

    @Test
    fun `field separators in identities do not collide`() {
        val first = ReplySpeechKey.create("local|device", "chat", "message", "Reply")
        val second = ReplySpeechKey.create("local", "device|chat", "message", "Reply")

        assertFalse(first == second)
    }

    private class MemoryStorage : ReplySpeechBookmarkStorage {
        private val bookmarks = mutableMapOf<ReplySpeechKey, ReplySpeechBookmark>()

        override fun read(key: ReplySpeechKey): ReplySpeechBookmark? = bookmarks[key]

        override fun write(key: ReplySpeechKey, bookmark: ReplySpeechBookmark) {
            bookmarks[key] = bookmark
        }

        override fun remove(key: ReplySpeechKey) {
            bookmarks.remove(key)
        }
    }
}
