package com.openminis.app.data.repository

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.openminis.app.R

/** nanoMuse: 管理Nivo桌面图标。沿用前三个别名与偏好键，升级时保留桌面入口。 */
object AppIconRepository {
    private const val TAG = "AppIconRepository"
    private const val PREFS = "app_icon_prefs"
    private const val KEY_SELECTED_ID = "selected_icon_id"
    private const val ALIAS_PREFIX = "com.openminis.app.MainActivityIcon"

    /** 启动别名、系统图标、应用内原图和本地化名称共用一份映射。 */
    enum class Variant(
        val id: String,
        alias: String,
        @get:DrawableRes val launcherRes: Int,
        @get:DrawableRes val artworkRes: Int,
        @get:StringRes val labelRes: Int,
    ) {
        Auto("auto", "Auto", R.mipmap.ic_launcher, R.mipmap.ic_launcher_foreground, R.string.nm_icon_iris),
        ClassicLight(
            "classic_light", "Light", R.mipmap.ic_launcher_classic_light,
            R.mipmap.ic_launcher_foreground_light, R.string.nm_icon_spectrum,
        ),
        ClassicDark(
            "classic_dark", "Dark", R.mipmap.ic_launcher_classic_dark,
            R.mipmap.ic_launcher_foreground_dark, R.string.nm_icon_graphite,
        ),
        Gold(
            "gold", "Gold", R.mipmap.ic_launcher_gold,
            R.mipmap.ic_launcher_foreground_gold, R.string.nm_icon_gold,
        ),
        Sunset(
            "sunset", "Sunset", R.mipmap.ic_launcher_sunset,
            R.mipmap.ic_launcher_foreground_sunset, R.string.nm_icon_sunset,
        );

        val aliasClass = ALIAS_PREFIX + alias

        companion object {
            /** 缺少偏好或旧版未知选项时使用默认款。 */
            fun fromId(id: String?): Variant = entries.firstOrNull { it.id == id } ?: Auto
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 以系统的桌面入口为准，切换后进程立即结束时，磁盘偏好可能仍停留在上一款。 */
    fun current(context: Context): Variant {
        val launcher = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        val active = try {
            context.packageManager.resolveActivity(launcher, 0)?.activityInfo?.name
        } catch (failure: SecurityException) {
            Log.w(TAG, "桌面入口查询受限，使用上次保存的图标", failure)
            null
        }
        return Variant.entries.firstOrNull { it.aliasClass == active }
            ?: Variant.fromId(prefs(context).getString(KEY_SELECTED_ID, null))
    }

    /** 仅在系统切换成功后保存偏好；不让切换中的用户丢失唯一启动入口。 */
    @Synchronized
    fun apply(context: Context, target: Variant): Boolean {
        val app = context.applicationContext
        val manager = app.packageManager
        if (current(app) == target) return false
        return try {
            val changes = Variant.entries.sortedBy { it != target }.associate { variant ->
                val state = if (variant == target) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                ComponentName(app, variant.aliasClass) to state
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.setComponentEnabledSettings(changes.map { (component, state) ->
                    PackageManager.ComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                })
            } else {
                switchLegacy(manager, changes)
            }
            prefs(app).edit().putString(KEY_SELECTED_ID, target.id).apply()
            io.github.nanomuse.status.NotificationBrand.launcherChanged(app, target) // nanoMuse: 仅在通知跟随桌面时刷新。
            true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "无法切换桌面图标", failure)
            false
        }
    }

    /** Android 8至12先启用新入口。逐项切换失败时逆序还原，最后才关闭新入口。 */
    private fun switchLegacy(manager: PackageManager, changes: Map<ComponentName, Int>) {
        val originals = changes.keys.associateWith { manager.getComponentEnabledSetting(it) }
        val applied = mutableListOf<ComponentName>()
        try {
            for ((component, state) in changes) {
                if (originals.getValue(component) == state) continue
                manager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                applied.add(component)
            }
        } catch (failure: RuntimeException) {
            for (component in applied.asReversed()) {
                manager.setComponentEnabledSetting(component, originals.getValue(component), PackageManager.DONT_KILL_APP)
            }
            throw failure
        }
    }
}
