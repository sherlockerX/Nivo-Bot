package io.github.nanomuse.hands.vscreen

/** 热压力只决定负载和阻塞原因，不直接切换副屏控制权。 */
internal enum class ScreenThermalMode { NORMAL, REDUCED, PAUSED, UNAVAILABLE }

/** 系统等级与图像频率策略；未知等级保留原整数，读取失败时等级为空。 */
internal data class ScreenThermalDecision(
    val status: Int?,
    val mode: ScreenThermalMode,
    val previewIntervalMs: Long,
    val captureIntervalMs: Long,
    val failureCode: String?,
)

/** 不依赖Android的热压力判定，等级取自PowerManager公开的0至6定义。 */
internal object ScreenThermalPolicy {
    /** 严重等级先降载，临界及以上暂停，未知读数使用独立错误原因。 */
    fun evaluate(status: Int?): ScreenThermalDecision = when (status) {
        in 0..2 -> ScreenThermalDecision(status, ScreenThermalMode.NORMAL, 250, 400, null)
        3 -> ScreenThermalDecision(status, ScreenThermalMode.REDUCED, 1_000, 1_000, null)
        in 4..6 -> ScreenThermalDecision(status, ScreenThermalMode.PAUSED, 1_000, 1_000, "THERMAL_PAUSED")
        else -> ScreenThermalDecision(status, ScreenThermalMode.UNAVAILABLE, 1_000, 1_000, "THERMAL_STATUS_UNAVAILABLE")
    }
}

/** 每次刷新都读取系统来源，仅在等级或异常类型变化时通知诊断，不记录异常正文。 */
internal class ScreenThermalMonitor(
    private val readStatus: () -> Int,
    private val onChange: (ScreenThermalDecision, String?) -> Unit = { _, _ -> },
) {
    /** 最近一次真实读取的决策；首次刷新前使用未知状态。 */
    @Volatile
    var current: ScreenThermalDecision = ScreenThermalPolicy.evaluate(null)
        private set

    private var previousExceptionClass: String? = null

    /** 串行读取并发布最新决策，不复用旧读数，也不自动恢复已暂停的控制权。 */
    @Synchronized
    fun refresh(): ScreenThermalDecision {
        var exceptionClass: String? = null
        val decision = try {
            ScreenThermalPolicy.evaluate(readStatus())
        } catch (problem: Exception) {
            exceptionClass = problem.javaClass.simpleName
            ScreenThermalPolicy.evaluate(null)
        }
        val hasChanged = decision != current || exceptionClass != previousExceptionClass
        current = decision
        previousExceptionClass = exceptionClass
        if (hasChanged) onChange(decision, exceptionClass)
        return decision
    }
}
