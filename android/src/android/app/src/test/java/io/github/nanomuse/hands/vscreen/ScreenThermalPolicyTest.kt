package io.github.nanomuse.hands.vscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 热压力策略只依赖系统等级，覆盖降载、暂停、未知及实时刷新。 */
class ScreenThermalPolicyTest {
    /** 无限制等级维持原预览和采图频率。 */
    @Test
    fun should_useNormalRates_when_statusIsNone() = assertNormal(0)

    /** 轻度限制不改变现有自动操作节奏。 */
    @Test
    fun should_useNormalRates_when_statusIsLight() = assertNormal(1)

    /** 中度限制仍属于正常策略。 */
    @Test
    fun should_useNormalRates_when_statusIsModerate() = assertNormal(2)

    /** 严重限制降低图像负载，不能误返回硬暂停错误。 */
    @Test
    fun should_reduceRatesWithoutPausing_when_statusIsSevere() {
        val decision = ScreenThermalPolicy.evaluate(3)
        assertEquals(3, decision.status)
        assertEquals(ScreenThermalMode.REDUCED, decision.mode)
        assertEquals(1_000L, decision.previewIntervalMs)
        assertEquals(1_000L, decision.captureIntervalMs)
        assertNull(decision.failureCode)
    }

    /** 临界等级保持硬暂停保护。 */
    @Test
    fun should_pause_when_statusIsCritical() = assertPaused(4)

    /** 系统进入紧急状态时仍保持硬暂停保护。 */
    @Test
    fun should_pause_when_statusIsEmergency() = assertPaused(5)

    /** 系统请求关机的热状态必须暂停。 */
    @Test
    fun should_pause_when_statusIsShutdown() = assertPaused(6)

    /** 缺少读数不能被编造成正常或过热。 */
    @Test
    fun should_reportUnavailable_when_statusIsMissing() {
        assertUnavailable(ScreenThermalPolicy.evaluate(null), null)
    }

    /** 未知整数保持原值供诊断，并与过热原因区分。 */
    @Test
    fun should_reportUnavailable_when_statusIsOutsideDocumentedRange() {
        listOf(Int.MIN_VALUE, -1, 7, Int.MAX_VALUE).forEach { status ->
            assertUnavailable(ScreenThermalPolicy.evaluate(status), status)
        }
    }

    /** 未首次读取之前只公开未知状态，不隐含触发任何控制动作。 */
    @Test
    fun should_startUnavailable_when_monitorHasNotRefreshed() {
        var reads = 0
        val monitor = ScreenThermalMonitor({ reads++; 0 })
        assertUnavailable(monitor.current, null)
        assertEquals(0, reads)
    }

    /** 每次刷新都读取来源，严重、临界和恢复状态不会被旧缓存替代。 */
    @Test
    fun should_refreshFromSource_when_statusChangesAndRecovers() {
        val source = ArrayDeque(listOf(3, 4, 2, 0))
        val observed = mutableListOf<ScreenThermalDecision>()
        val monitor = ScreenThermalMonitor({ source.removeFirst() }) { decision, _ -> observed += decision }
        assertEquals(ScreenThermalMode.REDUCED, monitor.refresh().mode)
        assertEquals(ScreenThermalMode.PAUSED, monitor.refresh().mode)
        assertEquals(ScreenThermalMode.NORMAL, monitor.refresh().mode)
        assertEquals(0, monitor.refresh().status)
        assertEquals(monitor.current, observed.last())
        assertTrue(source.isEmpty())
    }

    /** 读取异常以独立未知原因上报，诊断内容只能含异常类型。 */
    @Test
    fun should_reportUnknownWithClassOnly_when_sourceThrows() {
        val observed = mutableListOf<Pair<ScreenThermalDecision, String?>>()
        val monitor = ScreenThermalMonitor({ throw IllegalStateException("private diagnostic content") }) {
                decision, exceptionClass -> observed += decision to exceptionClass
        }
        val decision = monitor.refresh()
        assertUnavailable(decision, null)
        assertEquals(listOf(decision to "IllegalStateException"), observed)
        assertTrue(observed.none { it.toString().contains("private diagnostic content") })
    }

    /** 相同等级的重复采样仍读来源，但不重复产生诊断事件。 */
    @Test
    fun should_emitOnlyChanges_when_statusIsRepeated() {
        val source = ArrayDeque(listOf(0, 0, 1, 1, 3, 3))
        val observed = mutableListOf<Int?>()
        val monitor = ScreenThermalMonitor({ source.removeFirst() }) { decision, _ -> observed += decision.status }
        repeat(6) { monitor.refresh() }
        assertEquals(listOf(0, 1, 3), observed)
        assertTrue(source.isEmpty())
    }

    /** 同类异常去重，异常类别变化仍可诊断。 */
    @Test
    fun should_emitExceptionClassChanges_when_statusRemainsUnavailable() {
        val source = ArrayDeque<Exception>(listOf(
            IllegalStateException("first"), IllegalStateException("second"), SecurityException("third"),
        ))
        val observed = mutableListOf<String?>()
        val monitor = ScreenThermalMonitor({ throw source.removeFirst() }) { _, exceptionClass ->
            observed += exceptionClass
        }
        repeat(3) { monitor.refresh() }
        assertEquals(listOf("IllegalStateException", "SecurityException"), observed)
    }

    /** 恢复后的成功读数清除异常类型，并可重新进入正常或降载模式。 */
    @Test
    fun should_clearPriorException_when_samplingRecovers() {
        var shouldFail = true
        val observed = mutableListOf<Pair<ScreenThermalMode, String?>>()
        val monitor = ScreenThermalMonitor({
            if (shouldFail) throw SecurityException("restricted")
            3
        }) { decision, exceptionClass -> observed += decision.mode to exceptionClass }
        assertUnavailable(monitor.refresh(), null)
        shouldFail = false
        assertEquals(ScreenThermalMode.REDUCED, monitor.refresh().mode)
        monitor.refresh()
        assertEquals(listOf(
            ScreenThermalMode.UNAVAILABLE to "SecurityException",
            ScreenThermalMode.REDUCED to null,
        ), observed)
    }

    private fun assertNormal(status: Int) {
        val decision = ScreenThermalPolicy.evaluate(status)
        assertEquals(status, decision.status)
        assertEquals(ScreenThermalMode.NORMAL, decision.mode)
        assertEquals(250L, decision.previewIntervalMs)
        assertEquals(400L, decision.captureIntervalMs)
        assertNull(decision.failureCode)
    }

    private fun assertPaused(status: Int) {
        val decision = ScreenThermalPolicy.evaluate(status)
        assertEquals(status, decision.status)
        assertEquals(ScreenThermalMode.PAUSED, decision.mode)
        assertEquals(1_000L, decision.previewIntervalMs)
        assertEquals(1_000L, decision.captureIntervalMs)
        assertEquals("THERMAL_PAUSED", decision.failureCode)
    }

    private fun assertUnavailable(decision: ScreenThermalDecision, status: Int?) {
        assertEquals(status, decision.status)
        assertEquals(ScreenThermalMode.UNAVAILABLE, decision.mode)
        assertEquals(1_000L, decision.previewIntervalMs)
        assertEquals(1_000L, decision.captureIntervalMs)
        assertEquals("THERMAL_STATUS_UNAVAILABLE", decision.failureCode)
    }
}
