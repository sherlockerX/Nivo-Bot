package io.github.nanomuse.hands.vscreen.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用可前进的单调时钟复现校验延迟，不以真实sleep掩盖按压时长变化。 */
class ScreenGestureSequenceTest {
    /** 校验和反射预热完成后才定义按下时刻。 */
    @Test
    fun should_startClockAfterValidation_when_preflightIsSlow() {
        val rig = Rig().apply { validationMs = 80 }
        rig.perform(60, false)
        val down = rig.sent.first()
        assertEquals(down.at, down.event.downTime)
    }

    /** 点击等待期间没有MOVE，不能额外累加多轮系统查询。 */
    @Test
    fun should_validateOnlyActualEvents_when_tapping() {
        val rig = Rig().apply { validationMs = 10 }
        rig.perform(60, false)
        assertEquals(2, rig.validations)
        assertTrue(rig.leaseChecks >= 2)
        assertTrue(rig.sent.last().at - rig.sent.first().at <= 70)
    }

    /** 注入耗时应消耗既定时长，而不是推迟其后的每个sleep。 */
    @Test
    fun should_useFixedDeadline_when_injectionCostsTime() {
        val rig = Rig().apply { injectionMs = 12 }
        rig.perform(160, true)
        assertTrue(rig.sent.last().at - rig.sent.first().at <= 176)
    }

    /** 等待期间撤销立即取消，不能补发UP。 */
    @Test
    fun should_cancelWithoutUp_when_leaseChangesDuringWait() {
        val rig = Rig().apply { onLease = { if (clock >= 32) error("USER_STOPPED") } }
        assertEquals("USER_STOPPED", rig.failure(160, false)?.message)
        assertEquals(listOf(ScreenGestureSequence.Action.DOWN, ScreenGestureSequence.Action.CANCEL), rig.actions())
    }

    /** UP前校验过慢则取消，不把超时按压宣布为成功点击。 */
    @Test
    fun should_cancelWhenTooLate_when_finalValidationStalls() {
        val rig = Rig().apply { onValidate = { if (validations > 1) clock += 150 } }
        assertEquals("ACTION_STATUS_UNKNOWN", rig.failure(60, false)?.message)
        assertEquals(ScreenGestureSequence.Action.CANCEL, rig.actions().last())
        assertFalse(ScreenGestureSequence.Action.UP in rig.actions())
    }

    /** 长时间校验后只发送当前进度，不补发已过期的中间坐标。 */
    @Test
    fun should_skipExpiredMoves_when_validationTakesMultipleFrames() {
        val rig = Rig().apply { validationMs = 50 }
        rig.perform(160, true)
        val moves = rig.sent.filter { it.event.action == ScreenGestureSequence.Action.MOVE }
        assertTrue(moves.size <= 4)
        assertTrue(moves.first().event.progress >= 0.3f)
        assertEquals(1f, rig.sent.last().event.progress, 0f)
    }

    /** 前置失败不能向从未按下的目标补发取消。 */
    @Test
    fun should_sendNothing_when_initialValidationFails() {
        val rig = Rig().apply { onValidate = { error("APP_WITH_USER") } }
        assertEquals("APP_WITH_USER", rig.failure(60, false)?.message)
        assertTrue(rig.sent.isEmpty())
    }

    /** DOWN注入结果不确定时仍应尽力取消同一触摸流。 */
    @Test
    fun should_cancel_when_downInjectionThrows() {
        val rig = Rig().apply {
            onSend = { if (it.action == ScreenGestureSequence.Action.DOWN) error("INPUT_NOT_DELIVERED") }
        }
        assertEquals("INPUT_NOT_DELIVERED", rig.failure(60, false)?.message)
        assertEquals(listOf(ScreenGestureSequence.Action.DOWN, ScreenGestureSequence.Action.CANCEL), rig.actions())
    }

    /** 显式长按保留请求时长，浮点进度最终到达终点。 */
    @Test
    fun should_keepRequestedHold_when_longPressIsIntentional() {
        val rig = Rig()
        rig.perform(600, false)
        assertEquals(600L, rig.sent.last().at - rig.sent.first().at)
        assertEquals(1f, rig.sent.last().event.progress, 0f)
    }

    /** 时钟异常也必须退出，不能停留在永久等待或发送UP。 */
    @Test
    fun should_cancel_when_monotonicClockMovesBackwards() {
        val rig = Rig().apply { onSleep = { clock = -1 } }
        assertEquals("ACTION_STATUS_UNKNOWN", rig.failure(60, false)?.message)
        assertEquals(ScreenGestureSequence.Action.CANCEL, rig.actions().last())
    }

    /** 滑动的最后一个MOVE和UP都必须落在终点。 */
    @Test
    fun should_reachFinalCoordinates_when_swipingNormally() {
        val rig = Rig()
        rig.perform(100, true)
        assertEquals(1f, rig.sent.last { it.event.action == ScreenGestureSequence.Action.MOVE }.event.progress, 0f)
        assertEquals(1f, rig.sent.last().event.progress, 0f)
        assertEquals(ScreenGestureSequence.Action.UP, rig.actions().last())
    }

    /** 每个真实事件都要进行完整校验，取消事件只负责释放既有触摸。 */
    @Test
    fun should_validateEveryRealEvent_when_swiping() {
        val rig = Rig()
        rig.perform(80, true)
        assertEquals(rig.sent.size, rig.validations)
    }

    /** 等待器返回但时钟始终冻结时必须有界失败，不能无限循环。 */
    @Test
    fun should_cancelAfterBoundedWaits_when_clockDoesNotAdvance() {
        val rig = Rig().apply { onSleep = { clock = 0 } }
        assertEquals("ACTION_STATUS_UNKNOWN", rig.failure(60, false)?.message)
        assertEquals(3, rig.sleeps)
        assertEquals(listOf(ScreenGestureSequence.Action.DOWN, ScreenGestureSequence.Action.CANCEL), rig.actions())
    }

    /** 等待被中断后恢复中断标志，仍尽力取消而不完成点击。 */
    @Test
    fun should_restoreInterruptAndCancel_when_waitIsInterrupted() {
        val rig = Rig().apply { onSleep = { throw InterruptedException("test interrupted wait") } }
        try {
            assertTrue(rig.failure(60, false) is InterruptedException)
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(listOf(ScreenGestureSequence.Action.DOWN, ScreenGestureSequence.Action.CANCEL), rig.actions())
        } finally {
            Thread.interrupted()
        }
    }

    private data class Sent(val event: ScreenGestureSequence.Event, val at: Long)

    /** 记录实际事件时刻，并可在校验或注入边界推动时间。 */
    private class Rig {
        var clock = 0L
        var validationMs = 0L
        var injectionMs = 0L
        var validations = 0
        var leaseChecks = 0
        var sleeps = 0
        var onValidate: () -> Unit = {}
        var onLease: () -> Unit = {}
        var onSleep: () -> Unit = {}
        var onSend: (ScreenGestureSequence.Event) -> Unit = {}
        val sent = mutableListOf<Sent>()
        private val sequence = ScreenGestureSequence(
            nowMs = { clock },
            sleepMs = { sleeps++; clock += it; onSleep() },
            validateEvent = { validations++; clock += validationMs; onValidate() },
            checkLease = { leaseChecks++; onLease() },
            sendEvent = { sent += Sent(it, clock); clock += injectionMs; onSend(it) },
        )
        fun perform(durationMs: Long, isMoving: Boolean) = sequence.perform(durationMs, isMoving)
        fun failure(durationMs: Long, isMoving: Boolean) = runCatching { perform(durationMs, isMoving) }.exceptionOrNull()
        fun actions() = sent.map { it.event.action }
    }
}
