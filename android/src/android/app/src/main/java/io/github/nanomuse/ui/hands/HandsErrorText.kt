package io.github.nanomuse.ui.hands

import java.util.Locale

/** 界面只显示可理解的故障类别，内部诊断句不直接成为正文。 */
internal enum class HandsErrorKind {
    APP_WITH_USER, SHIZUKU, SERVICE_START, SCREEN_OFF, THERMAL, THERMAL_UNAVAILABLE, APP_AUTHORIZATION,
    UNSUPPORTED, USER_ACTION, FOCUS_LOCKED, GENERIC,
}

/** 将受控故障代码映射为资源类别，并屏蔽状态已过期的成功答案。 */
internal object HandsErrorText {
    private val CODE = Regex("\\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\\b")
    private val KINDS = mapOf(
        "APP_WITH_USER" to HandsErrorKind.APP_WITH_USER,
        "SHIZUKU_REQUIRED" to HandsErrorKind.SHIZUKU,
        "SHIZUKU_UNAVAILABLE" to HandsErrorKind.SHIZUKU,
        "SERVICE_BIND_TIMEOUT" to HandsErrorKind.SERVICE_START,
        "SERVICE_BIND_FAILED" to HandsErrorKind.SERVICE_START,
        "INPUT_BLOCKED_SCREEN_OFF" to HandsErrorKind.SCREEN_OFF,
        "THERMAL_PAUSED" to HandsErrorKind.THERMAL,
        "THERMAL_STATUS_UNAVAILABLE" to HandsErrorKind.THERMAL_UNAVAILABLE,
        "APP_NOT_AUTHORIZED" to HandsErrorKind.APP_AUTHORIZATION,
        "APP_AUTHORIZATION_REQUIRED" to HandsErrorKind.APP_AUTHORIZATION,
        "ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY" to HandsErrorKind.UNSUPPORTED,
        "UNSUPPORTED_APP" to HandsErrorKind.UNSUPPORTED,
        "INPUT_UNSUPPORTED" to HandsErrorKind.UNSUPPORTED,
        "INDEPENDENT_FOCUS_UNAVAILABLE" to HandsErrorKind.UNSUPPORTED,
        "IME_ISOLATION_UNAVAILABLE" to HandsErrorKind.UNSUPPORTED,
        "DESTROY_CONTENT_UNAVAILABLE" to HandsErrorKind.UNSUPPORTED,
        "USER_ACTION_REQUIRED" to HandsErrorKind.USER_ACTION,
        "FOCUS_LOCKED" to HandsErrorKind.FOCUS_LOCKED,
    )

    /** 未识别的故障统一落入通用提示，避免展示任意底层英文异常。 */
    fun kind(message: String): HandsErrorKind = KINDS[code(message)] ?: HandsErrorKind.GENERIC

    /** 详情仅保留短故障码，不包含原始参数、路径或异常堆栈。 */
    fun code(message: String): String? = KINDS.keys.firstOrNull { it.equals(message.trim(), ignoreCase = true) }
        ?: CODE.findAll(message.take(2_048).uppercase(Locale.ROOT))
            .map { it.value }.firstOrNull { it.length <= 64 }

    /** 已停止、暂停或被替代的运行不能继续展示旧Done结果。 */
    fun completedAnswer(status: String?, answer: String?): String? =
        answer?.takeIf { status == "done" && it.isNotBlank() }
}
