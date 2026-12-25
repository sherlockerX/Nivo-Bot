package io.github.nanomuse.status

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.openminis.app.R
import io.github.nanomuse.chat.ConversationRun
import io.github.nanomuse.chat.ConversationRunLedger
import io.github.nanomuse.chat.TaskNotice
import io.github.nanomuse.chat.TaskOutcome
import io.github.nanomuse.chat.TaskResult
import io.github.nanomuse.deeplink.OwnScheme
import io.github.nanomuse.routines.ScheduledResult

/** 普通卡片用右侧彩色秒表，系统模板由通知栏接管计时。 */
internal object TaskNotification {
    const val CHANNEL_ID = "agent_status"
    private const val MAX_VISIBLE_RUNS = 5

    /** 预览和真实任务共用同一渠道，保留用户在系统中设置的通知偏好。 */
    fun channel(context: Context) = NotificationChannel(
        CHANNEL_ID, context.getString(R.string.bg_service_channel_name), NotificationManager.IMPORTANCE_LOW,
    ).apply {
        description = context.getString(R.string.bg_service_channel_description)
        setShowBadge(false)
    }

    /** 每一行的链接使用独立URI，系统不会用最后一行覆盖前面的会话。 */
    fun openChat(context: Context, sessionId: String?): PendingIntent {
        val intent = if (sessionId == null) {
            Intent(context, com.openminis.app.MainActivity::class.java)
        } else {
            OwnScheme.intent(context, destination(sessionId))
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** 计时中的脚本可能没有对应聊天，使用定时任务的运行记录入口。 */
    internal fun destination(sessionId: String): Uri {
        val taskId = ScheduledResult.taskIdForRun(sessionId)
        val uri = Uri.Builder().scheme(OwnScheme.INTERNAL)
        return if (taskId == null) uri.authority("session").appendPath(sessionId).build()
        else uri.authority("settings").appendPath("scheduled_tasks").appendPath(taskId).build()
    }

    /** 显示动作，不在通知中拼接原始工具名、参数和终端命令。 */
    fun actionLabel(context: Context, tool: String?): String = when (tool) {
        null -> context.getString(R.string.nm_steps_title_thinking)
        "shell_execute" -> context.getString(R.string.nm_step_running_command)
        "browser_use" -> context.getString(R.string.nm_step_using_browser)
        "memory_get", "memory_write" -> context.getString(R.string.nm_step_using_memory)
        "web_search" -> context.getString(R.string.nm_notif_searching)
        "file_read" -> context.getString(R.string.nm_step_reading, context.getString(R.string.nm_feed_info_file))
        "file_write", "file_edit" -> context.getString(R.string.nm_step_editing, context.getString(R.string.nm_feed_info_file))
        else -> context.getString(R.string.nm_status_working)
    }

    /** 让服务和后台完成通知共用同一份任务结果文案。 */
    fun resultLabel(context: Context, outcome: TaskOutcome): String = context.getString(when (outcome) {
        TaskOutcome.DONE -> R.string.nm_tool_done
        TaskOutcome.FAILED -> R.string.nm_task_failed
        TaskOutcome.STOPPED -> R.string.nm_screen_status_stopped
    })

    /** 固定的完成用时，不受服务运行时间、后台查标题耗时或系统校时影响。 */
    fun duration(context: Context, result: TaskResult): String =
        context.getString(R.string.nm_turn_elapsed, ConversationRunLedger.elapsed(result.durationMs))

    /** 构造常驻状态；只有真正运行的任务才带停止入口和计时。 */
    fun ongoing(
        context: Context,
        channel: String,
        notice: TaskNotice,
        action: String,
        open: PendingIntent,
        stop: PendingIntent,
        promote: Boolean,
        layout: TaskTimerLayout = NotificationBrand.choice(context).layout,
    ): Notification {
        val builder = Notification.Builder(context, channel)
            .setContentIntent(open).setOngoing(true).setCategory(Notification.CATEGORY_SERVICE)
        if (notice.running.isNotEmpty()) {
            val close = Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel)
            val stopLabel = if (notice.running.size > 1) R.string.nm_notif_stop_all else R.string.bg_service_stop_action
            builder.addAction(Notification.Action.Builder(close, context.getString(stopLabel), stop).build())
            if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        val live = promote && Build.VERSION.SDK_INT >= 36 && notice.running.isNotEmpty()
        return render(context, builder, notice, action, layout.usesSystemTimer(live), live)
    }

    /** 仅展示样式，不创建聊天、停止按钮或系统实时活动。 */
    fun preview(context: Context, notice: TaskNotice, systemTimer: Boolean): Notification {
        val builder = Notification.Builder(context, CHANNEL_ID).setTimeoutAfter(12_000L)
        // 款式名是本地文案，不受聊天摘要的18字限制。折叠区按实际宽度省略，展开仍能读全。
        return render(context, builder, notice, actionLabel(context, null), systemTimer, live = false,
            previewTitle = notice.running.singleOrNull()?.brief)
    }

    private fun render(
        context: Context, builder: Notification.Builder, notice: TaskNotice,
        action: String, systemTimer: Boolean, live: Boolean, previewTitle: String? = null,
    ): Notification {
        val first = notice.running.firstOrNull()
        val result = notice.result
        val fallback = context.getString(R.string.nm_notif_chat_fallback)
        val title = when {
            notice.running.size > 1 -> context.getString(R.string.nm_notif_active_chats, notice.running.size)
            first != null -> action
            result != null -> result.preview.ifBlank { fallback }
            else -> context.getString(R.string.nm_notif_ready)
        }
        val detail = when {
            first != null -> previewTitle ?: first.preview(fallback)
            result != null -> duration(context, result)
            else -> context.getString(R.string.nm_notif_waiting)
        }
        NotificationBrand.apply(builder, context).setContentTitle(title).setContentText(detail)
            .setOnlyAlertOnce(true).setShowWhen(false).setUsesChronometer(false)
        if (first != null && systemTimer) {
            return nativeRunning(context, builder, notice.running, action, detail, live)
        }
        if (result != null && systemTimer) {
            val label = resultLabel(context, result.outcome)
            return builder.setContentTitle(label).setContentText("$title · $detail")
                .setStyle(Notification.BigTextStyle().bigText("$title · $detail"))
                .build()
        }
        val label = result?.let { resultLabel(context, it.outcome) }
        if (label != null) builder.setContentTitle(label).setContentText("$title · $detail")
        // 语音助手和原生模板以动作为标题。普通卡片优先固定任务名，工具切换只更新小字。
        val single = notice.running.size == 1
        val heading = if (single) detail else title
        val caption = if (single) title else detail
        val content = card(context, heading, caption, first?.startedAt, result)
        val expanded = if (notice.running.size > 1) rows(context, notice.running, fallback)
            else card(context, heading, caption, first?.startedAt, result, expanded = true)
        builder.setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(content).setCustomBigContentView(expanded)
        return builder.build()
    }

    /** 后台提醒沿用原有渠道、会话链接和自动清除策略。 */
    fun decorateResult(
        builder: NotificationCompat.Builder, context: Context, title: String, result: TaskResult,
        systemTimer: Boolean = NotificationBrand.choice(context).layout.usesSystemTimer(live = false),
    ) {
        val label = resultLabel(context, result.outcome)
        val detail = duration(context, result)
        val heading = result.preview.ifBlank { title }
        NotificationBrand.apply(builder, context)
            .setContentTitle(heading).setShowWhen(false).setUsesChronometer(false)
        if (systemTimer) {
            builder.setContentTitle(label).setContentText("$heading · $detail")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$heading · $detail"))
            return
        }
        val compact = card(context, heading, detail, null, result)
        val expanded = card(context, heading, detail, null, result, expanded = true)
        builder.setContentText("$label · $detail")
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(compact).setCustomBigContentView(expanded)
    }

    /** 系统模板自己安排秒表，留空大图槽，避免再次把图标放到计时的位置。 */
    private fun nativeRunning(
        context: Context, builder: Notification.Builder, running: List<ConversationRun>,
        action: String, heading: String, live: Boolean,
    ): Notification {
        val now = SystemClock.elapsedRealtime()
        val fallback = context.getString(R.string.nm_notif_chat_fallback)
        val first = running.first()
        val started = TaskIconPolicy.wallStart(first.startedAt, now, System.currentTimeMillis())
        builder.setWhen(started).setShowWhen(true).setUsesChronometer(true)
            .setColorized(false)
        if (running.size == 1) {
            builder.setContentTitle(heading).setContentText(action)
                .setStyle(Notification.BigTextStyle().bigText(action))
        } else if (live) {
            val lines = running.take(MAX_VISIBLE_RUNS).joinToString("\n") {
                "${it.preview(fallback)} · ${ConversationRunLedger.elapsed(now - it.startedAt)}"
            }
            builder.setStyle(Notification.BigTextStyle().bigText(lines))
        } else {
            builder.setCustomBigContentView(rows(context, running, fallback))
        }
        if (live && running.size > 1 && Build.VERSION.SDK_INT >= 36) {
            builder.setShortCriticalText(running.size.toString())
        }
        return LiveStatus.request(builder.build(), live)
    }

    private fun rows(context: Context, running: List<ConversationRun>, fallback: String): RemoteViews =
        RemoteViews(context.packageName, R.layout.nm_task_notice_list).apply {
            removeAllViews(R.id.nm_notice_list)
            for (run in running.take(MAX_VISIBLE_RUNS)) {
                val child = card(context, run.preview(fallback), null, run.startedAt, null)
                // 展开区高度有限，超过三项时缩小行间留白，整行都可打开对应对话。
                val rowHeight = when (running.size) {
                    in 5..Int.MAX_VALUE -> 32
                    4 -> 40
                    else -> 48
                }
                child.setInt(R.id.nm_notice_row, "setMinimumHeight", (rowHeight * context.resources.displayMetrics.density).toInt())
                child.setOnClickPendingIntent(R.id.nm_notice_row, openChat(context, run.sessionId))
                addView(R.id.nm_notice_list, child)
            }
        }

    private fun card(
        context: Context, title: String, detail: String?, start: Long?, result: TaskResult?, expanded: Boolean = false,
    ): RemoteViews =
        RemoteViews(context.packageName, R.layout.nm_task_notice).apply {
            val compact = isCompact(context)
            sizeText(context, compact, expanded, detail == null)
            setTextViewText(R.id.nm_notice_title, title)
            val caption = if (!expanded && result != null) compactDuration(context, result) else detail
            setTextViewText(R.id.nm_notice_detail, caption)
            setViewVisibility(R.id.nm_notice_detail, if (detail == null) View.GONE else View.VISIBLE)
            bindTimer(context, start)
            setViewVisibility(R.id.nm_notice_result, if (result == null) View.GONE else View.VISIBLE)
            if (result != null) bindResult(context, result.outcome)
        }

    private fun RemoteViews.bindTimer(context: Context, start: Long?) {
        val visibility = if (start == null) View.GONE else View.VISIBLE
        setViewVisibility(R.id.nm_notice_timer, visibility)
        setViewVisibility(R.id.nm_notice_clock, visibility)
        setChronometer(R.id.nm_notice_clock, start ?: 0L, null, start != null)
        if (start != null) NotificationBrand.bindClock(this, context)
    }

    private fun compactDuration(context: Context, result: TaskResult): String {
        val elapsed = ConversationRunLedger.elapsed(result.durationMs)
        if (result.durationMs >= 3_600_000L || context.resources.configuration.screenWidthDp < 360) return elapsed
        return context.getString(R.string.nm_notif_duration, elapsed)
    }

    private fun isCompact(context: Context): Boolean {
        val config = context.resources.configuration
        return config.screenWidthDp < 360 || config.fontScale >= 1.3f
    }

    private fun RemoteViews.sizeText(context: Context, compact: Boolean, expanded: Boolean, isListRow: Boolean) {
        val config = context.resources.configuration
        setBoolean(R.id.nm_notice_title, "setSingleLine", !expanded)
        setBoolean(R.id.nm_notice_detail, "setSingleLine", !expanded)
        if (expanded) {
            setInt(R.id.nm_notice_title, "setMaxLines", 2)
            setInt(R.id.nm_notice_detail, "setMaxLines", 2)
        }
        // 系统时钟会自行跨小时，预先为小时位留出空间，不依赖任务刷新。
        val size = when {
            isListRow -> 16f
            compact -> 18f
            else -> 20f
        }
        setTextViewTextSize(R.id.nm_notice_clock, TypedValue.COMPLEX_UNIT_SP, size)
        if (!expanded && config.fontScale > 1.25f) {
            // 折叠区有固定高度上限，展开后按用户字号显示。
            setTextViewTextSize(R.id.nm_notice_title, TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTextViewTextSize(R.id.nm_notice_detail, TypedValue.COMPLEX_UNIT_DIP, 14f)
            val clockSize = if (isListRow || config.screenWidthDp < 360) 18f else 20f
            setTextViewTextSize(R.id.nm_notice_clock, TypedValue.COMPLEX_UNIT_DIP, clockSize)
        }
    }

    private fun RemoteViews.bindResult(context: Context, outcome: TaskOutcome) {
        val (background, foreground) = when (outcome) {
            TaskOutcome.DONE -> R.drawable.nm_notice_badge to R.color.nm_notice_done
            TaskOutcome.FAILED -> R.drawable.nm_notice_failed to R.color.nm_notice_failed
            TaskOutcome.STOPPED -> R.drawable.nm_notice_stopped to R.color.nm_notice_stopped
        }
        setInt(R.id.nm_notice_result, "setBackgroundResource", background)
        if (Build.VERSION.SDK_INT >= 31) setColor(R.id.nm_notice_result, "setTextColor", foreground)
        else setTextColor(R.id.nm_notice_result, context.getColor(foreground))
        setTextViewText(R.id.nm_notice_result, resultLabel(context, outcome))
    }
}
