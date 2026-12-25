package io.github.nanomuse.focus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import io.github.nanomuse.deeplink.OwnScheme
import io.github.nanomuse.ui.focus.formatFocusDuration
import io.github.nanomuse.status.LiveStatus
import io.github.nanomuse.status.NotificationBrand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.openminis.app.R
import com.openminis.app.service.DynamicIslandSupport
import java.util.Date

/** 系统负责绘制时钟。锁屏仅展示模式与时间，不包含任务内容。 */
object FocusLiveUpdate {
    private const val ID = 48112
    private const val OPEN_REQUEST = 48113
    private const val CHANNEL = "nanomuse_focus_live"

    /** 只重绘仍在展示的当前账号专注，不重置闹钟，也不恢复用户划掉的通知。 */
    internal fun refreshIcon(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return@launch
                val current = manager.activeNotifications.firstOrNull { it.id == ID && it.notification.channelId == CHANNEL }
                    ?: return@launch
                if (current.notification.color == NotificationBrand.accent(NotificationBrand.current(context))) return@launch
                val store = FocusStore.get(context)
                store.transaction {
                    val row = store.dao.active(store.ownerKey) ?: return@transaction
                    if (store.database.lockDao().activeForSession(store.ownerKey, row.id) != null) return@transaction
                    if (row.status == "running" && row.bootCount != FocusStore.boot(context)) return@transaction
                    // 换图标时如果已暂停、结束或重新开始，由对应的状态更新负责显示。
                    if (manager.activeNotifications.any { it.key == current.key && it.postTime == current.postTime }) {
                        show(context, row)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("FocusLiveUpdate", "无法刷新专注通知图标", failure)
            }
        }
    }

    /** 实时更新不可用时仍发布普通静默通知，不影响计时和到时提醒。 */
    fun show(context: Context, row: FocusSession?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = row?.takeIf { it.deletedAt == null && (it.status == "running" || it.status == "paused") }
        try {
            val elapsed = active?.let { FocusStore.elapsed(it, context) } ?: 0L
            if (active == null || elapsed >= active.targetMs || !manager.areNotificationsEnabled()) {
                manager.cancel(ID)
                return
            }
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                context.getString(R.string.nm_focus_live_channel), NotificationManager.IMPORTANCE_LOW))
            manager.notify(ID, build(context, active, elapsed, System.currentTimeMillis(),
                DynamicIslandSupport.isDynamicIslandCapable(context)))
        } catch (_: RuntimeException) {
            // 部分系统会在切换权限时拒绝通知，不能中断后续闹钟注册。
        }
    }

    /** 暂停时固定数字，恢复时从累计有效时长重建系统时钟。 */
    internal fun build(context: Context, row: FocusSession, elapsed: Long, now: Long, promote: Boolean): Notification {
        val stopwatch = row.mode == "stopwatch"
        val title = context.getString(when {
            row.status == "paused" -> R.string.nm_focus_live_paused
            row.mode == "break" -> R.string.nm_focus_live_break
            stopwatch -> R.string.nm_focus_stopwatch
            else -> R.string.nm_focus_live_focusing
        })
        val clock = DateFormat.getTimeFormat(context)
        val builder = Notification.Builder(context, CHANNEL)
            .also { NotificationBrand.apply(it, context) }
            .setContentTitle(title)
            .setCategory(if (Build.VERSION.SDK_INT >= 31) Notification.CATEGORY_STOPWATCH else Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Not colorized and not a group summary: either would rule out the promotion.
            .setColorized(false)
            .setContentIntent(open(context))
        if (row.status == "running") {
            val left = (row.targetMs - elapsed).coerceAtLeast(0)
            // The system removes it at the end itself, so a late alarm (Doze) never leaves a clock
            // running past zero.
            builder.setShowWhen(true).setUsesChronometer(true).setTimeoutAfter(left.coerceAtLeast(1))
            if (stopwatch) {
                builder.setWhen(now - elapsed)
                    .setContentText(context.getString(R.string.nm_focus_live_started, clock.format(Date(now - elapsed))))
            } else {
                builder.setWhen(now + left).setChronometerCountDown(true)
                    .setContentText(context.getString(R.string.nm_focus_live_ends, clock.format(Date(now + left))))
            }
        } else {
            val label = context.getString(if (stopwatch) R.string.nm_focus_stopwatch else R.string.nm_widget_focus_remaining_label)
            val duration = if (stopwatch) elapsed else row.targetMs - elapsed
            builder.setShowWhen(false).setContentText(label + " · " + formatFocusDuration(duration))
        }
        return LiveStatus.request(builder.build(), promote && row.status == "running")
    }

    /** 直达专注页，切换桌面图标后，先前发出的通知仍能打开。 */
    internal fun open(context: Context, requestCode: Int = OPEN_REQUEST): PendingIntent {
        val launch = OwnScheme.intent(context, Uri.parse("nanomuse://views/focus"))
        return PendingIntent.getActivity(context, requestCode, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
