package io.github.nanomuse.chat

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** 会话页面驻留不代表执行中。任务交接时只保留一个唤醒锁。 */
internal object RunWakePolicy {
    private const val GRACE_MS = 120_000L
    const val TIMEOUT_MS = 4 * 60 * 60_000L

    /** 最后一次运行结束后延迟释放；新任务会取消释放，服务销毁立即释放。 */
    suspend fun observe(chats: Flow<Set<String>>, scheduled: Flow<Boolean>, acquire: () -> Unit, release: () -> Unit) {
        var held = false
        try {
            combine(chats, scheduled) { active, background -> active.isNotEmpty() || background }
                .distinctUntilChanged().collectLatest { working ->
                    if (working && !held) {
                        acquire()
                        held = true
                    } else if (!working && held) {
                        delay(GRACE_MS)
                        release()
                        held = false
                    }
                }
        } finally {
            if (held) release()
        }
    }
}
