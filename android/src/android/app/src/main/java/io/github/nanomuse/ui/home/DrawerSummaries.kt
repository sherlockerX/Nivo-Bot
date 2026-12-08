package io.github.nanomuse.ui.home

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.openminis.app.data.repository.ChatRepository
import io.github.nanomuse.goals.GoalStatus
import io.github.nanomuse.goals.GoalStore
import io.github.nanomuse.library.LibraryIndex
import io.github.nanomuse.account.AccountData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * When the person last opened the Library; files the agent wrote after it count as new on the
 * drawer's Library row ("3 new").
 */
object LibrarySeen {
    private const val PREFS = "nm_library_seen"
    private const val KEY = "seen_at"
    val revision = MutableStateFlow(0L)

    /** The first read starts the clock, so a library that was already there is not all "new". */
    fun get(context: Context, owner: String = AccountData.key(context)): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val scopedKey = "$KEY:$owner"
        if (!prefs.contains(scopedKey)) prefs.edit().putLong(scopedKey, System.currentTimeMillis()).apply()
        return prefs.getLong(scopedKey, System.currentTimeMillis())
    }

    /** 已阅时间按本机档案隔离，通知摘要立即清零。 */
    fun mark(context: Context, owner: String = AccountData.key(context)) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("$KEY:$owner", System.currentTimeMillis()).apply()
        revision.value += 1
    }
}

/** Goals not reached yet, for the drawer's Goals row. */
@Composable
internal fun rememberActiveGoalCount(): Int {
    val context = LocalContext.current
    val store = remember { runCatching { GoalStore.get(context) }.getOrNull() } ?: return 0
    val goals by store.goals.collectAsState()
    return goals.count { it.status != GoalStatus.DONE }
}

/** 短期复用摘要，避免开合抽屉时重复遍历工作目录。 */
private object LibrarySummaryCache {
    data class Entry(val owner: String, val epoch: Long, val seen: Long, val at: Long, val count: Int)
    var entry: Entry? = null
}

/** 摘要只回写当前档案的结果，读过资源库后立即失效。 */
@Composable
internal fun rememberLibraryNewCount(chatRepository: ChatRepository, isShowing: Boolean): Int {
    val context = LocalContext.current
    val epoch by AccountData.epoch.collectAsState()
    val owner = remember(epoch) { AccountData.key(context) }
    val revision by LibrarySeen.revision.collectAsState()
    var count by remember(epoch, owner, revision) { mutableIntStateOf(0) }
    LaunchedEffect(isShowing, epoch, owner, revision) {
        if (!isShowing) return@LaunchedEffect
        val seen = LibrarySeen.get(context, owner)
        count = try {
            val operation = AccountData.captureOperation()
            val cached = LibrarySummaryCache.entry?.takeIf {
                it.owner == owner && it.epoch == epoch && it.seen == seen && SystemClock.elapsedRealtime() - it.at < 30_000L
            }
            if (cached != null) cached.count else {
                val found = LibraryIndex.scan(context, chatRepository).count { it.item.modifiedMs > seen }
                operation.requireCurrent()
                if (LibrarySeen.get(context, owner) != seen) 0 else {
                    LibrarySummaryCache.entry = LibrarySummaryCache.Entry(owner, epoch, seen, SystemClock.elapsedRealtime(), found)
                    found
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            0 // a summary only: a failed scan shows no count rather than an error in the drawer
        }
    }
    return count
}
