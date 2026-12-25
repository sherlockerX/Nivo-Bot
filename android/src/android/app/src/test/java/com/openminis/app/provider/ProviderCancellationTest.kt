package com.openminis.app.provider

import com.openminis.app.data.model.LLMMessage
import com.openminis.app.provider.anthropic.AnthropicProvider
import com.openminis.app.provider.gemini.GeminiProvider
import com.openminis.app.provider.openai.OpenAIProvider // nanoMuse: 同时验证两种OpenAI兼容协议。
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** 用真实本地HTTP连接验证暂停和超时会关闭模型请求，不等待十分钟读超时。 */
@RunWith(Parameterized::class)
class ProviderCancellationTest(private val providerName: String) {
    @Test
    fun `non streaming cancellation closes a call waiting for headers`() =
        assertCancellation(isStreaming = false, sendsHeaders = false)

    @Test
    fun `non streaming cancellation closes a stalled success body`() =
        assertCancellation(isStreaming = false, sendsHeaders = true)

    @Test
    fun `non streaming cancellation closes a stalled HTTP error body`() =
        assertCancellation(isStreaming = false, sendsHeaders = true, status = 403)

    @Test
    fun `stream cancellation closes a call waiting for headers`() =
        assertCancellation(isStreaming = true, sendsHeaders = false)

    @Test
    fun `stream cancellation closes a stalled event body`() =
        assertCancellation(isStreaming = true, sendsHeaders = true)

    @Test
    fun `stream cancellation closes a stalled HTTP error body`() =
        assertCancellation(isStreaming = true, sendsHeaders = true, status = 403)

    private fun assertCancellation(isStreaming: Boolean, sendsHeaders: Boolean, status: Int = 200) = runBlocking {
        StalledHttpServer(sendsHeaders, status).use { server ->
            val provider = provider(server.baseUrl)
            val job = launch(Dispatchers.IO) {
                val messages = listOf(LLMMessage(LLMMessage.Role.USER, "inspect"))
                if (isStreaming) provider.streamMessage(messages, null, 128).collect { }
                else provider.sendMessage(messages, null, 128)
            }
            try {
                assertTrue("模型请求没有到达测试服务", server.requestReceived.await(5, TimeUnit.SECONDS))
                if (sendsHeaders) {
                    // nanoMuse: OpenAI兼容接口的普通回复也在内部聚合流式数据。
                    val sourceFile = provider.javaClass.simpleName + ".kt"
                    val readsEvents = isStreaming || provider is OpenAIProvider
                    val method = if (readsEvents && status == 200) "readLine" else "string"
                    assertTrue("模型没有进入阻塞响应体读取", awaitBodyReader(sourceFile, method))
                }
                job.cancel()
                assertTrue("取消后HTTP连接仍然打开", server.closedByClient.await(1, TimeUnit.SECONDS))
                withTimeout(1_000) { job.join() }
            } finally {
                // 红灯时也主动关闭服务端连接，避免测试自身等待生产的十分钟超时。
                job.cancel()
                server.close()
                withTimeout(5_000) { job.join() }
            }
        }
    }

    private fun provider(baseUrl: String): LLMProvider = when (providerName) {
        // nanoMuse: 覆盖两种OpenAI兼容协议。
        "openai", "responses" -> OpenAIProvider(apiKey = "fixture", basePath = baseUrl, useResponsesAPI = providerName == "responses")
        "anthropic" -> AnthropicProvider(apiKey = "fixture", basePath = baseUrl)
        else -> GeminiProvider(apiKey = "fixture", basePath = baseUrl)
    }

    private fun awaitBodyReader(sourceFile: String, method: String): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (Thread.getAllStackTraces().values.any { stack ->
                    stack.any { it.fileName == sourceFile } && stack.any { it.methodName == method }
                }) return true
            Thread.sleep(5)
        }
        return false
    }

    /** 分别停在响应头和响应体，用socket关闭作为真实取消证据。 */
    private class StalledHttpServer(sendsHeaders: Boolean, status: Int) : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        @Volatile private var connection: Socket? = null
        val baseUrl: String get() = "http://127.0.0.1:${server.localPort}"
        val requestReceived = CountDownLatch(1)
        val closedByClient = CountDownLatch(1)

        init {
            thread(isDaemon = true, name = "provider-cancellation-fixture") {
                runCatching {
                    server.accept().use { socket ->
                        connection = socket
                        socket.soTimeout = 10_000
                        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        var contentLength = 0
                        while (true) {
                            val line = input.readLine() ?: return@use
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toInt()
                            }
                        }
                        repeat(contentLength) { input.read() }
                        if (sendsHeaders) {
                            socket.getOutputStream().apply {
                                write(("HTTP/1.1 $status Fixture\r\nContent-Length: 64\r\n" +
                                    "Content-Type: text/event-stream\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.US_ASCII))
                                flush()
                            }
                        }
                        requestReceived.countDown()
                        while (input.read() >= 0) { /* 等待客户端取消，不发送响应内容。 */ }
                        closedByClient.countDown()
                    }
                }
            }
        }

        /** 释放监听端和已接受连接，失败测试也不会遗留后台阻塞。 */
        override fun close() {
            runCatching { connection?.close() }
            server.close()
        }
    }

    companion object {
        /** 各模型都必须通过相同的取消契约。 */
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun providers(): List<Array<String>> = listOf("anthropic", "gemini", "openai", "responses").map { arrayOf(it) } // nanoMuse
    }
}
