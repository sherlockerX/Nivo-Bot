package io.github.nanomuse.speech

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 验证本地朗读进度在载入、播放回调与落盘交叠时的一致性。 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidReplySpeechBookmarksTest {
    /** 初读前保存的新值优先，未改动的磁盘记录同时恢复。 */
    @Test
    fun shouldMergeNewBookmarkWithUntouchedDiskEntries() = runTest {
        val updatedKey = key(1)
        val untouchedKey = key(2)
        val initialRead = CompletableDeferred<Map<String, *>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { initialRead.await() },
            writeSnapshot = { true },
        )
        runCurrent()

        val updated = ReplySpeechBookmark(8, completed = false)
        storage.write(updatedKey, updated)
        assertEquals(updated, storage.read(updatedKey))
        assertEquals(1L, storage.revision.value)
        initialRead.complete(mapOf(updatedKey.value to "3:false:1", untouchedKey.value to "9:true:2"))
        runCurrent()
        storage.awaitLoaded()

        assertEquals(updated, storage.read(updatedKey))
        assertEquals(ReplySpeechBookmark(9, completed = true), storage.read(untouchedKey))
        assertEquals(2L, storage.revision.value)
    }

    /** 初读前的删除需要压过磁盘上同一条记录。 */
    @Test
    fun shouldKeepDeletionMadeDuringInitialRead() = runTest {
        val deletedKey = key(1)
        val initialRead = CompletableDeferred<Map<String, *>>()
        val snapshots = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { initialRead.await() },
            writeSnapshot = { snapshots.add(it) },
        )
        runCurrent()
        storage.remove(deletedKey)
        storage.flush()
        initialRead.complete(mapOf(deletedKey.value to "3:false:1"))
        runCurrent()
        storage.awaitLoaded()

        assertNull(storage.read(deletedKey))
        assertEquals(listOf(emptyMap<String, String>()), snapshots)
    }

    /** 某条记录损坏时忽略该条，其他有效进度仍然恢复。 */
    @Test
    fun shouldIgnoreCorruptEntries() = runTest {
        val validKey = key(1)
        val corruptValues = listOf("broken", "-1:false:1", "0:true:1", "2:maybe:1", "2:false:-1", 7)
        val disk = corruptValues.mapIndexed { index, value -> key(index + 2).value to value }.toMap() +
            mapOf(validKey.value to "5:false:4", "invalid_digest" to "2:false:1")
        val snapshots = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { disk },
            writeSnapshot = { snapshots.add(it) },
        )
        runCurrent()
        storage.awaitLoaded()
        storage.flush()
        runCurrent()

        assertEquals(ReplySpeechBookmark(5, completed = false), storage.read(validKey))
        corruptValues.indices.forEach { index -> assertNull(storage.read(key(index + 2))) }
        assertEquals(listOf(mapOf(validKey.value to "5:false:4")), snapshots)
    }

    /** 读盘失败也会完成载入，之后仍然可以保存进度。 */
    @Test
    fun shouldOpenEmptyCacheWhenInitialReadFails() = runTest {
        val replyKey = key(1)
        val snapshots = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { error("无法读取进度文件") },
            writeSnapshot = { snapshots.add(it) },
            nowMillis = { 5L },
        )
        runCurrent()
        storage.awaitLoaded()
        assertEquals(1L, storage.revision.value)
        assertNull(storage.read(replyKey))

        storage.write(replyKey, ReplySpeechBookmark(2, completed = false))
        storage.flush()
        runCurrent()

        assertEquals(listOf(mapOf(replyKey.value to "2:false:5")), snapshots)
    }

    /** 初读和后续写入均只保留最近更新的400条进度。 */
    @Test
    fun shouldKeepTheMostRecent400Entries() = runTest {
        val firstKey = key(0)
        val secondKey = key(1)
        val newKey = key(401)
        val disk = (0..400).associate { index -> key(index).value to "1:false:$index" }
        val snapshots = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { disk },
            writeSnapshot = { snapshots.add(it) },
            nowMillis = { 401L },
        )
        runCurrent()
        storage.awaitLoaded()
        assertNull(storage.read(firstKey))
        assertEquals(ReplySpeechBookmark(1, completed = false), storage.read(secondKey))

        storage.write(newKey, ReplySpeechBookmark(2, completed = false))
        storage.flush()
        runCurrent()

        assertNull(storage.read(secondKey))
        assertEquals(400, snapshots.single().size)
        assertEquals("2:false:401", snapshots.single()[newKey.value])
    }

    /** 高频进度回调在一秒窗口内只写一次，并保存窗口末尾的值。 */
    @Test
    fun shouldCoalesceOrdinaryWritesForOneSecond() = runTest {
        val replyKey = key(1)
        val snapshots = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { emptyMap<String, String>() },
            writeSnapshot = { snapshots.add(it) },
            nowMillis = { testScheduler.currentTime },
        )
        runCurrent()
        storage.write(replyKey, ReplySpeechBookmark(1, completed = false))
        runCurrent()
        advanceTimeBy(400)
        storage.write(replyKey, ReplySpeechBookmark(2, completed = false))
        runCurrent()
        advanceTimeBy(599)
        runCurrent()
        assertEquals(0, snapshots.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(mapOf(replyKey.value to "2:false:400")), snapshots)
    }

    /** 活跃页面只在首次载入和可见书签发生变化时刷新。 */
    @Test
    fun shouldAdvanceRevisionOnlyForVisibleChanges() = runTest {
        val replyKey = key(1)
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { emptyMap<String, String>() },
            writeSnapshot = { true },
        )
        runCurrent()
        assertEquals(1L, storage.revision.value)
        storage.write(replyKey, ReplySpeechBookmark(1, completed = false))
        assertEquals(2L, storage.revision.value)
        storage.write(replyKey, ReplySpeechBookmark(1, completed = false))
        assertEquals(2L, storage.revision.value)
        storage.write(replyKey, ReplySpeechBookmark(1, completed = true))
        assertEquals(3L, storage.revision.value)
        storage.remove(replyKey)
        assertEquals(4L, storage.revision.value)
        storage.remove(replyKey)
        assertEquals(4L, storage.revision.value)
    }

    /** 写盘进行中请求立即保存，前一份快照完成后紧接着写入最新进度。 */
    @Test
    fun shouldFlushNewestSnapshotAfterAnInFlightWrite() = runTest {
        val replyKey = key(1)
        val releaseFirstWrite = CompletableDeferred<Unit>()
        val started = mutableListOf<Map<String, String>>()
        val persisted = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { emptyMap<String, String>() },
            writeSnapshot = { snapshot ->
                started.add(snapshot)
                if (started.size == 1) releaseFirstWrite.await()
                persisted.add(snapshot)
            },
            nowMillis = { 5L },
        )
        runCurrent()
        storage.write(replyKey, ReplySpeechBookmark(1, completed = false))
        storage.flush()
        runCurrent()
        assertEquals(1, started.size)

        storage.write(replyKey, ReplySpeechBookmark(2, completed = false))
        storage.flush()
        storage.write(replyKey, ReplySpeechBookmark(3, completed = true))
        runCurrent()
        assertEquals(1, started.size)
        releaseFirstWrite.complete(Unit)
        runCurrent()

        assertEquals(listOf("1:false:5", "3:true:5"), persisted.map { it.getValue(replyKey.value) })
        assertEquals(0L, testScheduler.currentTime)
    }

    /** 落盘失败保留待写状态，下一次立即保存时重试。 */
    @Test
    fun shouldRetryPendingSnapshotOnNextFlushAfterWriteFailure() = runTest {
        val replyKey = key(1)
        val snapshots = mutableListOf<Map<String, String>>()
        val storage = AndroidReplySpeechBookmarks(
            scope = backgroundScope,
            readSnapshot = { emptyMap<String, String>() },
            writeSnapshot = { snapshot ->
                snapshots.add(snapshot)
                snapshots.size == 2
            },
            nowMillis = { 5L },
        )
        runCurrent()
        storage.write(replyKey, ReplySpeechBookmark(1, completed = false))
        storage.flush()
        runCurrent()
        assertEquals(1, snapshots.size)
        storage.flush()
        runCurrent()

        assertEquals(
            listOf(mapOf(replyKey.value to "1:false:5"), mapOf(replyKey.value to "1:false:5")),
            snapshots,
        )
    }

    private fun key(index: Int): ReplySpeechKey =
        ReplySpeechKey.create("owner", "session", "message-$index", "朗读内容")
}
