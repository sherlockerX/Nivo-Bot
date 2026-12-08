package io.github.nanomuse.hands.vscreen.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证动作领取发生在执行之前，所有重复请求均不会再次注入。 */
class ScreenActionLedgerTest {
    /** 未决操作也必须保留身份，防止并发重试。 */
    @Test fun should_notExecuteAgain_when_firstAttemptIsStillInFlight() {
        val first = ScreenActionLedger().begin("action-a", "tap:10:20")
        assertTrue(first.shouldExecute)
        val duplicate = first.ledger.begin("action-a", "tap:10:20")
        assertFalse(duplicate.shouldExecute)
        assertEquals(ScreenActionOutcome.IN_FLIGHT, duplicate.receipt.outcome)
    }

    /** 超时只证明结果未知，不能据此重发输入。 */
    @Test fun should_notReplay_when_dispatchResultIsUncertain() {
        val first = ScreenActionLedger().begin("action-a", "tap:10:20")
        val uncertain = first.ledger.complete("action-a", ScreenActionOutcome.UNCERTAIN, "timeout")
        val retry = uncertain.begin("action-a", "tap:10:20")
        assertFalse(retry.shouldExecute)
        assertEquals(ScreenActionOutcome.UNCERTAIN, retry.receipt.outcome)
    }

    /** 成功请求只返回保存结果而不重发。 */
    @Test fun should_returnCachedResult_when_completedActionIsRetried() {
        val first = ScreenActionLedger().begin("action-a", "tap:10:20")
        val complete = first.ledger.complete("action-a", ScreenActionOutcome.SUCCEEDED, "ok")
        val retry = complete.begin("action-a", "tap:10:20")
        assertFalse(retry.shouldExecute)
        assertEquals("ok", retry.receipt.result)
    }

    /** 同一幂等键不能被改为另一动作。 */
    @Test fun should_markConflict_when_sameIdentityHasDifferentPayload() {
        val first = ScreenActionLedger().begin("action-a", "tap:10:20")
        val conflict = first.ledger.begin("action-a", "tap:30:40")
        assertFalse(conflict.shouldExecute)
        assertTrue(conflict.hasConflict)
    }

    /** 迟到成功不能覆盖已经返回的不确定结果。 */
    @Test fun should_preserveFirstTerminalResult_when_completionArrivesLate() {
        val first = ScreenActionLedger().begin("action-a", "tap:10:20")
        val uncertain = first.ledger.complete("action-a", ScreenActionOutcome.UNCERTAIN, "timeout")
        assertEquals(uncertain, uncertain.complete("action-a", ScreenActionOutcome.SUCCEEDED, "late"))
    }
}
