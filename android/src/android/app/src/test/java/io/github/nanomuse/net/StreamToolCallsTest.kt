package io.github.nanomuse.net

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.provider.openai.OpenAIProvider
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用本机回环服务验证模型的工具事件，不连接真实模型或执行任何工具。 */
class StreamToolCallsTest {
    private val messages = listOf(LLMMessage(LLMMessage.Role.USER, "测试"))
    private val added = """{"type":"response.output_item.added","item":{"type":"function_call","id":"fc_1","call_id":"c1","name":"lookup","arguments":""}}"""
    private val call = """{"type":"function_call","id":"fc_1","call_id":"c1","name":"lookup","arguments":"{\"day\":3}"}"""
    private val completed = """{"type":"response.completed","response":{"status":"completed"}}"""
    private val partial = """{"type":"response.function_call_arguments.delta","item_id":"fc_1","delta":"{\"day\":"}"""

    /** 服务商可只在最终快照返回完整调用，也可按条目逐个完成。 */
    @Test fun should_keepCall_when_onlyFinalItemArrives() {
        val done = """{"type":"response.output_item.done","item":$call}"""
        val final = """{"type":"response.completed","response":{"status":"completed","output":[$call]}}"""
        for (events in listOf(listOf(final), listOf(done, completed), listOf(added, partial, done, final))) {
            val chunks = collectEvents(events)
            val tool = chunks.filterIsInstance<LLMStreamChunk.ToolCallComplete>().single()
            assertEquals("lookup", tool.name)
            assertEquals(3, tool.args.getInt("day"))
            assertEquals("c1|fc_1", tool.id)
            assertEquals(tool.id, chunks.filterIsInstance<LLMStreamChunk.ToolUseStart>().single().id)
            assertEquals("tool_use", chunks.filterIsInstance<LLMStreamChunk.Finished>().single().stopReason)
        }
    }

    /** 中转服务只给调用标识时，不伪造条目标识，也不因缺少开始事件丢失调用。 */
    @Test fun should_keepCallId_when_relayOmitsItemId() {
        val done = """{"type":"response.output_item.done","item":{"type":"function_call","call_id":"c1","name":"lookup","arguments":"{}"}}"""
        val calls = collectEvents(listOf(done, completed)).filterIsInstance<LLMStreamChunk.ToolCallComplete>()
        assertEquals("c1", calls.single().id)
    }

    /** 如果中转只在最终回复里给出文字，正文同样不能丢失或重复。 */
    @Test fun should_useFinalText_when_deltasAreAbsent() {
        val text = """{"type":"response.output_text.delta","delta":"回答"}"""
        val final = """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"回答"}]}]}}"""
        for (events in listOf(listOf(final), listOf(text, final))) {
            assertEquals("回答", collectEvents(events).filterIsInstance<LLMStreamChunk.Text>().single().text)
        }
    }

    /** 未知工具分片不能静默消失，否则同批其他操作可能先执行。 */
    @Test fun should_withholdBatch_when_anItemHasNoIdentity() {
        val second = """{"type":"response.output_item.done","item":{"type":"function_call","id":"fc_2","call_id":"c2","name":"lookup","arguments":"{}"}}"""
        val received = mutableListOf<LLMStreamChunk>()
        val failure = runCatching { collectEvents(listOf(partial, second, completed), received = received) }.exceptionOrNull()
        assertTrue(failure is LLMError.TransientError)
        assertTrue(received.none { it is LLMStreamChunk.ToolCallComplete })
    }

    /** 服务端确认调用后又报告失败时，不能让之前的预览变成实际执行。 */
    @Test fun should_skipTools_when_errorTerminatesStream() {
        val done = """{"type":"response.output_item.done","item":$call}"""
        val error = """{"type":"error","message":"fixture"}"""
        val received = mutableListOf<LLMStreamChunk>()
        val failure = runCatching { collectEvents(listOf(added, done, error), received = received) }.exceptionOrNull()
        assertTrue(failure is LLMError.ProviderError)
        assertTrue(received.none { it is LLMStreamChunk.ToolCallComplete })
    }

    /** 参数完成事件要覆盖之前的分片，并在终态仍未断开连接时及时返回。 */
    @Test fun should_finishOnce_when_missingItemDoneAndSocketStaysOpen() {
        val argsDone = """{"type":"response.function_call_arguments.done","item_id":"fc_1","arguments":"{\"day\":4}"}"""
        BodyHoldingServer(prefix = stream(listOf(added, partial, argsDone, completed))).use { server ->
            val provider = OpenAIProvider(apiKey = "fixture", useResponsesAPI = true,
                basePath = "http://127.0.0.1:${server.port}/v1")
            val chunks = collect(provider)
            assertEquals(4, chunks.filterIsInstance<LLMStreamChunk.ToolCallComplete>().single().args.getInt("day"))
            assertTrue(chunks.last() is LLMStreamChunk.Finished)
        }
    }

    /** 一个条目有效而另一个被截断时，两条都不能执行。 */
    @Test fun should_withholdBatch_when_oneOfTwoCallsIsTruncated() {
        val second = """{"type":"response.output_item.done","item":{"type":"function_call","id":"fc_2","call_id":"c2","name":"lookup","arguments":"{}"}}"""
        val received = mutableListOf<LLMStreamChunk>()
        val failure = runCatching { collectEvents(listOf(added, partial, second, completed), received = received) }.exceptionOrNull()
        assertTrue(failure is LLMError.TransientError)
        assertTrue(received.none { it is LLMStreamChunk.ToolCallComplete || it is LLMStreamChunk.Finished })
    }

    /** 预算耗尽时可保留文字，不把没有接收完的操作当成成功。 */
    @Test fun should_keepTextOnly_when_incompleteOrDisconnected() {
        val text = """{"type":"response.output_text.delta","delta":"部分回答"}"""
        val incomplete = """{"type":"response.incomplete","response":{"status":"incomplete"}}"""
        for (end in listOf(listOf(incomplete), emptyList())) {
            val received = mutableListOf<LLMStreamChunk>()
            val failure = runCatching { collectEvents(listOf(text, added, partial) + end, received = received) }.exceptionOrNull()
            assertEquals("部分回答", received.filterIsInstance<LLMStreamChunk.Text>().single().text)
            assertTrue(received.none { it is LLMStreamChunk.ToolCallComplete })
            if (end.isEmpty()) assertTrue(failure is LLMError.TransientError)
            else assertEquals("length", received.filterIsInstance<LLMStreamChunk.Finished>().single().stopReason)
        }
    }

    /** 兼容接口用明确的空对象调用无参数工具；半个对象不能冒充空对象。 */
    @Test fun should_validateChatArguments_beforeEmittingFinished() {
        val start = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"ca","function":{"name":"list","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
        val good = collectEvents(listOf(start, "[DONE]"), responses = false)
        assertEquals(0, good.filterIsInstance<LLMStreamChunk.ToolCallComplete>().single().args.length())
        assertTrue(good.last() is LLMStreamChunk.Finished)
        val received = mutableListOf<LLMStreamChunk>()
        val bad = start.replace("{}", "{")
        val failure = runCatching { collectEvents(listOf(bad, "[DONE]"), false, received) }.exceptionOrNull()
        assertTrue(failure is LLMError.TransientError)
        assertTrue(received.none { it is LLMStreamChunk.ToolCallComplete || it is LLMStreamChunk.Finished })
    }

    /** 没有结束原因但有明确结束标记的正文应正常结束。 */
    @Test fun should_endNormally_when_onlyDoneFollowsContent() {
        val text = """{"choices":[{"delta":{"content":"已答复"}}]}"""
        val chunks = collectEvents(listOf(text, "[DONE]"), responses = false)
        assertEquals("stop", chunks.filterIsInstance<LLMStreamChunk.Finished>().single().stopReason)
    }

    /** 工具参数即便已构成合法对象，在没有响应终态时也不能下发。 */
    @Test fun should_withholdCompleteArguments_when_connectionDropsBeforeTerminalEvent() {
        val done = """{"type":"response.output_item.done","item":$call}"""
        val received = mutableListOf<LLMStreamChunk>()
        val failure = runCatching { collectEvents(listOf(added, done), received = received) }.exceptionOrNull()
        assertTrue(failure is LLMError.TransientError)
        assertTrue(received.none { it is LLMStreamChunk.ToolCallComplete })
    }

    /** 仅发送合成的拒绝响应，完成事件后服务端继续保持连接。 */
    @Test fun should_closeImageStream_when_completedWithoutSocketClose() {
        val event = """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"fixture"}]}]}}"""
        BodyHoldingServer(prefix = stream(listOf(event))).use { server ->
            val failure = runCatching { collect(imageFixture(server.port)) }.exceptionOrNull()
            assertTrue(failure is LLMError.ProviderError)
            assertTrue(server.closedByClient.await(2, TimeUnit.SECONDS))
        }
    }

    /** 用户停止等待图片时，只有响应头的连接也应关闭。 */
    @Test fun should_closeImageStream_when_userStops() = runBlocking {
        BodyHoldingServer().use { server ->
            val job = launch(Dispatchers.IO) { imageFixture(server.port).streamMessage(messages, null, 128).collect { } }
            try {
                assertTrue(server.headersSent.await(5, TimeUnit.SECONDS))
                withTimeout(2_000L) { job.cancelAndJoin() }
                assertTrue(server.closedByClient.await(2, TimeUnit.SECONDS))
            } finally {
                job.cancel()
            }
        }
    }

    private fun imageFixture(port: Int) = OpenAIProvider.oauthOpenAICompat(
        oauthTokenProvider = { "fixture" },
        model = LLMModel.gpt4oMini.copy(id = "gpt-image-2"),
        basePath = "http://127.0.0.1:$port/v1",
    )

    private fun stream(events: List<String>) = events.joinToString("") { "data: $it\n\n" }

    private fun collectEvents(
        events: List<String>,
        responses: Boolean = true,
        received: MutableList<LLMStreamChunk> = mutableListOf(),
    ) = MockWebServer().use { server ->
        server.start()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(stream(events)))
        val provider = OpenAIProvider(apiKey = "fixture", useResponsesAPI = responses,
            basePath = server.url("/v1").toString().trimEnd('/'))
        collect(provider, received)
    }

    private fun collect(provider: OpenAIProvider, received: MutableList<LLMStreamChunk> = mutableListOf()) =
        runBlocking { withTimeout(5_000L) { provider.streamMessage(messages, null, 128).toList(received) } }
}
