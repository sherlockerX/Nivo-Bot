package io.github.nanomuse.net

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.provider.openai.OpenAIProvider
import io.github.nanomuse.chat.ModelRetryPolicy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用单调时间验证首条数据和持续输出的期限。 */
class ReplyStreamWatchTest {
    /** 在本地HTTP连接上分别模拟响应头后无数据，以及已回答一部分后卡住。 */
    @Test
    fun should_closeConnectionAndAllowRetry_when_serverFallsSilent() {
        val data = """{"type":"response.output_text.delta","delta":"partial"}"""
        for (prefix in listOf("", "data: $data\n\n")) {
            BodyHoldingServer(prefix = prefix).use { server ->
                val request = Request.Builder().url("http://127.0.0.1:${server.port}/").build()
                val call = OkHttpClient().newCall(request)
                val watch = ReplyStreamWatch(firstMs = 500L, idleMs = 300L)
                val lines = mutableListOf<String>()
                val failure = assertThrows(LLMError.TransientError::class.java) {
                    runBlocking {
                        watch.execute(call) { response ->
                            val reader = response.body!!.charStream().buffered()
                            reader.forEachLine { line ->
                                if (line.startsWith("data:")) watch.onEvent(JSONObject(line.substringAfter(':')))
                                lines.add(line)
                            }
                        }
                    }
                }
                assertEquals(prefix.isNotEmpty(), lines.contains("data: $data"))
                assertTrue(ModelRetryPolicy.shouldRetry(failure))
                assertTrue(call.isCanceled())
                assertTrue(server.closedByClient.await(2, TimeUnit.SECONDS))
            }
        }
    }

    /** 提供商发出完成事件后仍保持连接，应保留用量并且只结束一次。 */
    @Test
    fun should_keepUsageAndFinishOnce_when_responseRemainsConnected() {
        val events = """
            data: {"type":"response.output_text.delta","delta":"完成"}

            data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":42,"output_tokens":2}}}

        """.trimIndent() + "\n"
        BodyHoldingServer(prefix = events).use { server ->
            val provider = OpenAIProvider(apiKey = "fixture", useResponsesAPI = true,
                basePath = "http://127.0.0.1:${server.port}/v1")
            val messages = listOf(LLMMessage(LLMMessage.Role.USER, "测试"))
            val chunks = runBlocking { withTimeout(5_000L) { provider.streamMessage(messages, null, 128).toList() } }
            assertEquals("完成", chunks.filterIsInstance<LLMStreamChunk.Text>().single().text)
            assertEquals(42, chunks.filterIsInstance<LLMStreamChunk.Usage>().single().usage.inputTokens)
            assertEquals("stop", chunks.filterIsInstance<LLMStreamChunk.Finished>().single().stopReason)
            assertTrue(server.closedByClient.await(2, TimeUnit.SECONDS))
        }
    }

    /** 回复已经完成后，保留随后的用量，但不用等服务主动断开。 */
    @Test fun should_finishChat_when_usageIsOptionalAndServerHoldsSocket() {
        val final = """data: {"choices":[{"delta":{"content":"已完成"},"finish_reason":"stop"}]}"""
        val usage = """data: {"choices":[],"usage":{"prompt_tokens":27,"completion_tokens":1}}"""
        for (extra in listOf("", usage)) {
            BodyHoldingServer(prefix = "$final\n\n$extra\n\n").use { server ->
                val provider = OpenAIProvider(apiKey = "fixture", basePath = "http://127.0.0.1:${server.port}/v1")
                val messages = listOf(LLMMessage(LLMMessage.Role.USER, "测试"))
                val chunks = runBlocking { withTimeout(5_000L) { provider.streamMessage(messages, null, 128).toList() } }
                assertEquals("已完成", chunks.filterIsInstance<LLMStreamChunk.Text>().single().text)
                assertEquals(if (extra.isEmpty()) null else 27, chunks.filterIsInstance<LLMStreamChunk.Usage>().singleOrNull()?.usage?.inputTokens)
                assertEquals("stop", chunks.filterIsInstance<LLMStreamChunk.Finished>().single().stopReason)
                assertTrue(server.closedByClient.await(2, TimeUnit.SECONDS))
            }
        }
    }

    /** 模型还未开始回答时，心跳不能无限延长等待。 */
    @Test
    fun shouldExpireFirstEvent_whenOnlyEmptyDataArrives() {
        val watch = ReplyStreamWatch(120_000L, 120_000L, 0L)
        watch.uploaded(at(100_000L))
        watch.onEvent(JSONObject(), at(179_000L))
        watch.onEvent(JSONObject("""{"type":"ping"}"""), at(205_000L))
        watch.onEvent(JSONObject("""{"choices":[{"delta":{"role":"assistant"}}]}"""), at(219_500L))
        assertEquals(1L, watch.remainingMs(at(219_999L)))
        assertEquals(0L, watch.remainingMs(at(220_000L)))
    }

    /** 正文和推理都能续期，单独的心跳不能无限延长已经停住的回复。 */
    @Test
    fun shouldExtendIdleDeadline_whenStreamKeepsSendingLines() {
        val watch = ReplyStreamWatch(120_000L, 120_000L, 0L)
        watch.uploaded(at(1_000L))
        watch.onEvent(JSONObject("""{"choices":[{"delta":{"reasoning_content":"想"}}]}"""), at(120_000L))
        watch.onEvent(JSONObject("""{"type":"response.output_text.delta","delta":"在"}"""), at(239_000L))
        watch.onEvent(JSONObject("""{"choices":[{"delta":{"content":"继续"}}]}"""), at(358_000L))
        watch.onEvent(JSONObject("""{"type":"ping"}"""), at(470_000L))
        assertEquals(1L, watch.remainingMs(at(477_999L)))
        assertEquals(0L, watch.remainingMs(at(478_000L)))
    }

    /** 大上下文延长首包期限，长推理也需要更长的静默窗口。 */
    @Test
    fun shouldAllowMoreFirstTime_whenContextIsLargeOrReasoning() {
        val small = listOf(LLMMessage(LLMMessage.Role.USER, "你好"))
        val large = listOf(LLMMessage(LLMMessage.Role.USER, "文".repeat(1_050_000)))
        val ordinary = ReplyStreamWatch.forChat(small, null, false)
        val extended = ReplyStreamWatch.forChat(large, null, false)
        val reasoning = ReplyStreamWatch.forChat(small, null, true)
        ordinary.uploaded(0L)
        extended.uploaded(0L)
        reasoning.uploaded(0L)
        assertEquals(120_000L, ordinary.remainingMs(0L))
        assertEquals(360_000L, extended.remainingMs(0L))
        reasoning.onEvent(JSONObject("""{"type":"response.reasoning_summary_text.delta","delta":"想"}"""), 0L)
        assertTrue(reasoning.remainingMs(TimeUnit.MILLISECONDS.toNanos(190_000L)) > 0L)
    }

    private fun at(milliseconds: Long): Long = TimeUnit.MILLISECONDS.toNanos(milliseconds)
}
