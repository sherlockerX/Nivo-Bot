package com.openminis.app.speech

// nanoMuse: 播放当前回复时监听耳机断开和音频焦点变化。
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.voice.VoiceOutputRequest
import com.openminis.app.provider.voice.VoiceProviderFactory
// nanoMuse: 教练可限定系统朗读，普通调用继续使用原有服务商路由。
import io.github.nanomuse.speech.ReplySpeechObserver
import io.github.nanomuse.speech.SpeechOutputPolicy
import io.github.nanomuse.speech.replySpeechSegments
import io.github.nanomuse.speech.safeSpeechOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/**
 * [T-android-provider-tts-readaloud] Read-aloud playback that routes through
 * the resolved Voice OUTPUT selection, falling back to the on-device engine.
 *
 * ## Why this exists
 * Read-aloud previously constructed a bare [TextToSpeechManager], so it always
 * used the on-device Android engine. The whole provider TTS stack —
 * `VoiceProvider.synthesize()` plus ~723 lines of vendor adapters (MiniMax,
 * Doubao, ElevenLabs, Azure, Gemini, Xunfei, …) — was reachable only from the
 * settings Quick Test sheet, so no provider voice was usable in chat.
 *
 * ## Routing
 * Each utterance asks [com.openminis.app.data.repository.ProviderRepository
 * .resolveVoiceOutputChoice] (added in the P0-1 commit) where to go:
 *  - System choice, no credentials, unsupported vendor, or ANY synthesis
 *    failure → [TextToSpeechManager] (the on-device engine).
 *  - Provider choice → `synthesize()` then play the returned bytes.
 *
 * Fallback is per-utterance and silent by design: a mid-reply network blip
 * degrades to the device voice rather than dropping the sentence.
 *
 * ## Ordering
 * Utterances go through a [Channel] consumed by a single worker coroutine, so
 * sentence N+1 is synthesized/played only after N finishes. Without this,
 * concurrent `synthesize()` calls would return out of order and the reply would
 * be read scrambled. This is the Android stand-in for iOS's
 * `VoiceOutputPlayer` queue (we deliberately do NOT prefetch-ahead yet — that
 * is P1 territory).
 *
 * Text is sanitized via [VoiceTextSanitizer] before either path, so Markdown,
 * URLs and emoji are never pronounced.
 *
 * Not thread-safe beyond the channel; call from the main thread.
 */
// nanoMuse: 策略固定于播放器，避免一句话的路由受后续页面状态影响。
class ReadAloudPlayer(
    context: Context,
    private val policy: SpeechOutputPolicy = SpeechOutputPolicy.FOLLOW_SELECTION,
) {

    private val appContext = context.applicationContext
    private val system = TextToSpeechManager().also { it.init(appContext) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // nanoMuse: 片段、队列代际及引擎资源都由主线程持有。
    private val queue = Channel<Utterance>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var activeAttempt: PlaybackAttempt? = null
    private var trackedReply: TrackedReply? = null
    private var isShutdown = false

    /** 排队片段保留显式请求标志和回复内的偏移。 */
    private data class Utterance(val text: String, val requested: Boolean, val startOffset: Int? = null)

    /** 回复播放期间保存最近的进度和系统广播接收器。 */
    private class TrackedReply(val observer: ReplySpeechObserver, val length: Int, var position: Int) {
        var noisyReceiver: BroadcastReceiver? = null
    }

    /** 单段的引擎回调和资源归属于这次尝试，切换回复后仍可安全释放。 */
    private class PlaybackAttempt(val generation: Int, val utterance: Utterance, val reply: TrackedReply?) {
        val startOffset = utterance.startOffset ?: 0
        var position = startOffset
        var isSynthesizing = false
        var media: MediaPlayer? = null
        var isMediaPrepared = false
        var hasStartedMedia = false
        var didMediaFinishWhilePaused = false
        var mediaResult: CompletableDeferred<Boolean>? = null
        var systemResult: CompletableDeferred<SystemResult>? = null
        var audioFocus: AudioFocusRequest? = null
    }

    private enum class SystemResult { COMPLETED, FAILED, PAUSED }

    /**
     * [T-android-tts-broken-listener] Latched once the system engine misses a
     * completion callback. Some OEM engines speak fine but never deliver
     * UtteranceProgressListener events; without this every sentence waited out
     * its whole (>=10 s) budget and was then cut off mid-word.
     */
    @Volatile
    private var progressListenerBroken = false

    // nanoMuse: 只有当前代际的片段完成后才能扣减待播计数。
    private var pending = 0

    /** nanoMuse: bumped by [stop]; audio synthesised for an earlier generation is dropped, not played. */
    @Volatile
    private var generation = 0

    /**
     * [T-android-tts-player-registry] True when THIS player owns the capsule.
     *
     * Two players can be alive at once (the reply channel, and the selection
     * Read-Aloud player). Both used to write the shared
     * isSpeaking/isSynthesizing/activeModelLabel mirrors unconditionally, so a
     * background player's state flickered the capsule of the foreground one.
     * Only the registry's top may drive the UI.
     */
    private fun ownsCapsule(): Boolean = VoiceOutputState.isActivePlayer(this)

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    // nanoMuse: 暂停状态独立于自动朗读开关和当前是否发声。
    private val _isPaused = MutableStateFlow(false)
    /** 当前回复已暂停，可由用户继续。 */
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    /**
     * Rolling buffer for streaming input. Mirrors [TextToSpeechManager]'s own
     * buffer, but lives here so the sentence split happens BEFORE the routing
     * decision (each sentence is independently a provider or system utterance).
     */
    private val sentenceBuffer = StringBuilder()

    /**
     * [T-android-tts-stop-on-capture] Utterances parked by [suspendForCapture]
     * while the microphone is open, replayed by [resumeAfterCapture].
     *
     * Guarded by the same main-thread confinement the rest of this class
     * relies on (see the queue-state note on [stop]) — both entry points are
     * driven from the recognizer's state flow, which is collected on main.
     */
    // nanoMuse: 旧入口保留被搁置的手动请求，避免自动朗读关闭时丢失。
    private val heldForCapture = mutableListOf<Utterance>()

    /** 从打开麦克风前到识别回到空闲期间保持为真。 */
    @Volatile
    private var capturePaused = false

    private val linkPhrases by lazy {
        VoiceTextSanitizer.LinkPhrases(
            linkToHost = appContext.getString(R.string.voice_link_to_host),
            bareLink = appContext.getString(R.string.voice_bare_link),
        )
    }

    init {
        // [T-android-tts-capsule] Register as the active player so the global
        // capsule's mute/close/stop actions reach this instance, and mirror the
        // live speaking flag into the global state the capsule renders from.
        VoiceOutputState.init(appContext)
        VoiceOutputState.registerPlayer(this)
    }

    /**
     * Feed a chunk of streaming assistant output. Complete sentences are
     * enqueued as they appear so the first one starts speaking the moment its
     * terminator arrives, instead of waiting for the whole reply.
     */
    fun appendText(chunk: String) {
        if (chunk.isEmpty()) return
        sentenceBuffer.append(chunk)
        for (sentence in extractCompleteSentences(sentenceBuffer)) {
            enqueue(sentence)
            replyStarted = true
        }
        // nanoMuse: the first words of a reply go out at their first comma
        // instead of waiting for the full stop, so reading starts with the
        // first phrase. Later sentences keep the usual cut.
        if (!replyStarted) {
            firstClauseEnd(sentenceBuffer)?.let { end ->
                enqueue(sentenceBuffer.substring(0, end).trim())
                sentenceBuffer.delete(0, end)
                replyStarted = true
            }
        }
    }

    // nanoMuse: true once this reply has produced its first utterance; reset by stop().
    private var replyStarted = false

    // nanoMuse: the end of the first clause (after its pause mark) once it has a
    // few words, outside code and numbers; null while there is none yet.
    private fun firstClauseEnd(buffer: CharSequence): Int? {
        for (i in FIRST_CLAUSE_MIN_CHARS until buffer.length - 1) {
            val ch = buffer[i]
            if (ch == '`') return null
            if (ch in FIRST_CLAUSE_PAUSES && !SpeechSentenceSplitter.isIntraNumberSeparator(buffer, i)) return i + 1
        }
        return null
    }

    /** Emit the buffered tail (a fragment with no terminator). Call at stream end. */
    fun flush() {
        if (sentenceBuffer.isEmpty()) return
        // [T-android-tts-scope-align] Terminal extraction first (streaming =
        // false): a held-back unclosed code fence is dropped here rather than
        // spoken raw, and a trailing decimal look-ahead commits. Only the
        // genuine no-terminator remainder goes out as the tail unit.
        for (s in SpeechSentenceSplitter.extractCompleteSentences(sentenceBuffer, streaming = false)) {
            enqueue(s)
        }
        val tail = sentenceBuffer.toString().trim()
        sentenceBuffer.setLength(0)
        if (tail.isNotEmpty()) enqueue(tail)
    }

    /** Speak [text] as a single utterance, after stopping anything in flight. */
    fun speak(text: String) {
        stop()
        // nanoMuse: the person asked for this one, so the read-replies switch does not gate it.
        enqueue(text, requested = true)
    }

    // nanoMuse: a whole reply read on request, sentence by sentence, so the
    // first sentence plays while the rest wait; as one utterance a provider
    // voice would synthesise all of it before a word is heard.
    fun readAloud(text: String) {
        stop()
        val buffer = StringBuilder(text)
        val parts = SpeechSentenceSplitter.extractCompleteSentences(buffer, streaming = false) + buffer.toString().trim()
        parts.filter { it.isNotBlank() }.forEach { enqueue(it, requested = true) }
    }

    // nanoMuse: 回复进度坐标始终对应传入的全文，续播时不再清洗文本。
    /** 从清洗后全文的UTF-16偏移开始朗读，并持续报告进度。 */
    fun readResumable(text: String, startOffset: Int = 0, observer: ReplySpeechObserver) {
        if (isShutdown) return
        stop()
        val offset = text.safeSpeechOffset(startOffset)
        val segments = replySpeechSegments(text, offset)
        if (segments.isEmpty()) {
            observer.onCompleted()
            return
        }
        val reply = TrackedReply(observer, text.length, offset)
        trackedReply = reply
        registerNoisyReceiver(reply)
        segments.forEach { segment ->
            if (queue.trySend(Utterance(segment.text, requested = true, startOffset = segment.startOffset)).isSuccess) {
                pending++
            }
        }
        if (isCaptureActive()) interruptReply()
        publishPlayback()
        startWorker()
    }

    /** 暂停当前回复并保留排队片段及播放进度。 */
    fun pause() {
        // nanoMuse: 未跟踪的选区与旧队列沿用停止语义，静音不能漏掉这些入口。
        val reply = trackedReply ?: return stop()
        if (_isPaused.value) return
        _isPaused.value = true
        activeAttempt?.let { attempt ->
            val media = attempt.media
            if (media != null && attempt.hasStartedMedia) {
                runCatching { media.pause() }.onFailure { attempt.mediaResult?.complete(false) }
            }
            attempt.systemResult?.let { result ->
                system.stop()
                result.complete(SystemResult.PAUSED)
            }
            abandonAudioFocus(attempt)
        }
        publishPlayback()
        // nanoMuse: 界面、焦点及静音入口统一通知控制器，重复暂停不重复发事件。
        if (trackedReply === reply) reply.observer.onInterrupted()
    }

    /** 继续同一回复。麦克风使用期间保留暂停状态。 */
    fun resume(): Boolean {
        if (trackedReply == null || !_isPaused.value || isCaptureActive()) return false
        _isPaused.value = false
        publishPlayback()
        activeAttempt?.let { attempt ->
            if (attempt.didMediaFinishWhilePaused) {
                attempt.mediaResult?.complete(true)
            } else {
                startPreparedMedia(attempt)
            }
        }
        return true
    }

    private fun interruptReply() {
        if (trackedReply != null) pause()
    }

    private fun isCaptureActive(): Boolean =
        capturePaused || SpeechRecognitionManager.state.value != RecognitionState.IDLE

    /**
     * Speak [text] AFTER whatever is already queued, without interrupting it.
     *
     * [speak] stops playback first, which is right for a user-initiated "read
     * this" but wrong for an announcement that has to slot into a running
     * narration — a tool announcement must follow the sentence that preceded
     * the tool call and precede whatever the model says next. Mirrors iOS
     * `speakQueued` (AIChatViewModel+SSEStream), which exists for the same
     * reason.
     *
     * Goes through [enqueue], so it inherits the mute / mic-capture / sanitize
     * gating rather than re-deriving it.
     */
    fun speakQueued(text: String) {
        if (text.isBlank()) return
        enqueue(text)
    }

    private fun enqueue(raw: String, requested: Boolean = false) {
        // nanoMuse: 旧队列不插入正在跟踪的回复，避免打乱当前回复的偏移。
        if (isShutdown || trackedReply != null) return
        // [T-android-tts-capsule] Temporary mute suppresses NEW utterances too
        // (not only current playback) — matching iOS, where `canPlay =
        // isEnabled && !isMuted` gates production. Dropping here rather than at
        // playback keeps a long mute from piling up a backlog that would all
        // blurt out on un-mute.
        if (!requested && !VoiceOutputState.canPlay) return // nanoMuse: unless the person asked for it
        // [T-android-tts-scope-align] Mic-capture suppression, from iOS
        // canSpeakNow (feedDynamicTTS logs "DROP — read-replies off
        // (capturing)"): while the VAD/recognizer is actively capturing,
        // reply TTS must not play — the speaker feeds straight back into the
        // dictation mic (echo), and capture/playback also fight over the
        // audio route. iOS drops the text outright; mirrored here.
        if (isCaptureActive()) {
            AppLogger.info(TAG, "enqueue dropped — mic capturing")
            return
        }
        // Sanitize here, not at playback: a chunk that is pure Markdown (e.g. a
        // fenced code block) sanitizes to empty and must not occupy the queue.
        val clean = VoiceTextSanitizer.sanitize(raw, linkPhrases)
        if (clean.isBlank()) return
        enqueueClean(Utterance(clean, requested))
    }

    // nanoMuse: 回复保留当前片段，语音通话等旧入口保留原有自动恢复。
    /** 麦克风打开前暂停回复或搁置旧队列。 */
    fun suspendForCapture() {
        if (capturePaused) return
        capturePaused = true
        if (trackedReply != null) {
            interruptReply()
            return
        }
        while (true) {
            val utterance = queue.tryReceive().getOrNull() ?: break
            heldForCapture.add(utterance)
        }
        val tail = VoiceTextSanitizer.sanitize(sentenceBuffer.toString(), linkPhrases)
        sentenceBuffer.setLength(0)
        if (tail.isNotBlank()) heldForCapture.add(Utterance(tail, requested = false))
        resetPlayback()
    }

    /** 麦克风关闭后恢复旧队列，暂停的回复继续等待手动操作。 */
    fun resumeAfterCapture() {
        if (!capturePaused) return
        capturePaused = false
        val toSpeak = heldForCapture.toList()
        heldForCapture.clear()
        toSpeak.filter { it.requested || VoiceOutputState.canPlay }.forEach(::enqueueClean)
    }

    // nanoMuse: 停止会释放音频，但最后报告的回复进度仍可用于后续朗读。
    /** 停止当前播放，丢弃排队文本并通知回复进度的持有者。 */
    fun stop() {
        val reply = trackedReply
        trackedReply = null
        reply?.let(::unregisterNoisyReceiver)
        heldForCapture.clear()
        sentenceBuffer.setLength(0)
        replyStarted = false
        resetPlayback()
        reply?.observer?.onInterrupted()
    }

    /** 释放两个语音引擎以及队列资源。 */
    fun shutdown() {
        // nanoMuse: 关闭后拒绝新任务，旧回调只能清理自己的资源。
        if (isShutdown) return
        isShutdown = true
        stop()
        queue.close()
        scope.cancel()
        system.shutdown()
        // Deregister by identity: removing a mid-stack player leaves the rest
        // intact, and dropping the top hands the capsule back to the player
        // beneath (typically the reply channel) instead of orphaning it.
        VoiceOutputState.unregisterPlayer(this)
    }

    // nanoMuse: 停止旧协程时先撤销所有权，随后到达的回调不会影响下一次播放。
    private fun resetPlayback() {
        generation++
        val attempt = activeAttempt
        activeAttempt = null
        pending = 0
        while (queue.tryReceive().isSuccess) {
            // 清除旧代际尚未播放的片段。
        }
        val previousWorker = worker
        worker = null
        previousWorker?.cancel()
        attempt?.let(::releaseMedia)
        system.stop()
        _isPaused.value = false
        publishPlayback()
    }

    private fun enqueueClean(utterance: Utterance) {
        pending++
        if (!queue.trySend(utterance).isSuccess) pending--
        publishPlayback()
        startWorker()
    }

    private fun startWorker() {
        if (worker != null || isShutdown || pending == 0) return
        val workerGeneration = generation
        val job = scope.launch(start = CoroutineStart.LAZY) {
            for (utterance in queue) {
                if (generation != workerGeneration) break
                playUtterance(PlaybackAttempt(workerGeneration, utterance, trackedReply))
            }
        }
        worker = job
        job.start()
    }

    private fun isCurrent(attempt: PlaybackAttempt): Boolean =
        activeAttempt === attempt && generation == attempt.generation

    private suspend fun playUtterance(attempt: PlaybackAttempt) {
        activeAttempt = attempt
        _isPaused.first { !it }
        if (!isCurrent(attempt)) return
        attempt.reply?.let { reportPosition(it, attempt.position) }
        if (!isCurrent(attempt)) return
        val completed = try {
            speakOne(attempt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.error(TAG, "utterance failed: $error")
            false
        }
        if (!isCurrent(attempt)) return
        val reply = attempt.reply
        if (reply != null && !completed) {
            stop()
            return
        }
        _isPaused.first { !it }
        if (!isCurrent(attempt)) return
        activeAttempt = null
        pending--
        publishPlayback()
        if (reply == null || trackedReply !== reply) return
        val offset = if (pending == 0) reply.length else attempt.startOffset + attempt.utterance.text.length
        reportPosition(reply, offset)
        if (trackedReply === reply && pending == 0) {
            trackedReply = null
            unregisterNoisyReceiver(reply)
            reply.observer.onCompleted()
        }
    }

    private fun reportPosition(reply: TrackedReply, offset: Int) {
        if (trackedReply !== reply || offset < reply.position) return
        reply.position = offset
        reply.observer.onPosition(offset)
    }

    private fun publishPlayback() {
        val isPlaying = pending > 0 && !_isPaused.value
        _isSpeaking.value = isPlaying
        if (ownsCapsule()) {
            VoiceOutputState.isSpeaking.value = isPlaying
            VoiceOutputState.isSynthesizing.value = isPlaying && activeAttempt?.isSynthesizing == true
        }
    }

    // -- internals --

    // nanoMuse: 片段在两个引擎之间回退时沿用同一播放尝试。
    private suspend fun speakOne(attempt: PlaybackAttempt): Boolean {
        // nanoMuse: SYSTEM_ONLY连服务商查询都不执行，系统不可用时保留现有错误提示。
        val entry = policy.resolveProvider {
            try {
                (appContext as? MinisApp)?.providerRepository?.resolveVoiceOutputEntry()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        if (!isCurrent(attempt)) return false

        if (entry != null) {
            val (instance, modelEntry) = entry
            // [T-android-tts-capsule] Surface the ACTUALLY-synthesizing model
            // on the capsule's chip (falls back to the system label below when
            // this path fails over).
            if (ownsCapsule()) {
                VoiceOutputState.activeModelLabel.value =
                    modelEntry.model.displayName.ifBlank { modelEntry.model.id }
            }
            val ok = try {
                speakViaProvider(instance, modelEntry, attempt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.error(TAG, "provider TTS failed (model=${modelEntry.model.id}): $error")
                false
            }
            if (!isCurrent(attempt)) return false
            if (ok) return true
            if (attempt.hasStartedMedia && attempt.reply != null) return false
        }
        if (ownsCapsule()) VoiceOutputState.activeModelLabel.value = null // system engine
        val ok = speakViaSystem(attempt)
        if (!ok && isCurrent(attempt)) {
            // [T-android-tts-silent-blackhole] Terminal state: the provider path
            // did not produce audio AND the device speech engine is unusable.
            // iOS can't reach this (AVSpeechSynthesizer always exists), which is
            // why read-aloud "just works" there while Android could go silent
            // with no feedback at all — the reported OPPO symptom. Tell the user
            // once instead of swallowing it.
            notifySpeechUnavailable(providerConfigured = entry != null)
        }
        return ok
    }

    /** One-shot user-visible signal that read-aloud cannot produce sound. */
    private var unavailableNotified = false

    private fun notifySpeechUnavailable(providerConfigured: Boolean) {
        AppLogger.error(
            TAG,
            "read-aloud produced NO audio: providerConfigured=$providerConfigured " +
                "systemEngine=${if (system.initFailed) "init-failed" else "unavailable"}",
        )
        if (unavailableNotified) return
        unavailableNotified = true
        // The worker runs on Dispatchers.Main.immediate, so Toast is safe here.
        Toast.makeText(
            appContext,
            appContext.getString(R.string.read_aloud_unavailable),
            Toast.LENGTH_LONG,
        ).show()
    }

    // nanoMuse: 合成的结果、错误和加载指示都只归属发起请求的片段。
    private suspend fun speakViaProvider(
        instance: com.openminis.app.data.model.ProviderInstance,
        modelEntry: com.openminis.app.data.model.ModelEntry,
        attempt: PlaybackAttempt,
    ): Boolean {
        // [T-android-safemode-lateinit-crash-147] `?.` guards a null
        // Application but NOT an unassigned lateinit — the getter throws.
        // Read-aloud can be driven from a notification action with no
        // Activity, so gate on subsystemsReady() before touching a repository.
        // Each bail-out logs its reason: these gates used to return false
        // silently, which made "no sound" undiagnosable from a user device
        // (the daily log files showed nothing at all).
        val repo = (appContext as? MinisApp)
            ?.takeIf { it.subsystemsReady() }
            ?.providerRepository
            ?: return false.also { AppLogger.error(TAG, "provider TTS skipped: repository unavailable") }
        val apiKey = repo.loadApiKey(instance.id)
            ?: return false.also { AppLogger.error(TAG, "provider TTS skipped: no API key for ${instance.id}") }
        if (!isCurrent(attempt)) return false
        val voice = VoiceProviderFactory.make(instance, apiKey)
            ?: return false.also { AppLogger.error(TAG, "provider TTS skipped: no voice adapter for ${instance.providerType}/${instance.customBaseURL}") }
        if (!voice.supportsVoiceOutput) {
            AppLogger.error(TAG, "provider TTS skipped: ${voice.javaClass.simpleName} does not support output")
            return false
        }

        // [T-android-tts-capsule] Drives the capsule's rotating-arc loading
        // indicator while the network request is in flight (iOS
        // voicePlayer.isSynthesizing).
        attempt.isSynthesizing = true
        publishPlayback()
        val data = try {
            withContext(Dispatchers.IO) {
                voice.synthesize(
                    // The entry id doubles as the voice id — template voices carry
                    // the voice id as the model id (same convention QuickTestSheet
                    // relies on, iOS 0a52bdbf).
                    VoiceOutputRequest(
                        input = attempt.utterance.text,
                        model = modelEntry.model.id,
                        voice = modelEntry.model.id,
                    ),
                )
            }
        } finally {
            attempt.isSynthesizing = false
            if (isCurrent(attempt)) publishPlayback()
        }
        if (!isCurrent(attempt)) return false
        if (data.isEmpty()) {
            AppLogger.error(TAG, "provider TTS returned empty audio (model=${modelEntry.model.id})")
            return false
        }
        val played = playBytes(data, attempt)
        return played || attempt.reply == null
    }

    // nanoMuse: 各片段使用独立缓存。在写入、准备和播放之间均核对该尝试是否仍有效。
    private suspend fun playBytes(data: ByteArray, attempt: PlaybackAttempt): Boolean {
        val file = File(appContext.cacheDir, "readaloud_${UUID.randomUUID()}.audio")
        try {
            withContext(Dispatchers.IO) { file.writeBytes(data) }
            if (!isCurrent(attempt)) return false
            val media = MediaPlayer()
            val result = CompletableDeferred<Boolean>()
            attempt.media = media
            attempt.mediaResult = result
            prepareMedia(attempt, media, file, result)
            return result.await()
        } finally {
            releaseMedia(attempt)
            file.delete()
        }
    }

    private fun prepareMedia(
        attempt: PlaybackAttempt,
        media: MediaPlayer,
        file: File,
        result: CompletableDeferred<Boolean>,
    ) {
        media.setAudioAttributes(playbackAttributes)
        media.setDataSource(file.absolutePath)
        media.setOnCompletionListener {
            if (isCurrent(attempt) && attempt.media === media) {
                if (_isPaused.value) attempt.didMediaFinishWhilePaused = true else result.complete(true)
            }
        }
        media.setOnErrorListener { _, what, extra ->
            if (isCurrent(attempt) && attempt.media === media) {
                AppLogger.error(TAG, "MediaPlayer error what=$what extra=$extra")
                result.complete(false)
            }
            true
        }
        media.setOnPreparedListener {
            if (isCurrent(attempt) && attempt.media === media) {
                attempt.isMediaPrepared = true
                startPreparedMedia(attempt)
            }
        }
        media.prepareAsync()
    }

    private fun startPreparedMedia(attempt: PlaybackAttempt) {
        val media = attempt.media ?: return
        if (!isCurrent(attempt) || !attempt.isMediaPrepared || _isPaused.value || !requestAudioFocus(attempt)) return
        if (!isCurrent(attempt) || _isPaused.value || attempt.media !== media) return
        try {
            media.start()
        } catch (error: Exception) {
            AppLogger.error(TAG, "MediaPlayer start failed: $error")
            attempt.mediaResult?.complete(false)
            return
        }
        if (!attempt.hasStartedMedia) applyMediaSpeed(media)
        attempt.hasStartedMedia = true
    }

    private fun applyMediaSpeed(media: MediaPlayer) {
        val speed = VoiceOutputState.speed.value
        if (speed == 1.0f) return
        // 某些系统在start之前设置倍速会失败，倍速失败时继续正常播放。
        runCatching { media.playbackParams = media.playbackParams.setSpeed(speed) }.onFailure {
            AppLogger.error(TAG, "playback speed $speed rejected: $it")
        }
    }

    private fun releaseMedia(attempt: PlaybackAttempt) {
        val media = attempt.media
        attempt.media = null
        attempt.mediaResult = null
        media?.let { runCatching { it.release() } }
        abandonAudioFocus(attempt)
    }

    // -- audio focus [T-android-tts-silent-blackhole] --

    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val playbackAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    // nanoMuse: 失焦回调仅能暂停仍持有当前焦点请求的回复。
    private fun requestAudioFocus(attempt: PlaybackAttempt): Boolean {
        if (attempt.audioFocus != null) return true
        val builder = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(playbackAttributes)
        lateinit var request: AudioFocusRequest
        if (attempt.reply != null) {
            builder.setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener { change ->
                    scope.launch {
                        if (isCurrent(attempt) && attempt.audioFocus === request && change < 0) interruptReply()
                    }
                }
        }
        request = builder.build()
        attempt.audioFocus = request
        val granted = runCatching { audioManager.requestAudioFocus(request) }.getOrElse {
            AppLogger.error(TAG, "audio focus request failed: $it")
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        if (granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return true
        AppLogger.info(TAG, "audio focus not granted ($granted)")
        abandonAudioFocus(attempt)
        if (attempt.reply == null) return true
        interruptReply()
        return false
    }

    private fun abandonAudioFocus(attempt: PlaybackAttempt) {
        val request = attempt.audioFocus ?: return
        attempt.audioFocus = null
        runCatching { audioManager.abandonAudioFocusRequest(request) }
            .onFailure { AppLogger.error(TAG, "abandoning audio focus failed: $it") }
    }

    private fun registerNoisyReceiver(reply: TrackedReply) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (trackedReply === reply && intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    interruptReply()
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            reply.noisyReceiver = receiver
        }.onFailure { AppLogger.error(TAG, "audio route listener registration failed: $it") }
    }

    private fun unregisterNoisyReceiver(reply: TrackedReply) {
        val receiver = reply.noisyReceiver ?: return
        reply.noisyReceiver = null
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    /**
     * Speak via the on-device engine and wait for it to finish, so the queue
     * stays ordered. [TextToSpeechManager.isSpeaking] flips false on the last
     * utterance's onDone.
     *
     * @return false when the engine is unusable (init failed / never bound) —
     *   the caller surfaces that instead of pretending the sentence was spoken.
     */
    private suspend fun speakViaSystem(attempt: PlaybackAttempt): Boolean {
        // [T-android-tts-silent-blackhole] Engine binding is async; speaking
        // before it settles used to drop the text on the floor. Wait (bounded)
        // for a verdict first.
        if (!system.awaitReady()) return false
        // nanoMuse: 等待系统引擎时可能暂停、停止或切换回复。
        _isPaused.first { !it }
        if (!isCurrent(attempt)) return false
        // [T-android-tts-capsule] Apply the capsule's speed each utterance —
        // the property setter forwards to tts.setSpeechRate, so mid-reply
        // speed changes take effect from the next sentence.
        system.speechRate = VoiceOutputState.speed.value
        // [T-android-system-voice-catalog] Apply the picked system voice (null
        // = engine default / auto language), and surface its label on the
        // capsule chip — matching iOS, whose chip shows "Tingting (Chinese)"
        // rather than a generic "System TTS" once a voice is chosen.
        system.preferredVoiceName = VoiceOutputState.systemVoiceName.value
        if (ownsCapsule()) {
            VoiceOutputState.activeModelLabel.value = VoiceOutputState.systemVoiceLabel.value
        }
        if (attempt.reply != null) return speakViaSystemTracked(attempt, attempt.reply)
        return speakViaSystemLegacy(attempt.utterance.text)
    }

    // nanoMuse: 已跟踪的片段只由引擎完成事件推进，暂停后提交带新ID的剩余文本。
    private suspend fun speakViaSystemTracked(attempt: PlaybackAttempt, reply: TrackedReply): Boolean {
        val text = attempt.utterance.text
        while (isCurrent(attempt)) {
            _isPaused.first { !it }
            if (!isCurrent(attempt)) return false
            if (!requestAudioFocus(attempt) || _isPaused.value) continue
            if (!isCurrent(attempt)) return false
            val localOffset = attempt.position - attempt.startOffset
            val remaining = text.substring(localOffset)
            val result = CompletableDeferred<SystemResult>()
            attempt.systemResult = result
            try {
                if (!submitTrackedSpeech(attempt, reply, remaining, result)) return false
                val ended = withTimeoutOrNull(systemCompletionBudget(remaining)) { result.await() }
                if (ended != SystemResult.PAUSED) return ended == SystemResult.COMPLETED
            } finally {
                attempt.systemResult = null
                abandonAudioFocus(attempt)
            }
        }
        return false
    }

    private fun submitTrackedSpeech(
        attempt: PlaybackAttempt,
        reply: TrackedReply,
        remaining: String,
        result: CompletableDeferred<SystemResult>,
    ): Boolean {
        val baseOffset = attempt.position
        return system.speakTracked(
            remaining,
            onRangeStart = { offset ->
                if (isCurrent(attempt) && attempt.systemResult === result && !_isPaused.value) {
                    val absoluteOffset = baseOffset + remaining.safeSpeechOffset(offset)
                    if (absoluteOffset > attempt.position) {
                        attempt.position = absoluteOffset
                        reportPosition(reply, absoluteOffset)
                    }
                }
            },
            onFinished = { completed ->
                result.complete(if (completed) SystemResult.COMPLETED else SystemResult.FAILED)
            },
        )
    }

    private fun systemCompletionBudget(text: String): Long =
        (text.length * 600L + 10_000L).coerceAtMost(180_000L)

    private suspend fun speakViaSystemLegacy(text: String): Boolean {
        system.speak(text)
        // [T-android-tts-rom-compat] speak() may have been REJECTED by the
        // engine (missing language data on AOSP/OEM engines) — the manager
        // clears isSpeaking in that case, so the loop below exits immediately
        // and we report failure instead of pretending the text was spoken.
        if (!system.isSpeaking.value) return false
        // Poll rather than plumb a callback through: utterances are short and
        // this keeps TextToSpeechManager's public surface unchanged.
        //
        // [T-android-tts-rom-compat] BOUNDED. Some OEM engines accept the
        // utterance but never deliver UtteranceProgressListener callbacks
        // (fragmented listener support), which left this loop spinning forever
        // and wedged the whole read-aloud queue. Budget scales with length —
        // generous enough for 0.5× zh speech — and on expiry we log and move
        // on rather than freeze the worker for the rest of the process.
        // [T-android-tts-broken-listener] Once this engine has proved its
        // progress listener never fires, stop paying the budget on EVERY
        // sentence. Estimate the duration instead and let the utterance run to
        // completion — crucially without stop(), which is what used to cut
        // words in half.
        if (progressListenerBroken) {
            kotlinx.coroutines.delay(estimatedSpeechMs(text))
            return true
        }
        val budgetMs = systemCompletionBudget(text)
        val deadline = System.currentTimeMillis() + budgetMs
        var timedOut = false
        while (system.isSpeaking.value) {
            if (System.currentTimeMillis() > deadline) {
                AppLogger.error(
                    TAG,
                    "system TTS completion never reported (len=${text.length}, " +
                        "waited ${budgetMs}ms) — engine's progress listener is broken; moving on",
                )
                timedOut = true
                break
            }
            kotlinx.coroutines.delay(POLL_MS)
        }
        if (timedOut) {
            // Do NOT system.stop() here. The engine is very likely still
            // speaking correctly — only its CALLBACKS are broken — so stopping
            // truncates the sentence mid-word. The next utterance uses
            // QUEUE_FLUSH anyway, so ordering is preserved without it.
            //
            // Report failure so the "read-aloud unavailable" path runs ONCE,
            // and latch the flag so subsequent sentences take the estimated
            // -duration path above instead of burning >=10 s of dead air each.
            progressListenerBroken = true
            return false
        }
        return true
    }

    /**
     * Rough utterance duration for the broken-listener path. Deliberately on
     * the short side of real speech: overlapping slightly is far less bad than
     * the multi-second dead air the full budget produced.
     */
    private fun estimatedSpeechMs(text: String): Long =
        (text.length * 90L + 400L).coerceIn(600L, 30_000L)

    /**
     * [T-android-tts-intranumber-guard] Delegates to the shared
     * [SpeechSentenceSplitter] so this path and [TextToSpeechManager] apply the
     * same terminator set AND the same intra-number guards ("3.14" is never cut
     * into "3." + "14").
     */
    private fun extractCompleteSentences(buffer: StringBuilder): List<String> =
        SpeechSentenceSplitter.extractCompleteSentences(buffer)

    companion object {
        private const val TAG = "ReadAloud"
        private const val POLL_MS = 80L

        // nanoMuse: the first clause of a reply needs this many characters before its pause mark counts.
        private const val FIRST_CLAUSE_MIN_CHARS = 4
        private val FIRST_CLAUSE_PAUSES = charArrayOf('，', ',', '、', '：', ':', '；', ';').toSet()
    }
}
