package io.github.nanomuse.focus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import androidx.annotation.RequiresApi
import com.openminis.app.R
import com.openminis.app.service.DynamicIslandSupport
import java.util.Date

/**
 * The running focus session as an Android 16 Live Update (docs/design.md): a promoted ongoing
 * notification carrying the timer's own clock, counting down for a pomodoro or a break and up for
 * a stopwatch, so the time stays on the lock screen and in the status bar while the app is away.
 * It posts only where the system offers promotion (Android 16 with the app's Live updates switch
 * on); elsewhere nothing changes. A paused session shows that it is paused and no clock. It is
 * removed as soon as the session finishes, is deleted or the account changes. Like the end alert,
 * it never carries the task's text: the lock screen shows the mode, not what the person works on.
 */
object FocusLiveUpdate {
    private const val ID = 48112
    private const val OPEN_REQUEST = 48113
    private const val CHANNEL = "nanomuse_focus_live"

    /** The extras key Android 16 reads for a promotion request (as AgentForegroundService sets it). */
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    /** Shows, updates or removes the Live Update for [row], the account's active session or null. */
    fun show(context: Context, row: FocusSession?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = row?.takeIf { it.deletedAt == null && (it.status == "running" || it.status == "paused") }
        if (active == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA ||
            !DynamicIslandSupport.isDynamicIslandCapable(context)
        ) {
            manager.cancel(ID)
            return
        }
        try {
            manager.notify(ID, build(context, manager, active))
        } catch (_: SecurityException) {
            // Notifications not allowed: the timer itself carries on unchanged.
        }
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun build(context: Context, manager: NotificationManager, row: FocusSession): Notification {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.nm_focus_live_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val elapsed = FocusStore.elapsed(row, context)
        val now = System.currentTimeMillis()
        val stopwatch = row.mode == "stopwatch"
        val title = context.getString(if (row.mode == "break") R.string.nm_focus_live_break else R.string.nm_focus_live_focusing)
        val clock = DateFormat.getTimeFormat(context)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Not colorized and not a group summary: either would rule out the promotion.
            .setColorized(false)
            .setContentIntent(open(context))
        if (row.status == "running") {
            val left = (row.targetMs - elapsed).coerceAtLeast(0)
            // The system removes it at the end itself, so a late alarm (Doze) never leaves a clock
            // running past zero.
            builder.setShowWhen(true).setUsesChronometer(true).setTimeoutAfter(left.coerceAtLeast(1_000))
            if (stopwatch) {
                builder.setWhen(now - elapsed)
                    .setContentText(context.getString(R.string.nm_focus_live_started, clock.format(Date(now - elapsed))))
            } else {
                builder.setWhen(now + left).setChronometerCountDown(true)
                    .setContentText(context.getString(R.string.nm_focus_live_ends, clock.format(Date(now + left))))
            }
        } else {
            builder.setShowWhen(false)
                .setContentText(context.getString(R.string.nm_focus_paused))
                .setShortCriticalText(context.getString(R.string.nm_focus_live_paused))
        }
        builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        return builder.build()
    }

    /** Opens the Focus tab, as the end alert does. */
    private fun open(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("nanomuse://views/focus")
        } ?: return null
        return PendingIntent.getActivity(context, OPEN_REQUEST, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
