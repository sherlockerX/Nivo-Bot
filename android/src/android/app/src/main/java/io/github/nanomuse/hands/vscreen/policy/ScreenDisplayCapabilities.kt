package io.github.nanomuse.hands.vscreen.policy

/** 依据实际存在且互不混淆的平台标志决定能否创建、继续使用隔离副屏。 */
internal object ScreenDisplayCapabilities {
    private const val MIN_PROBE_SDK = 30
    private const val FOCUS_UNAVAILABLE = "INDEPENDENT_FOCUS_UNAVAILABLE"
    private val creationRequirements = listOf(
        "VIRTUAL_DISPLAY_FLAG_PUBLIC" to FOCUS_UNAVAILABLE,
        "VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY" to FOCUS_UNAVAILABLE,
        "VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH" to "INPUT_UNSUPPORTED",
        "VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL" to "DESTROY_CONTENT_UNAVAILABLE",
        "VIRTUAL_DISPLAY_FLAG_TRUSTED" to FOCUS_UNAVAILABLE,
        "VIRTUAL_DISPLAY_FLAG_OWN_FOCUS" to FOCUS_UNAVAILABLE,
        "VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED" to FOCUS_UNAVAILABLE,
    )
    private val focusRequirements = listOf(
        "FLAG_TRUSTED" to FOCUS_UNAVAILABLE,
        "FLAG_OWN_FOCUS" to FOCUS_UNAVAILABLE,
        "FLAG_STEAL_TOP_FOCUS_DISABLED" to FOCUS_UNAVAILABLE,
    )

    /** 失败时始终返回零掩码，防止调用方误用不完整的创建参数。 */
    data class FlagsResult(val flags: Int, val failureCode: String? = null)

    /** API30提供按显示器截图的基础接口，后续版本仍必须通过所有能力核验。 */
    fun canProbe(sdk: Int): Boolean = sdk >= MIN_PROBE_SDK

    /** 创建标志缺失、无效或复用同一位时返回对应能力错误。 */
    fun requestedFlags(readFlag: (String) -> Int?): FlagsResult =
        resolve(creationRequirements, readFlag)

    /** 仅使用真实Display标志核验焦点隔离，不以创建请求值推断平台已执行。 */
    fun focusFailure(actualFlags: Int, readFlag: (String) -> Int?): String? {
        val required = resolve(focusRequirements, readFlag)
        if (required.failureCode != null) return required.failureCode
        return if (actualFlags and required.flags == required.flags) null else FOCUS_UNAVAILABLE
    }

    private fun resolve(requirements: List<Pair<String, String>>, readFlag: (String) -> Int?): FlagsResult {
        var flags = 0
        for ((name, errorCode) in requirements) {
            val flag = readFlag(name)
            if (flag == null || flag <= 0 || flag and (flag - 1) != 0 || flags and flag != 0) {
                return FlagsResult(0, errorCode)
            }
            flags = flags or flag
        }
        return FlagsResult(flags)
    }
}
