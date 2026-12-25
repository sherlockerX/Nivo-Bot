package io.github.nanomuse.usage

import com.openminis.app.data.db.UsageRecord
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import org.json.JSONObject

/** 按设备日历分组，避免用固定毫秒数跨越夏令时。 */
internal enum class UsagePeriod {
    DAY, WEEK, MONTH, ALL;

    /** 返回本周期第一天。 */
    fun start(date: LocalDate): LocalDate = when (this) {
        DAY, ALL -> date
        WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        MONTH -> date.withDayOfMonth(1)
    }

    /** 总是从周期起点翻页，避免月末日期逐月漂移。 */
    fun shift(date: LocalDate, amount: Long): LocalDate = when (this) {
        DAY -> date.plusDays(amount)
        WEEK -> start(date).plusWeeks(amount)
        MONTH -> start(date).plusMonths(amount)
        ALL -> date
    }
}

/** 输入总量由新输入、缓存读取和缓存创建组成。 */
internal data class TokenCounts(val fresh: Long = 0, val output: Long = 0, val read: Long = 0, val write: Long = 0) {
    val input get() = fresh + read + write
    val total get() = input + output

    /** 汇总互斥的计数，不再叠加上下文窗口。 */
    operator fun plus(other: TokenCounts) = TokenCounts(
        fresh + other.fresh, output + other.output, read + other.read, write + other.write,
    )
}

/** 只保留分组和统计需要的元数据，不保存原始用量字符串。 */
internal data class UsageSample(
    val day: LocalDate, val hour: Int, val session: String, val counts: TokenCounts,
    val modelId: String?, val name: String?, val provider: String?, val measured: Boolean,
)

/** 趋势图的一列，日视图按小时，其余视图使用闭区间日期标签。 */
internal data class UsageBin(val first: LocalDate, val last: LocalDate, val hour: Int?, val counts: TokenCounts)

/** 所有卡片和模型分组使用同一个时间切片。 */
internal class UsageReport(
    val first: LocalDate, val last: LocalDate, val samples: List<UsageSample>,
    val bins: List<UsageBin>, val skipped: Int,
) {
    val counts = bins.fold(TokenCounts()) { sum, bin -> sum + bin.counts }
    val sessions = samples.mapTo(hashSetOf()) { it.session }.size
    val days = samples.mapTo(hashSetOf()) { it.day }.size
}

/** 用量快照只在打开时解析一次；翻页不再访问数据库或解析原始消息。 */
internal class UsageHistory(
    private val samples: List<UsageSample>, private val invalid: List<LocalDate>, val context: Int,
) {
    val earliest = listOfNotNull(samples.minOfOrNull { it.day }, invalid.minOrNull()).minOrNull()
    private val latest = listOfNotNull(samples.maxOfOrNull { it.day }, invalid.maxOrNull()).maxOrNull()

    /** 以本地日期筛选；空日期也保留零值，历史总览最多展示24列。 */
    fun report(period: UsagePeriod, date: LocalDate): UsageReport {
        val all = period == UsagePeriod.ALL
        val first = if (all) earliest ?: date else period.start(date)
        val last = if (all) latest ?: date else period.shift(first, 1).minusDays(1)
        val rows = if (all) samples else samples.filter { it.day in first..last }
        val skipped = invalid.count { it in first..last }
        if (all && rows.isEmpty()) return UsageReport(first, last, rows, emptyList(), skipped)
        val span = last.toEpochDay() - first.toEpochDay() + 1
        val step = if (all) (span + 23) / 24 else 1L
        val hourly = period == UsagePeriod.DAY
        val size = if (hourly) 24 else ((span + step - 1) / step).toInt()
        val sums = Array(size) { TokenCounts() }
        for (row in rows) {
            val index = if (hourly) row.hour else ((row.day.toEpochDay() - first.toEpochDay()) / step).toInt()
            sums[index] = sums[index] + row.counts
        }
        val bins = sums.mapIndexed { index, sum ->
            val start = if (hourly) first else first.plusDays(index * step)
            UsageBin(start, minOf(start.plusDays(step - 1), last), index.takeIf { hourly }, sum)
        }
        return UsageReport(first, last, rows, bins, skipped)
    }
}

/** 兼容历史缓存字段，损坏的记录单独计数，不伪造零消耗或推测费用。 */
internal fun usageHistory(records: List<UsageRecord>, zone: ZoneId = ZoneId.systemDefault()): UsageHistory {
    val samples = ArrayList<UsageSample>(records.size)
    val invalid = mutableListOf<LocalDate>()
    var context = 0
    for (row in records) {
        val time = Instant.ofEpochMilli(row.createdAt).atZone(zone)
        val day = time.toLocalDate()
        val json = runCatching { JSONObject(row.tokenUsage) }.getOrNull()
        val counts = json?.let(::parseCounts)
        if (counts == null) {
            invalid.add(day)
            continue
        }
        val latest = json.optInt("latestContextTokens", 0)
        if (latest > 0) context = latest
        samples += UsageSample(day, time.hour, row.sessionId, counts,
            row.modelId, row.modelDisplayName, row.providerType, row.hasSnapshot)
    }
    return UsageHistory(samples, invalid, context)
}

private fun parseCounts(json: JSONObject): TokenCounts? {
    fun value(key: String, legacy: String = key): Long? = when {
        !json.isNull(key) -> json.optLong(key, -1)
        !json.isNull(legacy) -> json.optLong(legacy, -1)
        else -> null
    }
    val fresh = value("inputTokens")
    val output = value("outputTokens")
    val read = value("cacheReadTokens", "cacheReadInputTokens")
    val write = value("cacheCreationTokens", "cacheCreationInputTokens")
    val fields = listOfNotNull(fresh, output, read, write)
    if (fields.isEmpty() || fields.any { it < 0 }) return null
    return TokenCounts(fresh ?: 0, output ?: 0, read ?: 0, write ?: 0)
}

/** 以助手回复数和工具调用数的较大值近似整段会话的循环次数。 */
internal suspend fun estimateLoops(dao: com.openminis.app.data.db.ChatDao, session: String): Int {
    val pageSize = 32
    var offset = 0
    var calls = 0
    do {
        val page = dao.nmToolParts(session, pageSize, offset)
        for (parts in page) {
            val items = runCatching { org.json.JSONArray(parts) }.getOrNull() ?: continue
            calls += (0 until items.length()).count { items.optJSONObject(it)?.optString("type") == "toolUse" }
        }
        offset += page.size
    } while (page.size == pageSize)
    return maxOf(calls, dao.nmAssistantCount(session))
}
