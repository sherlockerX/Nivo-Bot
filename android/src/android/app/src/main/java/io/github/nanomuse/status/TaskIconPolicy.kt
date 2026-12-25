package io.github.nanomuse.status

/** 右侧计时和系统实时更新使用不同的通知模板，只有自动模式跟随实时更新。 */
internal enum class TaskTimerLayout {
    AUTOMATIC, RIGHT, SYSTEM;

    /** 实时更新权限变化时也要尊重用户明确选择的布局。 */
    fun usesSystemTimer(live: Boolean): Boolean = this == SYSTEM || (this == AUTOMATIC && live)
}

/** 普通通知和系统模板都使用真正的计时控件，不把文字绘制到大图标。 */
internal object TaskIconPolicy {
    /** 只在尚未选择新布局时读取旧选项。OriginOS的系统模板会将时间挤到标题后。 */
    fun initialLayout(brand: String, manufacturer: String, legacySystemTimer: Boolean): TaskTimerLayout {
        val isOriginDevice = listOf(brand, manufacturer).any {
            it.equals("vivo", ignoreCase = true) || it.equals("iqoo", ignoreCase = true)
        }
        return when {
            isOriginDevice -> TaskTimerLayout.RIGHT
            legacySystemTimer -> TaskTimerLayout.SYSTEM
            else -> TaskTimerLayout.AUTOMATIC
        }
    }

    /** 系统模板接受墙钟时间，耗时始终根据本轮的单调时钟起点计算。 */
    fun wallStart(startedAt: Long, elapsedNow: Long, wallNow: Long): Long =
        wallNow - (elapsedNow - startedAt).coerceAtLeast(0L)

    /** 普通通知的多行计时由系统维护，实时更新不支持多行自定义控件。 */
    fun needsListRefresh(taskCount: Int, live: Boolean) = live && taskCount > 1

    /** 始终用相同的单调时钟计算下次更新，避免累积通知构建耗时。 */
    fun nextDelay(start: Long, now: Long): Long = 1_000L - (now - start).coerceAtLeast(0L) % 1_000L
}
