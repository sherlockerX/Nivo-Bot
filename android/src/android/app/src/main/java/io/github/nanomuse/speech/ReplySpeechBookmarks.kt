package io.github.nanomuse.speech

import java.nio.ByteBuffer
import java.security.MessageDigest

/** 单条回复的朗读偏移与完成状态。 */
data class ReplySpeechBookmark(val offset: Int, val completed: Boolean)

/** 仅保存SHA-256摘要，隔离不同账户、会话、回复和朗读文本的进度。 */
@JvmInline
value class ReplySpeechKey private constructor(val value: String) {
    companion object {
        private const val HEX_DIGITS = "0123456789abcdef"

        /** 用固定长度前缀区分各标识，再将清洗后的全文摘要绑定到该回复。 */
        fun create(ownerKey: String, sessionId: String, messageId: String, text: String): ReplySpeechKey {
            val digest = MessageDigest.getInstance("SHA-256")
            val textDigest = digest.digest(text.toByteArray(Charsets.UTF_8))
            val lengthPrefix = ByteBuffer.allocate(Int.SIZE_BYTES)
            for (field in listOf(ownerKey, sessionId, messageId)) {
                val bytes = field.toByteArray(Charsets.UTF_8)
                digest.update(lengthPrefix.putInt(0, bytes.size).array())
                digest.update(bytes)
            }
            digest.update(textDigest)
            val keyBytes = digest.digest()
            return ReplySpeechKey(buildString(keyBytes.size * 2) {
                for (digestByte in keyBytes) {
                    val unsignedByte = digestByte.toInt() and 0xff
                    append(HEX_DIGITS[unsignedByte ushr 4])
                    append(HEX_DIGITS[unsignedByte and 0x0f])
                }
            })
        }
    }
}

/** 注入朗读进度存储，播放会话负责校验偏移是否适用于当前全文。 */
interface ReplySpeechBookmarkStorage {
    /** 进度不存在或读取失败时返回空值。 */
    fun read(key: ReplySpeechKey): ReplySpeechBookmark?

    /** 用最近的偏移和完成状态替换该回复的旧进度。 */
    fun write(key: ReplySpeechKey, bookmark: ReplySpeechBookmark)

    /** 删除该回复的进度。 */
    fun remove(key: ReplySpeechKey)
}
