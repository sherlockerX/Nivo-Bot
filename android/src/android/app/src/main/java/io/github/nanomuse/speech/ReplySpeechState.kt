package io.github.nanomuse.speech

import com.openminis.app.speech.SpeechSentenceSplitter
import com.openminis.app.speech.VoiceTextSanitizer

/** 回复从首次朗读到暂停和完成的状态。 */
enum class ReplySpeechStatus { IDLE, PLAYING, PAUSED, COMPLETED }

/** 准备稳定的朗读全文，语音进度统一使用该全文的UTF-16偏移。 */
object ReplySpeechContent {
    private const val CODE_FENCE = "```"

    /** 清除代码围栏和Markdown语法，保留可朗读内容与本地化链接用语。 */
    fun prepare(text: String, phrases: VoiceTextSanitizer.LinkPhrases): String =
        VoiceTextSanitizer.sanitize(withoutUnfinishedFence(text), phrases)

    private fun withoutUnfinishedFence(text: String): String {
        if (CODE_FENCE !in text) return text
        val pending = StringBuilder(text)
        SpeechSentenceSplitter.extractCompleteSentences(pending, streaming = true)
        val unfinishedFence = pending.indexOf(CODE_FENCE)
        if (unfinishedFence < 0) return text
        // 分句器留下未闭合围栏的尾部。保留原始前缀，以便清洗器识别完整链接。
        val consumed = text.length - pending.length
        return text.substring(0, consumed + unfinishedFence)
    }
}

/** 管理单条回复的进度，控制器需在同一线程处理用户操作及语音回调。 */
class ReplySpeechSession(
    private val text: String,
    bookmark: ReplySpeechBookmark? = null,
) {
    /** 一次播放的唯一令牌，记录提交给语音引擎的起始偏移。 */
    class Playback internal constructor(val offset: Int)

    private var activePlayback: Playback? = null

    var status = ReplySpeechStatus.IDLE
        private set
    var offset = 0
        private set

    /** 当前可保存的进度快照。 */
    val bookmark: ReplySpeechBookmark
        get() = ReplySpeechBookmark(offset, completed = status == ReplySpeechStatus.COMPLETED)

    init {
        if (bookmark != null && text.isNotBlank()) {
            when {
                bookmark.completed && bookmark.offset == text.length -> {
                    offset = text.length
                    status = ReplySpeechStatus.COMPLETED
                }
                !bookmark.completed && bookmark.offset in text.indices -> {
                    offset = utf16Boundary(bookmark.offset)
                    status = ReplySpeechStatus.PAUSED
                }
            }
        }
    }

    /** 首次开始或从存档位置继续，显式重播时从头开始并替换播放令牌。 */
    fun start(restart: Boolean = false): Playback? {
        if (text.isBlank()) return null
        if (!restart && (status == ReplySpeechStatus.PLAYING || status == ReplySpeechStatus.COMPLETED)) return null
        if (restart) offset = 0
        return Playback(offset).also { playback ->
            activePlayback = playback
            status = ReplySpeechStatus.PLAYING
        }
    }

    /** 推进到刚开始朗读的词或片段；只有完成回调才能把进度推进至全文末尾。 */
    fun recordProgress(playback: Playback, offset: Int): Boolean {
        if (activePlayback !== playback || offset !in text.indices) return false
        val boundary = utf16Boundary(offset)
        if (boundary <= this.offset) return false
        this.offset = boundary
        return true
    }

    /** 用户可直接暂停，语音回调暂停时需传入原播放令牌。 */
    fun pause(playback: Playback? = activePlayback): Boolean {
        if (playback == null || activePlayback !== playback) return false
        activePlayback = null
        status = ReplySpeechStatus.PAUSED
        return true
    }

    /** 仅当前播放确认读完时，保存已完成状态及全文末尾偏移。 */
    fun complete(playback: Playback): Boolean {
        if (activePlayback !== playback) return false
        activePlayback = null
        offset = text.length
        status = ReplySpeechStatus.COMPLETED
        return true
    }

    private fun utf16Boundary(offset: Int): Int =
        if (offset > 0 && text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate()) {
            offset - 1
        } else {
            offset
        }
}
