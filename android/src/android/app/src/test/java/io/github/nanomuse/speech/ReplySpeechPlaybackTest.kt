package io.github.nanomuse.speech

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.openminis.app.speech.ReadAloudPlayer
import com.openminis.app.speech.TextToSpeechManager
import com.openminis.app.speech.VoiceOutputState
import com.openminis.app.MinisApp
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderCredential
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import com.openminis.app.data.repository.ProviderRepository
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito

/** 验证续播文本坐标和系统语音回调的归属。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplySpeechPlaybackTest {
    @Test
    fun `resume offsets refer to the same clean text after sentence splitting`() {
        val text = "第一句。  价格3.14元。下一句"
        val start = text.indexOf("3.14")

        val segments = replySpeechSegments(text, start)

        assertEquals(listOf("3.14元。", "下一句"), segments.map { it.text })
        assertEquals(listOf(start, text.indexOf("下一句")), segments.map { it.startOffset })
    }

    @Test
    fun `long unpunctuated speech stays bounded without splitting a surrogate pair`() {
        val text = "甲".repeat(179) + "\uD840\uDC00" + "乙".repeat(220)
        val segments = replySpeechSegments(text, 0)

        assertEquals(text, segments.joinToString("") { it.text })
        assertTrue(segments.all { it.text.length <= 180 && !it.text.first().isLowSurrogate() })
        assertEquals(179, segments[1].startOffset)
        assertEquals("\uD840\uDC00", replySpeechSegments(text, 180).first().text.take(2))
    }

    @Test
    fun `old system range and done events cannot affect the resumed utterance`() {
        withSpeechPlatform { context, speech ->
            val manager = TextToSpeechManager()
            manager.init(context)
            speech.initialize()
            try {
                assertObsoleteCallbacksIgnored(manager, speech)
            } finally {
                manager.shutdown()
            }
        }
    }

    @Test
    fun `system engine without word ranges resumes its current sentence and ignores stale completion`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            withSpeechPlatform { context, speech ->
                withAudioFocus(context) {
                    val player = ReadAloudPlayer(context, SpeechOutputPolicy.SYSTEM_ONLY)
                    speech.initialize()
                    try {
                        assertSentenceOnlyResume(player, speech)
                    } finally {
                        player.shutdown()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** 不提供逐词回调时，已完成句不重播，未完成句只从本句起点恢复。 */
    private fun kotlinx.coroutines.test.TestScope.assertSentenceOnlyResume(
        player: ReadAloudPlayer,
        speech: SystemSpeechFixture,
    ) {
        val text = "第一句。第二句还没有读完。最后一句。"
        val observer = RecordingObserver()
        player.readResumable(text, observer = observer)
        runCurrent()
        speech.notifyDone()
        runCurrent()
        val secondStart = text.indexOf("第二")
        assertEquals(secondStart, observer.positions.last())
        assertEquals(listOf("第一句。", "第二句还没有读完。"), speech.inputs)

        repeat(2) {
            val interruptedId = speech.ids.last()
            player.pause()
            speech.listener.onDone(interruptedId)
            speech.dispatchCallbacks()
            runCurrent()
            assertTrue(player.isPaused.value)
            assertEquals(secondStart, observer.positions.last())
            assertEquals(0, observer.completed)

            assertTrue(player.resume())
            runCurrent()
            speech.listener.onDone(interruptedId)
            speech.dispatchCallbacks()
            runCurrent()
            assertEquals("第二句还没有读完。", speech.inputs.last())
            assertEquals(secondStart, observer.positions.last())
        }
        assertEquals(1, speech.inputs.count { it == "第一句。" })
        speech.notifyDone()
        runCurrent()
        val checkpoint = observer.positions.last()
        assertEquals(text.indexOf("最后"), checkpoint)
        player.stop()
        player.readResumable(text, checkpoint, observer)
        runCurrent()
        assertEquals("最后一句。", speech.inputs.last())
        speech.notifyDone()
        runCurrent()
        assertEquals(1, observer.completed)
        assertFalse(player.isSpeaking.value)
    }

    @Test
    fun `capture waits for manual resume and multiple system pauses keep absolute offsets`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            withSpeechPlatform { context, speech ->
                withAudioFocus(context) {
                    val player = ReadAloudPlayer(context, SpeechOutputPolicy.SYSTEM_ONLY)
                    speech.initialize()
                    try {
                        val text = "前句。  一二三四五。"
                        val start = text.indexOf('一')
                        val observer = RecordingObserver()
                        player.readResumable(text, start, observer)
                        runCurrent()
                        speech.notifyRange(offset = 2)
                        assertEquals(start + 2, observer.positions.last())
                        player.suspendForCapture()
                        player.resumeAfterCapture()
                        runCurrent()
                        assertTrue(player.isPaused.value)
                        assertFalse(player.isSpeaking.value)
                        assertEquals(1, observer.interrupted)
                        assertEquals(listOf("一二三四五。"), speech.inputs)

                        assertTrue(player.resume())
                        runCurrent()
                        assertEquals("三四五。", speech.inputs.last())
                        speech.listener.onDone(speech.ids.first())
                        speech.notifyRange(offset = 1)
                        assertEquals(start + 3, observer.positions.last())
                        player.pause()
                        player.pause()
                        assertEquals(2, observer.interrupted)
                        assertTrue(player.resume())
                        runCurrent()
                        assertEquals("四五。", speech.inputs.last())
                        assertEquals(0, observer.completed)
                        speech.listener.onDone(speech.ids.last())
                        speech.dispatchCallbacks()
                        runCurrent()
                        assertEquals(1, observer.completed)
                    } finally {
                        player.shutdown()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `muting stops legacy audio and drops its remaining queue`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            withSpeechPlatform { context, speech ->
                withAudioFocus(context) {
                    val player = ReadAloudPlayer(context, SpeechOutputPolicy.SYSTEM_ONLY)
                    speech.initialize()
                    VoiceOutputState.setMuted(false)
                    try {
                        player.readAloud("第一句。下一句。")
                        runCurrent()
                        assertEquals(listOf("第一句。"), speech.inputs)
                        VoiceOutputState.setMuted(true)
                        assertFalse(player.isSpeaking.value)
                        assertFalse(player.isPaused.value)
                        speech.listener.onDone(speech.ids.single())
                        speech.dispatchCallbacks()
                        runCurrent()
                        assertEquals(listOf("第一句。"), speech.inputs)
                    } finally {
                        player.shutdown()
                        VoiceOutputState.setMuted(false)
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `provider preparation respects pause and resumes retained media without synthesizing twice`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("fake audio for mocked decoder"))
        server.start()
        val directory = Files.createTempDirectory("nivo-speech-provider").toFile()
        val context = providerContext(server, directory)
        try {
            withSpeechPlatform(context) { _, speech ->
                withAudioFocus(context) {
                    val media = MediaFixture()
                    Mockito.mockConstruction(MediaPlayer::class.java) { player, _ -> media.attach(player) }.use {
                        val player = ReadAloudPlayer(context)
                        speech.initialize()
                        val observer = RecordingObserver()
                        try {
                            player.readResumable("First sentence.", observer = observer)
                            awaitCondition("音频准备，服务端请求=${server.requestCount}") { media.prepared != null }
                            player.pause()
                            media.prepared!!.onPrepared(media.player)
                            runCurrent()
                            Mockito.verify(media.player, Mockito.never()).start()
                            assertTrue(player.resume())
                            Mockito.verify(media.player).start()
                            player.pause()
                            Mockito.verify(media.player).pause()
                            assertTrue(player.resume())
                            Mockito.verify(media.player, Mockito.times(2)).start()
                            assertEquals(1, server.requestCount)
                            media.completion!!.onCompletion(media.player)
                            awaitCondition("音频完成，暂停=${player.isPaused.value}，事件=${observer.completed}") { observer.completed == 1 }
                            assertEquals(2, observer.interrupted)
                        } finally {
                            player.shutdown()
                        }
                    }
                }
            }
        } finally {
            server.shutdown()
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `late provider response after switching replies cannot start old audio`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val releaseOldResponse = CountDownLatch(1)
        val oldRequestArrived = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.body.readUtf8().contains("Old reply")) {
                    oldRequestArrived.countDown()
                    releaseOldResponse.await(5, TimeUnit.SECONDS)
                }
                return MockResponse().setBody("fake audio for mocked decoder")
            }
        }
        server.start()
        val directory = Files.createTempDirectory("nivo-speech-late").toFile()
        val context = providerContext(server, directory)
        try {
            withSpeechPlatform(context) { _, speech ->
                withAudioFocus(context) {
                    val media = MediaFixture()
                    Mockito.mockConstruction(MediaPlayer::class.java) { player, _ -> media.attach(player) }.use { construction ->
                        val player = ReadAloudPlayer(context)
                        speech.initialize()
                        val oldObserver = RecordingObserver()
                        val currentObserver = RecordingObserver()
                        try {
                            player.readResumable("Old reply.", observer = oldObserver)
                            awaitCondition { oldRequestArrived.count == 0L }
                            player.readResumable("New reply.", observer = currentObserver)
                            awaitCondition { media.prepared != null }
                            releaseOldResponse.countDown()
                            media.prepared!!.onPrepared(media.player)
                            media.completion!!.onCompletion(media.player)
                            awaitCondition { currentObserver.completed == 1 && directory.listFiles().isNullOrEmpty() }
                            assertEquals(1, construction.constructed().size)
                            assertEquals(0, oldObserver.completed)
                            assertEquals(1, oldObserver.interrupted)
                            assertFalse(player.isSpeaking.value)
                        } finally {
                            player.shutdown()
                        }
                    }
                }
            }
        } finally {
            releaseOldResponse.countDown()
            server.shutdown()
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
            Dispatchers.resetMain()
        }
    }

    private fun providerContext(server: MockWebServer, directory: java.io.File): MinisApp {
        val context = Mockito.mock(MinisApp::class.java)
        val repository = Mockito.mock(ProviderRepository::class.java)
        Mockito.`when`(context.providerRepository).thenReturn(repository)
        Mockito.`when`(context.subsystemsReady()).thenReturn(true)
        Mockito.`when`(context.cacheDir).thenReturn(directory)
        val instance = ProviderInstance("speech-test", "Test voice", ProviderType.openAI,
            ProviderCredential.apiKey, customBaseURL = server.url("/").toString().trimEnd('/'))
        val entry = ModelEntry(instance.id, LLMModel("tts-test", "Test voice", "test"))
        Mockito.`when`(repository.resolveVoiceOutputEntry()).thenReturn(instance to entry)
        Mockito.`when`(repository.loadApiKey(instance.id)).thenReturn("test-only-placeholder")
        return context
    }

    private suspend fun kotlinx.coroutines.test.TestScope.awaitCondition(
        stage: String = "播放器状态",
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!condition() && System.nanoTime() < deadline) {
            runCurrent()
            kotlinx.coroutines.withContext(Dispatchers.IO) { delay(10) }
        }
        runCurrent()
        assertTrue("异步播放未在限定时间到达预期状态：$stage", condition())
    }

    /** 只替代系统解码器，合成请求、队列和播放器所有权仍由真实代码执行。 */
    private class MediaFixture {
        lateinit var player: MediaPlayer
        var prepared: MediaPlayer.OnPreparedListener? = null
        var completion: MediaPlayer.OnCompletionListener? = null

        fun attach(player: MediaPlayer) {
            this.player = player
            Mockito.doAnswer { prepared = it.getArgument(0); null }.`when`(player).setOnPreparedListener(Mockito.any())
            Mockito.doAnswer { completion = it.getArgument(0); null }.`when`(player).setOnCompletionListener(Mockito.any())
        }
    }

    private fun assertObsoleteCallbacksIgnored(manager: TextToSpeechManager, speech: SystemSpeechFixture) {
        val positions = mutableListOf<Int>()
        val completions = mutableListOf<Boolean>()
        assertTrue(manager.speakTracked("最初的文本", { positions.add(it) }, { completions.add(it) }))
        val oldId = speech.ids.single()
        speech.listener.onRangeStart(oldId, 1, 2, 0)
        speech.listener.onDone(oldId)

        manager.stop()
        assertTrue(manager.speakTracked("继续播放", { positions.add(it) }, { completions.add(it) }))
        val currentId = speech.ids.last()
        speech.listener.onError(oldId, TextToSpeech.ERROR)
        speech.listener.onRangeStart(currentId, 2, 3, 1)
        speech.listener.onDone(currentId)
        speech.dispatchCallbacks()

        assertEquals(listOf(2), positions)
        assertEquals(listOf(true), completions)
    }

    private inline fun withSpeechPlatform(
        context: Context = Mockito.mock(Context::class.java),
        action: (Context, SystemSpeechFixture) -> Unit,
    ) {
        val callbacks = ArrayDeque<Runnable>()
        val speech = SystemSpeechFixture(callbacks)
        Mockito.`when`(context.applicationContext).thenReturn(context)
        Mockito.`when`(context.getString(Mockito.anyInt())).thenReturn("链接")
        Mockito.mockConstruction(Handler::class.java) { handler, _ ->
            Mockito.`when`(handler.post(Mockito.any(Runnable::class.java))).thenAnswer {
                callbacks.addLast(it.getArgument(0))
                true
            }
        }.use {
            Mockito.mockConstruction(TextToSpeech::class.java) { engine, construction ->
                speech.initializer = construction.arguments()[1] as TextToSpeech.OnInitListener
                Mockito.doAnswer {
                    speech.listener = it.getArgument(0)
                    TextToSpeech.SUCCESS
                }.`when`(engine).setOnUtteranceProgressListener(Mockito.any())
                Mockito.doAnswer {
                    speech.inputs.add(it.getArgument(0))
                    speech.ids.add(it.getArgument(3))
                    TextToSpeech.SUCCESS
                }.`when`(engine).speak(
                    Mockito.anyString(),
                    Mockito.anyInt(),
                    Mockito.any(android.os.Bundle::class.java),
                    Mockito.anyString(),
                )
            }.use {
                action(context, speech)
            }
        }
    }

    private inline fun withAudioFocus(context: Context, action: () -> Unit) {
        val prefs = Mockito.mock(SharedPreferences::class.java)
        Mockito.`when`(prefs.getFloat(Mockito.anyString(), Mockito.anyFloat())).thenAnswer { it.getArgument(1) }
        Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
        val audioManager = Mockito.mock(AudioManager::class.java)
        Mockito.`when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audioManager)
        Mockito.`when`(audioManager.requestAudioFocus(Mockito.any(AudioFocusRequest::class.java)))
            .thenReturn(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        Mockito.mockConstruction(
            AudioAttributes.Builder::class.java,
            Mockito.withSettings().defaultAnswer(Answers.RETURNS_SELF),
        ) { builder, _ ->
            val attributes = Mockito.mock(AudioAttributes::class.java)
            Mockito.`when`(builder.build()).thenReturn(attributes)
        }.use {
            Mockito.mockConstruction(
                AudioFocusRequest.Builder::class.java,
                Mockito.withSettings().defaultAnswer(Answers.RETURNS_SELF),
            ) { builder, _ ->
                val focus = Mockito.mock(AudioFocusRequest::class.java)
                Mockito.`when`(builder.build()).thenReturn(focus)
            }.use {
                action()
            }
        }
    }

    /** 用框架回调驱动真实的系统语音管理器。 */
    private class SystemSpeechFixture(private val callbacks: ArrayDeque<Runnable>) {
        lateinit var initializer: TextToSpeech.OnInitListener
        lateinit var listener: UtteranceProgressListener
        val ids = mutableListOf<String>()
        val inputs = mutableListOf<String>()

        fun initialize() = initializer.onInit(TextToSpeech.SUCCESS)

        fun notifyRange(offset: Int) {
            listener.onRangeStart(ids.last(), offset, offset + 1, 0)
            dispatchCallbacks()
        }

        /** 模拟只报告整段播放完成的系统引擎。 */
        fun notifyDone() {
            listener.onDone(ids.last())
            dispatchCallbacks()
        }

        fun dispatchCallbacks() {
            while (callbacks.isNotEmpty()) callbacks.removeFirst().run()
        }
    }

    /** 保存底层对当前回复实际报告的事件。 */
    private class RecordingObserver : ReplySpeechObserver {
        val positions = mutableListOf<Int>()
        var completed = 0
        var interrupted = 0

        override fun onPosition(offset: Int) {
            positions.add(offset)
        }

        override fun onCompleted() {
            completed++
        }

        override fun onInterrupted() {
            interrupted++
        }
    }
}
