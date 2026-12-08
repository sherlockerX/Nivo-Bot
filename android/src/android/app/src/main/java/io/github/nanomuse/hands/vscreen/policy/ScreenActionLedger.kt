package io.github.nanomuse.hands.vscreen.policy

/** 注入结果未知与失败分开，未知结果不允许自动重放。 */
enum class ScreenActionOutcome { IN_FLIGHT, SUCCEEDED, REJECTED, UNCERTAIN }

/** 已领取动作的不可变回执。 */
data class ScreenActionReceipt(
    val actionId: String,
    val payloadFingerprint: String,
    val outcome: ScreenActionOutcome,
    val result: String? = null,
)

/** 领取结果与新账本必须在执行副作用之前一起保存。 */
data class ScreenActionAdmission(
    val ledger: ScreenActionLedger,
    val shouldExecute: Boolean,
    val receipt: ScreenActionReceipt,
    val hasConflict: Boolean = false,
)

/** 单次运行内的幂等记录，不依赖网络或Android生命周期。 */
data class ScreenActionLedger(val entries: Map<String, ScreenActionReceipt> = emptyMap()) {
    /** 为尚未执行的动作领取唯一位置。 */
    fun begin(actionId: String, payloadFingerprint: String): ScreenActionAdmission {
        require(actionId.isNotBlank() && payloadFingerprint.isNotBlank())
        val existing = entries[actionId]
        if (existing != null) {
            return ScreenActionAdmission(this, false, existing, existing.payloadFingerprint != payloadFingerprint)
        }
        val receipt = ScreenActionReceipt(actionId, payloadFingerprint, ScreenActionOutcome.IN_FLIGHT)
        return ScreenActionAdmission(copy(entries = entries + (actionId to receipt)), true, receipt)
    }

    /** 只接收第一次终态结果。 */
    fun complete(actionId: String, outcome: ScreenActionOutcome, result: String? = null): ScreenActionLedger {
        require(outcome != ScreenActionOutcome.IN_FLIGHT)
        val receipt = requireNotNull(entries[actionId])
        if (receipt.outcome != ScreenActionOutcome.IN_FLIGHT) return this
        return copy(entries = entries + (actionId to receipt.copy(outcome = outcome, result = result)))
    }
}
