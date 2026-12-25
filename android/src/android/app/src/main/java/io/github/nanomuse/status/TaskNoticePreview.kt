package io.github.nanomuse.status

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.service.DynamicIslandSupport
import io.github.nanomuse.chat.ConversationRun
import io.github.nanomuse.chat.TaskNotice
import io.github.nanomuse.chat.TaskOutcome
import io.github.nanomuse.chat.TaskResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 仅在用户主动试用时展示一条可划走的通知，不接入任务记录或前台服务。 */
internal object TaskNoticePreview {
    private const val TAG = "nivo:task-preview"
    private const val ID = 9013
    private const val RUN_MS = 6_000L
    private const val TOTAL_MS = 9_000L
    private val lock = Mutex()

    /** 返回需要开启的通知设置；页面退出或结束预览时由调用方取消协程。 */
    suspend fun show(context: Context): Intent? = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(NotificationManager::class.java)
        blockedSettings(context, manager)?.let { return@withContext it }
        // 快速重开时要等旧预览清理结束，避免旧协程移除新通知。
        lock.withLock {
            try {
                play(context, manager)
            } finally {
                manager.cancel(TAG, ID)
            }
        }
        null
    }

    private fun blockedSettings(context: Context, manager: NotificationManager): Intent? {
        if (!manager.areNotificationsEnabled()) {
            return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        manager.createNotificationChannel(TaskNotification.channel(context))
        val channel = manager.getNotificationChannel(TaskNotification.CHANNEL_ID)
        if (channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE) return null
        return Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, TaskNotification.CHANNEL_ID)
    }

    private suspend fun play(context: Context, manager: NotificationManager) {
        val start = SystemClock.elapsedRealtime()
        var lastStyle: NotificationBrand.Selection? = null
        var wasSystemTimer = false
        var wasDone = false
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (now - start >= TOTAL_MS) return
            // 被手动划走后不再重新发布，也不以无标签的真实任务通知作判断。
            if (lastStyle != null && manager.activeNotifications.none { it.tag == TAG && it.id == ID }) return
            val style = NotificationBrand.choice(context)
            val isDone = now - start >= RUN_MS
            val systemTimer = style.layout.usesSystemTimer(live = !isDone && liveEnabled(context))
            if (lastStyle != style || isDone != wasDone || systemTimer != wasSystemTimer) {
                val title = context.getString(R.string.nm_notification_preview_title, context.getString(style.variant.labelRes))
                val notice = sample(title, start, isDone)
                manager.notify(TAG, ID, TaskNotification.preview(context, notice, systemTimer))
                lastStyle = style
                wasDone = isDone
                wasSystemTimer = systemTimer
            }
            delay(TaskIconPolicy.nextDelay(start, SystemClock.elapsedRealtime()))
        }
    }

    private fun sample(title: String, start: Long, isDone: Boolean): TaskNotice = if (isDone) {
        TaskNotice(emptyList(), TaskResult(TAG, RUN_MS, TaskOutcome.DONE, title))
    } else {
        TaskNotice(listOf(ConversationRun(TAG, start, title)), null)
    }

    private fun liveEnabled(context: Context): Boolean {
        val app = (context.applicationContext as? MinisApp)?.takeIf { it.subsystemsReady() } ?: return false
        return DynamicIslandSupport.isDynamicIslandActive(context, app.backgroundSettingsRepository.dynamicIslandEnabled.value)
    }
}
