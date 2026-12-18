package io.github.nanomuse.status

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/** 只申请提升，不强写系统决定的状态位。普通通知始终可独立使用。 */
internal object LiveStatus {
    /** 共享原生与兼容构建器使用的实时更新请求。 */
    fun request(notification: Notification, enabled: Boolean): Notification {
        if (enabled && Build.VERSION.SDK_INT >= 36) notification.extras.putBoolean("android.requestPromotedOngoing", true)
        return notification
    }

    /** 厂商系统即使有权限也可能不提升这条通知，按当前通知的实际标志去重。 */
    fun promoted(context: Context, id: Int): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        return runCatching {
            context.getSystemService(NotificationManager::class.java).activeNotifications.any {
                it.id == id && it.notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0
            }
        }.getOrDefault(false)
    }
}
