package io.github.nanomuse.focus

import android.app.*
import android.content.*
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.openminis.app.R
import io.github.nanomuse.widget.QuickWidgets
import kotlinx.coroutines.*

/** 使用系统闹钟唤醒结算，系统延迟只影响提示，不增加计时时长。 */
object FocusAlarm {
    private const val REQUEST=48110

    /** 桌面倒计时仅在系统承诺准时回调时使用Chronometer，避免到期后显示负数。 */
    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return runCatching { context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }
            .getOrDefault(false)
    }

    /** 强制会话的时钟由守护通知承担，普通会话使用独立计时通知。 */
    fun schedule(context:Context,row:FocusSession?, guarded: Boolean = false) {
        val manager=context.getSystemService(AlarmManager::class.java)
        val intent=Intent(context,FocusAlarmReceiver::class.java)
        val existing=PendingIntent.getBroadcast(context,REQUEST,intent,PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        existing?.let { manager.cancel(it);it.cancel() }
        // 锁屏与状态栏的实时计时随同一次调度更新；结束、删除或换账号时立即移除。
        FocusLiveUpdate.show(context, row.takeUnless { guarded })
        if(row?.status!="running") return
        intent.putExtra("owner",row.ownerKey).putExtra("id",row.id).putExtra("revision",row.revision)
        val pending=PendingIntent.getBroadcast(context,REQUEST,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val deadline=SystemClock.elapsedRealtime()+(row.targetMs-FocusStore.elapsed(row,context)).coerceAtLeast(0)
        // 普通计时不依赖精确闹钟权限；获得权限时准时刷新锁屏与桌面倒计时。
        val alarmType = AlarmManager.ELAPSED_REALTIME_WAKEUP
        val exactAllowed = canScheduleExact(context)
        if (exactAllowed) {
            try {
                manager.setExactAndAllowWhileIdle(alarmType, deadline, pending)
                return
            } catch (_: SecurityException) {
                // 用户可能刚在系统设置中撤销授权，继续按普通闹钟运行计时。
            }
        }
        manager.setAndAllowWhileIdle(alarmType, deadline, pending)
    }
}

/** 只结算当前账号的真实记录，通知不带用户任务文字。 */
class FocusAlarmReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val pending=goAsync()
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            try {
                val store=FocusStore.get(context)
                if(intent.getStringExtra("owner")!=store.ownerKey) return@launch
                val id = intent.getStringExtra("id") ?: return@launch
                val revision = intent.getLongExtra("revision", -1L)
                if (revision < 1) return@launch
                val settlement = store.settleAlarm(id, revision)
                if (settlement.session == null) return@launch
                // 确保组件刷新失败或超过广播时限时，不会吞掉已提交的到时提示。
                if (settlement.shouldNotify) {
                    io.github.nanomuse.account.AccountData.withTodoOwnerMutation(store.ownerKey, store.ownerEpoch) {
                        notifyFinished(context)
                    }
                }
                store.refresh()
                QuickWidgets.refreshFocusNow(context)
            } catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { /* 账号切换或数据库不可用时不发布成功通知。 */ }
            finally { pending.finish() }
        }
    }
    private fun notifyFinished(context:Context) {
        val manager=context.getSystemService(NotificationManager::class.java)
        val channel="nanomuse_focus"
        manager.createNotificationChannel(NotificationChannel(channel,context.getString(R.string.nm_focus_title),NotificationManager.IMPORTANCE_DEFAULT))
        val launch=context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            action=Intent.ACTION_VIEW
            data=android.net.Uri.parse("nanomuse://views/focus")
        }
        val content=launch?.let { PendingIntent.getActivity(context,48111,it,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val notification=NotificationCompat.Builder(context,channel).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(context.getString(R.string.nm_focus_finished)).setContentText(context.getString(R.string.nm_focus_finished_hint))
            .setAutoCancel(true).setContentIntent(content).build()
        try { manager.notify(48111,notification) } catch(_:SecurityException) { /* 通知未授权时仍保留已结束记录。 */ }
    }
}
