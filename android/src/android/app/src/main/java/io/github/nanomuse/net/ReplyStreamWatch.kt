package io.github.nanomuse.net

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import java.io.BufferedReader
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Response
import org.json.JSONObject

/** 一个请求独占一个计时器。上传、首条事件、后续静默分别计时，响应头不重置期限。 */
internal class ReplyStreamWatch(
    private val firstMs: Long,
    private val idleMs: Long,
    startNanos: Long = System.nanoTime(),
) {
    private enum class Phase { UPLOAD, FIRST_EVENT, STREAMING, FINISHED }

    private var phase = Phase.UPLOAD
    private var sinceNanos = startNanos
    @Volatile private var timeout: LLMError.TransientError? = null

    /** 由OkHttp的上传完成事件启动首条数据计时，避免把慢速上传计入模型等待。 */
    @Synchronized
    fun uploaded(nowNanos: Long = System.nanoTime()) {
        if (phase != Phase.UPLOAD) return
        sinceNanos = nowNanos
        phase = Phase.FIRST_EVENT
    }

    /** 使用已经解析好的事件。心跳、空对象和单纯的角色声明不代表模型有新输出。 */
    @Synchronized
    fun onEvent(event: JSONObject, nowNanos: Long = System.nanoTime()) {
        timeout?.let { throw it }
        if (phase == Phase.FINISHED) return
        if (!hasProgress(event)) return
        phase = Phase.STREAMING
        sinceNanos = nowNanos
    }

    private fun hasProgress(event: JSONObject): Boolean {
        val choice = event.optJSONArray("choices")?.optJSONObject(0)
        val delta = choice?.optJSONObject("delta")
        if (delta != null) {
            return CONTENT_FIELDS.any { delta.hasText(it) } ||
                (delta.optJSONArray("tool_calls")?.length() ?: 0) > 0
        }
        return when (event.optString("type")) {
            "response.output_text.delta", "response.reasoning_text.delta",
            "response.reasoning_summary_text.delta", "response.function_call_arguments.delta" -> event.hasText("delta")
            "response.function_call_arguments.done" -> event.hasText("arguments")
            "response.output_item.added", "response.output_item.done" -> event.optJSONObject("item")?.hasText("type") == true
            "response.image_generation_call.partial_image" -> event.hasText("partial_image_b64")
            else -> false
        }
    }

    private fun JSONObject.hasText(key: String): Boolean = !(opt(key) as? String).isNullOrEmpty()

    /** 使用单调时间计算当前阶段的剩余等待时长。 */
    @Synchronized
    internal fun remainingMs(nowNanos: Long): Long {
        val limit = when (phase) {
            Phase.UPLOAD -> UPLOAD_MS
            Phase.FIRST_EVENT -> firstMs
            Phase.STREAMING -> idleMs
            Phase.FINISHED -> return 0L
        }
        return (limit - TimeUnit.NANOSECONDS.toMillis(nowNanos - sinceNanos)).coerceAtLeast(0L)
    }

    /** 在组装工具调用之前检查断流。超时取消也可能让读取直接得到文件末尾。 */
    @Synchronized
    fun finishReading() {
        phase = Phase.FINISHED
        timeout?.let { throw it }
    }

    @Synchronized
    private fun nextCheckMs(): Long? {
        val remaining = remainingMs(System.nanoTime())
        // 下一阶段的期限可能更短，例如大上下文的首条事件转为普通静默期。
        if (remaining > 0L) return minOf(remaining, firstMs, idleMs)
        val reason = when (phase) {
            Phase.UPLOAD -> "Request upload timed out"
            Phase.FIRST_EVENT -> "Timed out waiting for the first response event"
            Phase.STREAMING -> "The response stream stopped sending data"
            Phase.FINISHED -> return null
        }
        timeout = LLMError.TransientError(reason)
        phase = Phase.FINISHED
        return 0L
    }

    /** 绑定取消后再阻塞读取。只取消本次调用，其他会话可继续共享连接池。 */
    suspend fun execute(call: Call, read: suspend (Response) -> Unit) = coroutineScope {
        val owner = currentCoroutineContext()
        val watcher = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                while (true) {
                    val remaining = nextCheckMs() ?: break
                    if (remaining == 0L) break
                    delay(remaining)
                }
            } finally {
                if (timeout != null || !owner.isActive) call.cancel()
            }
        }
        try {
            owner.ensureActive()
            call.execute().use { response ->
                // 部分请求可能没有上传事件，收到响应头时兜底，已有的计时不会重置。
                uploaded()
                read(response)
            }
            finishReading()
        } catch (failure: Exception) {
            owner.ensureActive()
            throw timeout ?: failure
        } finally {
            watcher.cancel()
        }
    }

    companion object {
        private const val USAGE_GRACE_MS = 2_000L
        private val CONTENT_FIELDS = arrayOf("content", "reasoning_content", "reasoning")
        private const val UPLOAD_MS = 120_000L
        private const val DEFAULT_MS = 120_000L
        private const val REASONING_MS = 300_000L
        private const val MAX_FIRST_MS = 600_000L

        /** 已有结束原因后只读可选的用量。迟到的内容不再改动正文、工具或结束原因。 */
        suspend fun readFinalUsage(reader: BufferedReader, call: Call): JSONObject? = coroutineScope {
            val owner = currentCoroutineContext()
            val deadline = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try {
                    delay(USAGE_GRACE_MS)
                    call.cancel()
                } finally {
                    if (!owner.isActive) call.cancel()
                }
            }
            try {
                readUsageLines(reader)
            } catch (_: IOException) {
                // 已经收到完整回复。附带的用量缺失不应触发模型重试或二次计费。
                owner.ensureActive()
                null
            } finally {
                deadline.cancel()
            }
        }

        private fun readUsageLines(reader: BufferedReader): JSONObject? {
            while (true) {
                val line = reader.readLine() ?: return null
                if (!line.startsWith("data:")) continue
                val payload = line.substringAfter(':').trim()
                if (payload == "[DONE]") return null
                val event = try { JSONObject(payload) } catch (_: org.json.JSONException) { continue }
                event.optJSONObject("usage")?.let { return it }
            }
        }

        /** 按聊天已有的每个词元约3.5字符估算。只计正文和工具结果，跳过编码后的图片与音频。 */
        fun forChat(messages: List<LLMMessage>, systemPrompt: String?, isReasoning: Boolean): ReplyStreamWatch {
            val chars = messages.sumOf { message ->
                val parts = message.contentParts.sumOf { part ->
                    when (part) {
                        is AgentContentPart.Text -> part.text.length.toLong()
                        is AgentContentPart.ToolResult -> part.content.length.toLong()
                        else -> 0L
                    }
                }
                maxOf(parts, message.content.length.toLong()) + message.reasoningContent.orEmpty().length
            } + systemPrompt.orEmpty().length
            val idle = if (isReasoning) REASONING_MS else DEFAULT_MS
            // 上游给每千词元约1.2秒预读时间，上限十分钟。
            val estimatedMs = (chars / 3.5 * 1.2).toLong()
            return ReplyStreamWatch(estimatedMs.coerceIn(idle, MAX_FIRST_MS), idle)
        }
    }
}
