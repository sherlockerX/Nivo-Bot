package io.github.nanomuse.hands.vscreen.platform

/** 使用单调时钟固定显示资源的最长寿命，暂停、续租和宿主冻结均不延后期限。 */
internal class ResourceDeadline private constructor(
    private val createdAtElapsed: Long,
    val expiresAtElapsed: Long,
) {
    /** 恰好到期即拒绝；时钟原点倒退同样拒绝，不能把旧资源解释为新会话。 */
    fun isExpired(nowElapsed: Long): Boolean =
        nowElapsed < createdAtElapsed || nowElapsed >= expiresAtElapsed

    companion object {
        private const val MAX_LIFETIME_MS = 30 * 60_000L

        /** 资源创建时仅计算一次，饱和加法避免极端时钟值溢出。 */
        fun start(nowElapsed: Long): ResourceDeadline {
            require(nowElapsed >= 0) { "INVALID_RESOURCE_CLOCK" }
            val expiresAt = nowElapsed + minOf(MAX_LIFETIME_MS, Long.MAX_VALUE - nowElapsed)
            return ResourceDeadline(nowElapsed, expiresAt)
        }
    }
}
