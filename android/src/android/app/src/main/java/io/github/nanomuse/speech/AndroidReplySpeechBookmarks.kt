package io.github.nanomuse.speech

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 在应用进程内共享朗读进度，并由单个协程读写本地存档。 */
class AndroidReplySpeechBookmarks internal constructor(
    scope: CoroutineScope,
    private val readSnapshot: suspend () -> Map<String, *>,
    private val writeSnapshot: suspend (Map<String, String>) -> Boolean,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ReplySpeechBookmarkStorage {
    private data class StoredBookmark(val bookmark: ReplySpeechBookmark, val updatedAt: Long) {
        fun encode(): String = "${bookmark.offset}:${bookmark.completed}:$updatedAt"
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, StoredBookmark>()
    private val loaded = CompletableDeferred<Unit>()
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)
    private val mutableRevision = MutableStateFlow(0L)
    private var editedKeysBeforeLoad: MutableSet<String>? = mutableSetOf()
    private var isWritePending = false
    private var isFlushPending = false

    /** 初读完成或内存书签变化时递增，供不同入口刷新朗读状态。 */
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    init {
        scope.launch {
            load()
            persistChanges()
        }
    }

    /** 等待初读结束。读盘失败时以内存中的进度继续工作。 */
    suspend fun awaitLoaded() {
        loaded.await()
    }

    /** 读取内存中的进度。需要恢复已有书签时，调用方可先等待初读。 */
    override fun read(key: ReplySpeechKey): ReplySpeechBookmark? =
        synchronized(lock) { entries[key.value]?.bookmark }

    /** 更新内存书签，并将相近的写盘请求合并。 */
    override fun write(key: ReplySpeechKey, bookmark: ReplySpeechBookmark) {
        if (!hasValidOffset(bookmark)) return
        synchronized(lock) {
            val previous = entries.remove(key.value)
            entries[key.value] = StoredBookmark(bookmark, nowMillis().coerceAtLeast(0L))
            editedKeysBeforeLoad?.add(key.value)
            trimToLimit()
            enqueueWrite()
            if (previous?.bookmark != bookmark) mutableRevision.value += 1
        }
    }

    /** 删除进度。初读期间也记录删除，以免合并旧存档时恢复该条。 */
    override fun remove(key: ReplySpeechKey) {
        synchronized(lock) {
            val wasPresent = entries.remove(key.value) != null
            val wasMarkedBeforeLoad = editedKeysBeforeLoad?.add(key.value) == true
            if (wasPresent || wasMarkedBeforeLoad) enqueueWrite()
            if (wasPresent) mutableRevision.value += 1
        }
    }

    /** 跳过写入等待窗口，唤醒后台协程保存最新进度。 */
    fun flush() {
        synchronized(lock) {
            if (!isWritePending) return
            isFlushPending = true
            wakeUps.trySend(Unit)
        }
    }

    private suspend fun load() {
        val disk = try {
            readSnapshot()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            emptyMap<String, String>()
        }
        val decoded = disk.mapNotNull { (key, rawEntry) ->
            decode(key, rawEntry)?.let { key to it }
        }.sortedBy { (_, entry) -> entry.updatedAt }

        synchronized(lock) {
            val earlyEntries = entries.toMap()
            val editedKeys = editedKeysBeforeLoad.orEmpty()
            // 先恢复较旧的磁盘记录，再合并初读期间修改的值，保留本次进程的更新顺序。
            entries.clear()
            for ((key, entry) in decoded) {
                if (key !in editedKeys) entries[key] = entry
            }
            entries.putAll(earlyEntries)
            editedKeysBeforeLoad = null
            if (trimToLimit() || decoded.size != disk.size) enqueueWrite()
            mutableRevision.value += 1
        }
        loaded.complete(Unit)
    }

    private suspend fun persistChanges() {
        for (ignored in wakeUps) {
            if (!synchronized(lock) { isWritePending }) continue
            withTimeoutOrNull(WRITE_DELAY_MILLIS) {
                while (!synchronized(lock) { isFlushPending }) wakeUps.receive()
            }
            val snapshot = synchronized(lock) {
                isWritePending = false
                isFlushPending = false
                entries.toMap()
            }
            // 写盘期间的更新会发出新的请求。单协程按顺序提交，各快照不会倒序落盘。
            val didWrite = try {
                writeSnapshot(snapshot.mapValues { (_, entry) -> entry.encode() })
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                false
            }
            // 下次写入或立即保存时重试，避免存储不可用时持续写盘。
            if (!didWrite) synchronized(lock) { isWritePending = true }
        }
    }

    private fun enqueueWrite() {
        isWritePending = true
        wakeUps.trySend(Unit)
    }

    private fun trimToLimit(): Boolean {
        val excess = entries.size - MAX_BOOKMARKS
        if (excess <= 0) return false
        val oldestKeys = entries.keys.iterator()
        repeat(excess) {
            oldestKeys.next()
            oldestKeys.remove()
        }
        return true
    }

    private fun decode(key: String, rawEntry: Any?): StoredBookmark? {
        if (rawEntry !is String || !DIGEST_PATTERN.matches(key)) return null
        val fields = rawEntry.split(':', limit = 4)
        if (fields.size != 3) return null
        val offset = fields[0].toIntOrNull() ?: return null
        val completed = fields[1].toBooleanStrictOrNull() ?: return null
        val updatedAt = fields[2].toLongOrNull() ?: return null
        val bookmark = ReplySpeechBookmark(offset, completed)
        if (updatedAt < 0 || !hasValidOffset(bookmark)) return null
        return StoredBookmark(bookmark, updatedAt)
    }

    private fun hasValidOffset(bookmark: ReplySpeechBookmark): Boolean =
        bookmark.offset >= 0 && (!bookmark.completed || bookmark.offset > 0)

    companion object {
        private const val PREFERENCES_FILE = "nm_reply_speech_bookmarks_v1"
        private const val WRITE_DELAY_MILLIS = 1_000L
        private const val MAX_BOOKMARKS = 400
        private val DIGEST_PATTERN = Regex("[0-9a-f]{64}")

        @Volatile
        private var instance: AndroidReplySpeechBookmarks? = null

        /** 返回同一应用进程的存储实例，仅保留应用级Context。 */
        fun get(context: Context): AndroidReplySpeechBookmarks = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(context: Context): AndroidReplySpeechBookmarks {
            val preferences by lazy {
                context.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)
            }
            return AndroidReplySpeechBookmarks(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                readSnapshot = { preferences.all },
                writeSnapshot = { snapshot ->
                    val editor = preferences.edit().clear()
                    for ((key, value) in snapshot) editor.putString(key, value)
                    editor.commit()
                },
            )
        }
    }
}
