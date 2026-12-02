package io.github.nanomuse.chat

import com.openminis.app.ui.chat.AssistantBlock
import org.json.JSONArray
import org.json.JSONObject

/** 图片未以像素发送或被压缩的实际原因，数量规则与字节预算分别记录。 */
enum class ImageProcessingReason {
    TOOL_HISTORY_LIMIT, REQUEST_BYTES, ATTACHMENT_BYTES, SOURCE_BYTES, BATCH_BYTES,
    READ_FAILED, SOURCE_UNAVAILABLE, COMPRESSED,
}

/** 仅保存来源和处理原因，不持有图片字节，也不复制工具输出正文。 */
data class ImageProcessingNote(
    val key: String,
    val reason: ImageProcessingReason,
    val fileName: String? = null,
    val path: String? = null,
    val isToolImage: Boolean = false,
    val userMessageId: String? = null,
) {
    val identity: String get() = "$userMessageId:$isToolImage:$key:$reason"

    /** 仅本轮用户图片未完整发送时需要主动提醒。 */
    fun affectsInput(userId: String?): Boolean = userId != null && userMessageId == userId &&
        !isToolImage && reason != ImageProcessingReason.COMPRESSED
}

/** 同一任务的提示快照，详情可随工具执行继续更新，提示本身只显示一次。 */
data class ImageProcessingNotice(val id: String, val userId: String?, val notes: List<ImageProcessingNote>) {
    val affectedInputCount: Int get() = notes.filter { it.affectsInput(userId) }.distinctBy { it.key }.size
}

/** 每次用户任务独立去重，工具子轮和网络重试复用；队列注入新用户消息时重置。 */
class ImageProcessingAccumulator {
    private var userId: String? = null
    private var hasWarned = false
    private val notes = linkedMapOf<String, ImageProcessingNote>()

    /** 合并新原因，并返回本次需要保存的增量。 */
    fun record(currentUserId: String?, incoming: List<ImageProcessingNote>): List<ImageProcessingNote> {
        if (userId != currentUserId) {
            userId = currentUserId
            hasWarned = false
            notes.clear()
        }
        return incoming.filter { note ->
            val isNew = note.identity !in notes
            notes[note.identity] = note
            isNew
        }
    }

    /** 取出当前任务的完整详情。 */
    fun snapshot(id: String): ImageProcessingNotice = ImageProcessingNotice(id, userId, notes.values.toList())

    /** 只消费一次提醒机会，后续新增说明仍可进入详情。 */
    fun takeWarning(): Boolean {
        if (hasWarned || notes.values.none { it.affectsInput(userId) }) return false
        hasWarned = true
        return true
    }
}

/** 以独立的UI记录保存图片说明，模型历史解析器不把它当回答或工具调用。 */
object ImageProcessingNotes {
    const val BLOCK_KIND = "nm_image_budget"
    const val PART_TYPE = "nmImageBudget"
    const val PREPARATION_TYPE = "nmImagePreparation"

    /** 将无图片字节的说明序列化为现有消息JSON中的一个部分。 */
    fun part(id: String, notes: List<ImageProcessingNote>): JSONObject = JSONObject()
        .put("type", PART_TYPE)
        .put("value", JSONObject().put("id", id).put("notes", encode(notes)))

    /** 附件准备结果跟用户原消息保存，排队、重试与重启都能恢复准确来源。 */
    fun preparation(notes: List<ImageProcessingNote>): String =
        JSONObject().put("type", PREPARATION_TYPE)
            .put("value", JSONObject().put("notes", encode(notes))).toString()

    /** 在现有持久化格式中追加步骤说明，保留原回答与工具字段。 */
    fun append(partsJson: String, block: AssistantBlock?): String {
        if (block == null) return partsJson
        return JSONArray(partsJson).put(part(block.id, fromBlock(block))).toString()
    }

    /** 从持久化记录恢复说明；未知原因留给较新客户端处理。 */
    fun decode(array: JSONArray?): List<ImageProcessingNote> = buildList {
        if (array == null) return@buildList
        for (index in 0 until array.length()) {
            val value = array.optJSONObject(index) ?: continue
            val reason = ImageProcessingReason.entries.firstOrNull { it.name == value.optString("reason") } ?: continue
            val key = value.optString("key").takeIf { it.isNotBlank() } ?: continue
            add(ImageProcessingNote(key, reason, value.optionalText("fileName"), value.optionalText("path"),
                value.optBoolean("isToolImage"), value.optionalText("userMessageId")))
        }
    }

    /** 将处理说明放入可回看的执行步骤。 */
    fun block(id: String, notes: List<ImageProcessingNote>): AssistantBlock = AssistantBlock(
        id = id, kind = BLOCK_KIND, content = encode(notes).toString(),
    )

    /** 读取步骤中的结构化说明，损坏记录不影响其他步骤展示。 */
    fun fromBlock(block: AssistantBlock): List<ImageProcessingNote> =
        runCatching { decode(JSONArray(block.content)) }.getOrDefault(emptyList())

    /** 多个工具子轮只持久化增量，展示时合并为一份任务说明。 */
    fun mergeBlocks(blocks: List<AssistantBlock>): List<AssistantBlock> {
        val imageBlocks = blocks.filter { it.kind == BLOCK_KIND }
        if (imageBlocks.isEmpty()) return blocks
        val merged = block(imageBlocks.first().id,
            imageBlocks.flatMap(::fromBlock).distinctBy { it.identity })
        return blocks.filter { it.kind != BLOCK_KIND } + merged
    }

    /** 给模型的占位文字使用实际原因，不把数量限制或读取失败描述成字节超限。 */
    fun placeholder(reason: ImageProcessingReason, path: String?): String {
        val explanation = when (reason) {
            ImageProcessingReason.TOOL_HISTORY_LIMIT -> "only the newest ${ScreenshotBudget.MAX_SCREENSHOTS} tool images are inlined"
            ImageProcessingReason.REQUEST_BYTES -> "the request image-byte budget was reached"
            ImageProcessingReason.ATTACHMENT_BYTES -> "the attachment image-byte budget was reached"
            ImageProcessingReason.SOURCE_BYTES -> "the source image exceeded the per-file intake limit and was not saved"
            ImageProcessingReason.BATCH_BYTES -> "the attachments exceeded the message intake limit and this image was not saved"
            ImageProcessingReason.READ_FAILED -> "the image could not be decoded for this request"
            ImageProcessingReason.SOURCE_UNAVAILABLE -> "the source image could not be read or saved"
            ImageProcessingReason.COMPRESSED -> "the image was compressed"
        }
        val reference = if (path != null) "; file reference: $path, try read_image if needed" else "; no readable file reference is available"
        return "[image not inlined: $explanation$reference]"
    }

    /** 新发送的附件在像素省略时也向模型明确说明，不让文件清单被误认为视觉输入。 */
    fun placeholders(notes: List<ImageProcessingNote>): List<com.openminis.app.data.model.AgentContentPart> =
        notes.filter { it.reason != ImageProcessingReason.COMPRESSED }.map {
            com.openminis.app.data.model.AgentContentPart.Text(placeholder(it.reason, it.path))
        }

    private fun encode(notes: List<ImageProcessingNote>): JSONArray = JSONArray().apply {
        notes.forEach { note ->
            put(JSONObject().put("key", note.key).put("reason", note.reason.name)
                .put("fileName", note.fileName).put("path", note.path)
                .put("isToolImage", note.isToolImage).put("userMessageId", note.userMessageId))
        }
    }

    private fun JSONObject.optionalText(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}
