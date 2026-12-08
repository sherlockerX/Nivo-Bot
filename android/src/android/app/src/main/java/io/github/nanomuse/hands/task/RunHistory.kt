package io.github.nanomuse.hands.task

/** 一轮模型上下文，图片可以在后续压缩时释放。 */
data class RunTurn(val userText: String, val image: ByteArray?, val assistant: String)

/** 最多保留20轮、64000个文字字符和最近两张图片。 */
data class RunHistory(val turns: List<RunTurn> = emptyList()) {
    /** 添加新轮次并实际移除超额内容。 */
    fun append(turn: RunTurn): RunHistory {
        val bounded = turn.copy(userText = turn.userText.take(32_000), assistant = turn.assistant.take(32_000))
        var retained = (turns + bounded).takeLast(20)
        while (retained.sumOf { it.userText.length + it.assistant.length } > 64_000) {
            retained = retained.drop(1)
        }
        val imageStart = retained.size - 2
        return RunHistory(retained.mapIndexed { index, entry ->
            if (index < imageStart) entry.copy(image = null) else entry
        })
    }
}
