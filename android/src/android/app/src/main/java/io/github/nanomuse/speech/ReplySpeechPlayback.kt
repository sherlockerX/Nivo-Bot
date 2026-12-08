package io.github.nanomuse.speech

import com.openminis.app.speech.SpeechSentenceSplitter

/** 接收当前回复在主线程发出的朗读进度和终止事件。 */
interface ReplySpeechObserver {
    /** 保存清洗后全文内的UTF-16续播偏移。 */
    fun onPosition(offset: Int)

    /** 最后一段音频播放结束。 */
    fun onCompleted()

    /** 播放已打断。最后报告的偏移可用于重新开始。 */
    fun onInterrupted()
}

/** 保留片段在清洗后全文内的起点。 */
internal data class ReplySpeechSegment(val text: String, val startOffset: Int) {
    val endOffset: Int get() = startOffset + text.length
}

private const val MAX_SEGMENT_LENGTH = 180
private const val MIN_PREFERRED_BREAK_LENGTH = MAX_SEGMENT_LENGTH / 2

/** 复用现有断句规则，把缺少标点的长段也限制在较短的续播单位内。 */
internal fun replySpeechSegments(text: String, startOffset: Int): List<ReplySpeechSegment> {
    val resumeOffset = text.safeSpeechOffset(startOffset)
    val buffer = StringBuilder(text)
    val sentences = SpeechSentenceSplitter.extractCompleteSentences(buffer, streaming = false) + buffer.toString().trim()
    var searchOffset = 0
    return buildList {
        for (sentence in sentences) {
            if (sentence.isEmpty()) continue
            val sentenceStart = text.indexOf(sentence, searchOffset)
            if (sentenceStart < 0) continue
            searchOffset = sentenceStart + sentence.length
            addSpeechSegments(sentence, sentenceStart, resumeOffset)
        }
    }
}

private fun MutableList<ReplySpeechSegment>.addSpeechSegments(
    sentence: String,
    sentenceStart: Int,
    resumeOffset: Int,
) {
    var start = 0
    while (start < sentence.length) {
        val end = speechSegmentEnd(sentence, start)
        val resumeStart = maxOf(start, resumeOffset - sentenceStart)
        if (resumeStart < end) {
            val remaining = sentence.substring(resumeStart, end)
            val spoken = remaining.trim()
            if (spoken.isNotEmpty()) {
                add(ReplySpeechSegment(spoken, sentenceStart + resumeStart + remaining.indexOf(spoken)))
            }
        }
        start = end
    }
}

private fun speechSegmentEnd(sentence: String, start: Int): Int {
    if (sentence.length - start <= MAX_SEGMENT_LENGTH) return sentence.length
    val limit = sentence.safeSpeechOffset(start + MAX_SEGMENT_LENGTH)
    val naturalBreak = (limit - 1 downTo start + MIN_PREFERRED_BREAK_LENGTH).firstOrNull { index ->
        sentence[index].isWhitespace() || sentence[index] in "，、；;：:"
    }
    return naturalBreak?.plus(1) ?: limit
}

/** 把落在代理对中间的偏移移回该字符起点。 */
internal fun String.safeSpeechOffset(offset: Int): Int {
    val bounded = offset.coerceIn(0, length)
    return if (bounded in 1 until length && this[bounded].isLowSurrogate() && this[bounded - 1].isHighSurrogate()) {
        bounded - 1
    } else {
        bounded
    }
}
