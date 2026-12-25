package io.github.nanomuse.usage

import com.openminis.app.data.db.UsageRecord
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** 验证跨时区日界、缓存兼容、汇总和历史翻页。 */
class UsageHistoryTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val date = LocalDate.of(2026, 11, 1)
    private fun row(instant: String, json: String, session: String = "a") =
        UsageRecord("model", null, null, true, json, Instant.parse(instant).toEpochMilli(), session)

    @Test fun should_addBothRepeatedHoursOnce_when_clocksFallBack() {
        val history = usageHistory(listOf(
            row("2026-11-01T06:59:59Z", """{"inputTokens":100}"""),
            row("2026-11-01T08:00:00Z", """{"inputTokens":10,"cacheReadInputTokens":4,"outputTokens":3}"""),
            row("2026-11-01T09:00:00Z", """{"inputTokens":2,"cacheCreationInputTokens":2,"cacheReadTokens":1,"cacheReadInputTokens":4}""", "b"),
            row("2026-11-02T08:00:00Z", """{"inputTokens":100}"""),
        ), zone)
        val report = history.report(UsagePeriod.DAY, date)
        assertEquals(24, report.bins.size)
        assertEquals(22L, report.bins[1].counts.total)
        assertEquals(19L, report.counts.input)
        assertEquals(5L, report.counts.read)
        assertEquals(2, report.sessions)
        assertEquals(222L, history.report(UsagePeriod.ALL, date).counts.total)
    }

    @Test fun should_useMondayAndLocalMonth_when_periodCrossesYear() {
        val january = LocalDate.of(2027, 1, 1)
        val history = usageHistory(listOf(
            row("2026-12-28T07:59:59Z", """{"inputTokens":4}"""),
            row("2026-12-28T08:00:00Z", """{"inputTokens":5}"""),
            row("2027-01-01T08:00:00Z", """{"outputTokens":7}"""),
            row("2027-01-04T08:00:00Z", """{"outputTokens":9}"""),
        ), zone)
        val week = history.report(UsagePeriod.WEEK, january)
        assertEquals(7, week.bins.size)
        assertEquals(12L, week.counts.total)
        assertEquals(2, week.days)
        assertEquals(16L, history.report(UsagePeriod.MONTH, january).counts.total)
        assertEquals(29, history.report(UsagePeriod.MONTH, LocalDate.of(2024, 2, 1)).bins.size)
    }

    @Test fun should_boundChartAndKeepValidRows_when_oldHistoryHasMalformedJson() {
        val history = usageHistory(listOf(
            row("2000-03-01T13:00:00Z", """{"outputTokens":4}"""),
            row("2026-10-31T12:00:00Z", "bad"),
            row("2026-11-01T12:00:00Z", """{"cacheCreationTokens":7,"latestContextTokens":45}"""),
        ), zone)
        val report = history.report(UsagePeriod.ALL, date)
        assertTrue(report.bins.size <= 24)
        assertEquals(11L, report.bins.sumOf { it.counts.total })
        assertEquals(1, report.skipped)
        assertEquals(45, history.context)
        assertEquals(0, history.report(UsagePeriod.DAY, date).skipped)
        assertTrue(usageHistory(emptyList(), zone).report(UsagePeriod.ALL, date).bins.isEmpty())
    }
}
