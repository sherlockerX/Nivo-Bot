package io.github.nanomuse.net

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.provider.safeOptString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject

/** 把同一条响应中的工具预览与可执行调用分开，完整校验后才交给调用方。 */
internal class ResponseToolBatch(private val combineIds: (String, String) -> String) {
    /** 分片只用来预览，服务商最终确认的参数优先。 */
    private class Pending(val id: String, val name: String, var itemId: String) {
        val parts = StringBuilder()
        var arguments: String? = null
        var isComplete = false

        /** 条目完成后以最终参数为准，不再累加迟到分片。 */
        fun update(item: JSONObject, done: Boolean, isNew: Boolean) {
            val args = item.safeOptString("arguments")
            if (done) {
                isComplete = true
                if (args.isNotEmpty()) arguments = args
            } else if (isNew && args.isNotEmpty()) parts.append(args)
        }
    }

    private val calls = linkedMapOf<String, Pending>()
    private val byItem = mutableMapOf<String, Pending>()
    private val unpaired = mutableSetOf<String>()
    val size: Int get() = calls.size

    /** 收到独立条目或最终快照时按调用标识合并，防止执行两次。 */
    fun record(item: JSONObject?, done: Boolean): LLMStreamChunk.ToolUseStart? {
        if (item?.safeOptString("type") != "function_call") return null
        val itemId = item.safeOptString("id")
        val callId = item.safeOptString("call_id")
        val name = item.safeOptString("name")
        val existing = byItem[itemId] ?: calls[callId]
        if (existing == null && (callId.isBlank() || name.isBlank())) {
            // 有的中转只在最终快照中保留类型，之前已经收到的完整条目仍然有效。
            if (itemId.isNotBlank() || callId.isNotBlank() || name.isNotBlank()) unpaired += itemId
            return null
        }
        val current = existing ?: Pending(combineIds(callId, itemId), name, itemId).also { calls[callId] = it }
        bind(current, callId, itemId, name)
        if (item.safeOptString("status") in INVALID_STATUSES) invalidCall()
        current.update(item, done, existing == null)
        return if (existing == null) LLMStreamChunk.ToolUseStart(current.id, current.name) else null
    }

    private fun bind(current: Pending, callId: String, itemId: String, name: String) {
        if (callId.isNotBlank() && calls[callId] !== current) invalidCall()
        if (name.isNotBlank() && current.name != name) invalidCall()
        if (itemId.isBlank()) return
        if (current.itemId.isNotBlank() && current.itemId != itemId) invalidCall()
        current.itemId = itemId
        byItem[itemId] = current
        unpaired.remove(itemId)
    }

    private fun pending(event: JSONObject): Pending? {
        val id = event.safeOptString("item_id")
        val current = byItem[id]
        if (current == null) unpaired += id
        return current
    }

    /** 只预览已知条目的参数；缺失开始事件时等最终条目补齐身份。 */
    fun append(event: JSONObject): LLMStreamChunk.ToolInputDelta? {
        val current = pending(event) ?: return null
        val part = event.safeOptString("delta")
        if (part.isEmpty() || current.isComplete) return null
        current.parts.append(part)
        return LLMStreamChunk.ToolInputDelta(current.id, current.parts.toString())
    }

    /** 接收完整参数快照，保留服务商对分片的修正。 */
    fun confirmArguments(event: JSONObject) {
        val current = pending(event) ?: return
        if (!current.isComplete) current.arguments = event.safeOptString("arguments")
    }

    /** 处理只在最终响应给出完整调用的兼容服务，补齐缺少的预览。 */
    fun mergeOutput(response: JSONObject?): List<LLMStreamChunk.ToolUseStart> {
        val output = response?.optJSONArray("output") ?: return emptyList()
        return (0 until output.length()).mapNotNull { record(output.optJSONObject(it), done = true) }
    }

    /** 先验证整组，再让任何调用对外可执行。断流、截断和非法参数均不能变成空对象。 */
    fun finish(hasTerminal: Boolean): List<LLMStreamChunk.ToolCallComplete> {
        if (unpaired.isNotEmpty() || (calls.isNotEmpty() && !hasTerminal)) invalidCall()
        return calls.values.map { current ->
            val raw = current.arguments ?: current.parts.toString()
            LLMStreamChunk.ToolCallComplete(current.id, current.name, checkedArguments(raw))
        }
    }

    companion object {
        private val INVALID_STATUSES = setOf("failed", "incomplete", "cancelled")

        /** 未收到正文分片时，从与工具同一份最终快照恢复文字。 */
        fun finalText(response: JSONObject?): String = buildString {
            val output = response?.optJSONArray("output") ?: return@buildString
            for (index in 0 until output.length()) {
                val item = output.optJSONObject(index) ?: continue
                if (item.safeOptString("type") != "message") continue
                val parts = item.optJSONArray("content") ?: continue
                for (partIndex in 0 until parts.length()) {
                    val part = parts.optJSONObject(partIndex) ?: continue
                    if (part.safeOptString("type") == "output_text") append(part.safeOptString("text"))
                }
            }
        }

        /** 两种接口共用严格校验，避免宽松解析器接受半截对象、尾随文字或多个对象。 */
        fun checkedArguments(raw: String): JSONObject {
            try {
                if (Json.parseToJsonElement(raw) is JsonObject) return JSONObject(raw)
            } catch (_: IllegalArgumentException) {
                // 错误内容可能包含用户参数，只向上层返回统一原因。
            } catch (_: org.json.JSONException) {
                // Android和测试环境的解析器行为可能不同，两者都要通过。
            }
            invalidCall()
        }

        /** 本轮尚未执行任何工具，可由现有模型策略决定是否重试。 */
        fun invalidCall(): Nothing = throw LLMError.TransientError("Incomplete tool call in model response")
    }
}
