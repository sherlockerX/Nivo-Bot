package io.github.nanomuse.status

import android.app.Notification
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.openminis.app.R
import com.openminis.app.data.repository.AppIconRepository
import com.openminis.app.data.repository.AppIconRepository.Variant
import io.github.nanomuse.focus.FocusLiveUpdate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 独立保存通知款式，未指定时跟随桌面图标。 */
internal object NotificationBrand {
    // Android 17公开了这个请求字段。旧系统仍使用各款单色轮廓和对应的强调色。
    private const val PREFER_SMALL_ICON = Notification.EXTRA_PREFER_SMALL_ICON
    private const val PREFS = "notification_brand"
    private const val KEY_VARIANT = "variant"
    private const val KEY_SYSTEM_TIMER = "system_timer"
    private const val KEY_LAYOUT = "task_timer_layout"

    /** 显式选择和跟随模式即使当前同色，也需要区分。 */
    data class Selection(val variant: Variant, val followsLauncher: Boolean, val layout: TaskTimerLayout)

    private val selection = MutableStateFlow<Selection?>(null)
    val changes = selection.asStateFlow()

    /** 读取保存的款式。旧版、缺失或不再支持的选项均跟随当前桌面入口。 */
    fun read(context: Context): Selection {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_VARIANT, null)
        val fixed = Variant.entries.firstOrNull { it.id == saved }
        val storedLayout = prefs.getString(KEY_LAYOUT, null)
        val layout = TaskTimerLayout.entries.firstOrNull { it.name == storedLayout }
            ?: TaskIconPolicy.initialLayout(Build.BRAND, Build.MANUFACTURER, prefs.getBoolean(KEY_SYSTEM_TIMER, false))
        return Selection(fixed ?: AppIconRepository.current(context), fixed == null, layout)
    }

    /** 首次显示时解析一次，计时每次重绘只读内存。 */
    fun choice(context: Context): Selection {
        selection.value?.let { return it }
        selection.compareAndSet(null, read(context))
        return checkNotNull(selection.value)
    }

    /** 所有通知统一读取当前生效的图标。 */
    fun current(context: Context): Variant = choice(context).variant

    /** 传入空值恢复跟随桌面。切换时只刷新仍在显示的任务和专注。 */
    @Synchronized
    fun select(context: Context, variant: Variant?) {
        val next = choice(context).copy(variant = variant ?: AppIconRepository.current(context), followsLauncher = variant == null)
        if (choice(context) == next) return
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (variant == null) editor.remove(KEY_VARIANT) else editor.putString(KEY_VARIANT, variant.id)
        editor.apply()
        selection.value = next
        FocusLiveUpdate.refreshIcon(context.applicationContext)
    }

    /** 桌面切换只更新跟随模式。冷启动时先检查保存的独立选择。 */
    @Synchronized
    fun launcherChanged(context: Context, variant: Variant) {
        if (!choice(context).followsLauncher) return
        selection.value = choice(context).copy(variant = variant)
        FocusLiveUpdate.refreshIcon(context.applicationContext)
    }

    /** 仅改变AI任务的计时方式，保留已选择的图标和专注提醒。 */
    @Synchronized
    fun setTimerLayout(context: Context, layout: TaskTimerLayout) {
        val current = choice(context)
        if (current.layout == layout) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAYOUT, layout.name).apply()
        selection.value = current.copy(layout = layout)
    }

    /** 通知小图使用真实轮廓，避免将不透明的启动图标染成白色方块。 */
    fun mark(variant: Variant): Int = when (variant) {
        Variant.Auto -> R.drawable.ic_stat_nanomuse
        Variant.ClassicLight -> R.drawable.nm_stat_nivo_light
        Variant.ClassicDark -> R.drawable.nm_stat_nivo_dark
        Variant.Gold -> R.drawable.nm_stat_nivo_gold
        Variant.Sunset -> R.drawable.nm_stat_nivo_sunset
    }

    /** 取每款图标的深色笔画，系统可以按明暗模式再次调整对比度。 */
    fun accent(variant: Variant): Int = when (variant) {
        Variant.Auto -> 0xFF4254D6.toInt()
        Variant.ClassicLight -> 0xFFB31C60.toInt()
        Variant.ClassicDark -> 0xFF53585F.toInt()
        Variant.Gold -> 0xFF895305.toInt()
        Variant.Sunset -> 0xFF8C39C6.toInt()
    }

    /** 向支持该选项的系统请求使用通知小图标，保留调用方原有的附加字段。 */
    fun apply(builder: NotificationCompat.Builder, context: Context): NotificationCompat.Builder {
        val variant = current(context)
        builder.extras.putBoolean(PREFER_SMALL_ICON, true)
        return builder.setSmallIcon(mark(variant)).setColor(accent(variant))
    }

    /** 与兼容通知使用相同的单色标记和强调色。 */
    fun apply(builder: Notification.Builder, context: Context): Notification.Builder {
        val variant = current(context)
        builder.extras.putBoolean(PREFER_SMALL_ICON, true)
        return builder.setSmallIcon(mark(variant)).setColor(accent(variant))
    }

    /** 系统能在重新挂载卡片时自行选色，旧版使用当前配置。 */
    fun bindClock(views: RemoteViews, context: Context) {
        val variant = current(context)
        if (Build.VERSION.SDK_INT >= 31) {
            views.setColorInt(R.id.nm_notice_clock, "setTextColor", accent(variant), nightAccent(variant))
            views.setColorStateList(
                R.id.nm_notice_timer, "setBackgroundTintList",
                ColorStateList.valueOf(clockSurface(variant, false)), ColorStateList.valueOf(clockSurface(variant, true)),
            )
        } else {
            views.setTextColor(R.id.nm_notice_clock, clockColor(context))
        }
    }

    /** 夜间选亮色保证时钟与深色面板之间有足够对比度。 */
    fun clockColor(context: Context): Int {
        val variant = current(context)
        return if (isNight(context)) nightAccent(variant) else accent(variant)
    }

    private fun isNight(context: Context) =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** 计时底色与设置页和普通卡片一致。 */
    fun clockSurface(context: Context): Int = clockSurface(current(context), isNight(context))

    /** 保留五款图标的色相，数字与背景分开配色以适配深浅两种模式。 */
    fun clockSurface(variant: Variant, isDark: Boolean): Int = when (variant) {
        Variant.Auto -> if (isDark) 0xFF30375B else 0xFFE8EDFF
        Variant.ClassicLight -> if (isDark) 0xFF50273D else 0xFFFFE7F1
        Variant.ClassicDark -> if (isDark) 0xFF343941 else 0xFFEAEDF0
        Variant.Gold -> if (isDark) 0xFF493619 else 0xFFFFEFCF
        Variant.Sunset -> if (isDark) 0xFF432A58 else 0xFFF6E7FF
    }.toInt()

    /** 暗色主题使用亮色前景。 */
    internal fun nightAccent(variant: Variant): Int = when (variant) {
        Variant.Auto -> 0xFFBBC5FF.toInt()
        Variant.ClassicLight -> 0xFFFFAAD1.toInt()
        Variant.ClassicDark -> 0xFFD1D6DF.toInt()
        Variant.Gold -> 0xFFFFD581.toInt()
        Variant.Sunset -> 0xFFDEB5FF.toInt()
    }
}
