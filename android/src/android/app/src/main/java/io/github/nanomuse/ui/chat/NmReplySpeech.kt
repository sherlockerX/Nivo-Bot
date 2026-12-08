package io.github.nanomuse.ui.chat

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.openminis.app.speech.ReadAloudPlayer
import com.openminis.app.speech.VoiceOutputState
import com.openminis.app.speech.VoiceTextSanitizer
import com.openminis.app.R
import com.openminis.app.ui.chat.ChatMessage
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.chat.voice.VoiceModePrefs
import io.github.nanomuse.speech.CoachSpeechRouting
import io.github.nanomuse.speech.SpeechOutputPolicy
import io.github.nanomuse.speech.isCoachToolName
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.speech.AndroidReplySpeechBookmarks
import io.github.nanomuse.speech.ReplySpeechContent
import io.github.nanomuse.speech.ReplySpeechController
import io.github.nanomuse.speech.ReplySpeechControls
import io.github.nanomuse.speech.ReplySpeechControlState
import io.github.nanomuse.speech.ReplySpeechEngine
import io.github.nanomuse.speech.ReplySpeechKey
import io.github.nanomuse.speech.ReplySpeechObserver
import io.github.nanomuse.speech.ReplySpeechRequest
import io.github.nanomuse.speech.ReplySpeechStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** 聊天页面仅在收到最终答复或手动点击时朗读，同一时刻只播放一条回复。 */
@Stable
class NmReplySpeech(context: Context, private val sessionId: String) {
    /** 专题身份约束整段会话，普通教学和历史选区同样只使用系统语音。 */
    internal var systemOnlyConversation: Boolean = false
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ownerKey = AccountData.key(appContext)
    private val accountEpoch = AccountData.epoch.value
    private val bookmarks = AndroidReplySpeechBookmarks.get(appContext)
    private val mutableSpeaking = MutableStateFlow(false)
    private val mutableRevision = MutableStateFlow(0L)
    private val phrases = VoiceTextSanitizer.LinkPhrases(
        linkToHost = appContext.getString(R.string.voice_link_to_host),
        bareLink = appContext.getString(R.string.voice_bare_link),
    )
    private var player by mutableStateOf<ReadAloudPlayer?>(null)
    // 每种路由各留一个播放器：教练回复和普通回复交替朗读时不必每次销毁重建、重新绑定语音引擎。
    private val players = mutableMapOf<SpeechOutputPolicy, ReadAloudPlayer>()
    private val engines = mutableMapOf<ReadAloudPlayer, ReplySpeechEngine>()
    private val requests = LinkedHashMap<Triple<String, String, String>, ReplySpeechRequest>(16, 0.75f, true)
    private val routing = CoachSpeechRouting()
    private var pendingRead: Job? = null
    private var isReleased = false
    private val controller = ReplySpeechController(
        bookmarks,
        onChanged = ::publish,
        onCheckpoint = { force -> if (force) bookmarks.flush() },
    )

    init {
        scope.launch { bookmarks.revision.collect { publish() } }
    }

    /** 当前朗读的消息，暂停后仍保留身份。 */
    var readingId by mutableStateOf<String?>(null)
        private set

    /** 当前是否有正在播放或排队的正文。 */
    val speaking: StateFlow<Boolean> = mutableSpeaking

    /** 操作行按需刷新书签，避免每次组合读取磁盘。 */
    val revision: StateFlow<Long> = mutableRevision

    private fun obtain(policy: SpeechOutputPolicy): ReadAloudPlayer =
        // 切换来源时由 read() 停止原来的播放器并把当前实例登记到顶层，胶囊和音频输出始终由当前实例持有。
        players.getOrPut(policy) { ReadAloudPlayer(appContext, policy = policy) }.also { player = it }

    /** 记录教练答复的来源约束，即使当时关闭了自动朗读也适用于手动重读。 */
    internal fun rememberRouting(messageId: String, systemOnly: Boolean) {
        routing.remember(messageId, systemOnly)
    }

    /** 选中文字与整条答复共用消息路由，跨消息选区也保留教练约束。 */
    internal fun selectionPolicy(messageIds: List<String>, orderedMessageIds: List<String>): SpeechOutputPolicy =
        if (systemOnlyConversation) SpeechOutputPolicy.SYSTEM_ONLY
        else routing.policyForSelection(messageIds, orderedMessageIds)

    /** 查询该回复自己的状态，正文变化会形成新的进度键。 */
    fun status(messageId: String, text: String, bookmarkMessageId: String = messageId): ReplySpeechStatus =
        controller.status(request(messageId, text, bookmarkMessageId))

    /** 返回正文位置比例，不能用作预计音频时间。 */
    fun progress(messageId: String, text: String, bookmarkMessageId: String = messageId): Float =
        progress(request(messageId, text, bookmarkMessageId))

    /** 首次朗读或接着上次位置继续，教练答复始终使用系统语音。 */
    fun read(messageId: String, text: String, systemOnly: Boolean = false, bookmarkMessageId: String = messageId) {
        play(request(messageId, text, bookmarkMessageId), systemOnly, restart = false)
    }

    /** 用户明确点击从头朗读才清除当前回复的续播位置。 */
    fun restart(messageId: String, text: String, systemOnly: Boolean = false, bookmarkMessageId: String = messageId) {
        play(request(messageId, text, bookmarkMessageId), systemOnly, restart = true)
    }

    /** 暂停当前朗读，并保存最新位置供同页或下次打开时继续。 */
    fun pause() {
        pendingRead?.cancel()
        pendingRead = null
        controller.pause()
        bookmarks.flush()
    }

    /** 兼容输入、新回合及页面隐藏的既有停止入口，统一保留续播位置。 */
    fun stop() = pause()

    /** 页面离开时释放当前播放器和路由索引。 */
    fun shutdown() {
        if (isReleased) return
        pause()
        isReleased = true
        controller.release()
        ReplySpeechControls.unbind(this)
        players.values.forEach { it.shutdown() }
        players.clear()
        engines.clear()
        requests.clear()
        player = null
        readingId = null
        routing.clear()
        scope.cancel()
    }

    private fun request(messageId: String, text: String, bookmarkMessageId: String): ReplySpeechRequest {
        val cacheKey = Triple(messageId, text, bookmarkMessageId)
        return requests.getOrPut(cacheKey) {
            val prepared = ReplySpeechContent.prepare(text, phrases)
            ReplySpeechRequest(
                ReplySpeechKey.create(ownerKey, sessionId, bookmarkMessageId.substringBefore('#'), prepared),
                messageId, prepared,
            )
        }.also {
            if (requests.size > MAX_CACHED_REQUESTS) requests.remove(requests.keys.first())
        }
    }

    private fun play(request: ReplySpeechRequest, systemOnly: Boolean, restart: Boolean) {
        if (isReleased || request.text.isBlank()) return
        pendingRead?.cancel()
        pendingRead = scope.launch {
            bookmarks.awaitLoaded()
            if (isReleased || AccountData.epoch.value != accountEpoch) return@launch
            if (!restart && controller.status(request) == ReplySpeechStatus.COMPLETED) return@launch
            val policy = routing.policyFor(request.messageId, systemOnly || systemOnlyConversation)
            val previous = VoiceOutputState.activePlayer
            previous?.takeIf { it !== players[policy] }?.pause()
            val selected = obtain(policy)
            VoiceOutputState.registerPlayer(selected)
            VoiceOutputState.setMuted(false)
            readingId = request.messageId
            bindControls(selected)
            val engine = engines.getOrPut(selected) { ReplyPlayerEngine(selected) }
            controller.read(request, engine, restart)
        }
    }

    private fun bindControls(selected: ReadAloudPlayer) {
        ReplySpeechControls.bind(this, selected, snapshot = {
            val request = controller.currentRequest
            val status = request?.let(controller::status)
            if (selected !== player || request == null ||
                status !in listOf(ReplySpeechStatus.PLAYING, ReplySpeechStatus.PAUSED)) null
            else ReplySpeechControlState(requireNotNull(status), progress(request))
        }, toggle = {
            controller.currentRequest?.let { request ->
                if (controller.status(request) == ReplySpeechStatus.PLAYING) pause()
                else play(request, systemOnly = false, restart = false)
            }
        }, restart = {
            controller.currentRequest?.let { play(it, systemOnly = false, restart = true) }
        })
    }

    private fun progress(request: ReplySpeechRequest): Float =
        if (request.text.isEmpty()) 0f else (controller.offset(request).toFloat() / request.text.length).coerceIn(0f, 1f)

    private fun publish() {
        mutableSpeaking.value = controller.currentRequest?.let(controller::status) == ReplySpeechStatus.PLAYING
        mutableRevision.value++
        ReplySpeechControls.refresh()
    }

    private class ReplyPlayerEngine(private val player: ReadAloudPlayer) : ReplySpeechEngine {
        override val isPaused: Boolean get() = player.isPaused.value
        override fun play(text: String, startOffset: Int, observer: ReplySpeechObserver) =
            player.readResumable(text, startOffset, observer)
        override fun pause() = player.pause()
        override fun resume(): Boolean = player.resume()
        override fun stop() = player.stop()
    }

    private companion object {
        const val MAX_CACHED_REQUESTS = 64
    }
}

/** 为页面延迟创建朗读控制器，并在页面销毁时释放语音资源。 */
@Composable
fun rememberNmReplySpeech(sessionId: String, systemOnlyConversation: Boolean = false): NmReplySpeech {
    val context = LocalContext.current
    val epoch by AccountData.epoch.collectAsState()
    val speech = remember(context, sessionId, epoch) {
        VoiceOutputState.init(context)
        NmReplySpeech(context, sessionId)
    }
    speech.systemOnlyConversation = systemOnlyConversation
    DisposableEffect(speech) { onDispose { speech.shutdown() } }
    return speech
}

/**
 * The answer in a reply: the words after its last step (a tool call), so "let me look that up"
 * before a search is not the answer; all of the words when there was no step. Thinking is
 * never part of it.
 */
internal fun answerText(blocks: List<com.openminis.app.ui.chat.AssistantBlock>, content: String): String {
    val lastStep = blocks.indexOfLast { it.kind == "tool_use" }
    if (lastStep < 0 && blocks.none { it.kind == "text" }) return content
    return blocks.drop(lastStep + 1).filter { it.kind == "text" && it.content.isNotEmpty() }.joinToString("\n\n") { it.content }
}

/** 普通聊天仅消费本轮的最终答复事件，工具、思考和失败的部分回复不会进入播放器。 */
@Composable
fun NmReadRepliesAloud(speech: NmReplySpeech, viewModel: ChatViewModel, messages: List<ChatMessage>,
    isVisible: Boolean = true, systemOnlyConversation: Boolean = false) {
    speech.systemOnlyConversation = systemOnlyConversation
    val currentSystemOnly by rememberUpdatedState(systemOnlyConversation)
    val enabled by VoiceOutputState.isEnabled.collectAsState()
    val muted by VoiceOutputState.isMuted.collectAsState()
    val editing by viewModel.editingMessageId.collectAsState()
    val active = isVisible && enabled && !muted && !(VoiceModePrefs.isVoiceActive && editing == null)
    val currentActive by rememberUpdatedState(active)
    DisposableEffect(viewModel, speech) {
        onDispose { speech.shutdown() }
    }
    LaunchedEffect(speech, isVisible, muted, editing) {
        if (!isVisible || muted || editing != null) speech.pause()
    }
    LaunchedEffect(viewModel, speech) {
        viewModel.inputText.drop(1).collect { speech.stop() }
    }
    LaunchedEffect(viewModel, speech) {
        viewModel.isStreaming.collect { isStreaming -> if (isStreaming) speech.stop() }
    }
    LaunchedEffect(speech, messages, systemOnlyConversation) {
        messages.filter { reply ->
            reply.role == "assistant" && (systemOnlyConversation || reply.toolBlocks.any { block ->
                block.kind == "tool_use" && isCoachToolName(block.toolName)
            })
        }.forEach { reply ->
            // 合并气泡和单条数据库消息共用策略，重新载入历史后仍使用系统语音。
            (reply.sourceDbIds + reply.id).forEach { messageId ->
                speech.rememberRouting(messageId, systemOnly = true)
            }
        }
    }
    LaunchedEffect(viewModel, speech) {
        viewModel.finalReplies.collect { answer ->
            speech.rememberRouting(answer.messageId, answer.systemOnly || currentSystemOnly)
            if (!currentActive) return@collect
            VoiceModePrefs.lastSpokenAssistantKey = answer.messageId.hashCode()
            speech.read(answer.messageId, answer.text, systemOnly = answer.systemOnly || currentSystemOnly,
                bookmarkMessageId = answer.persistedMessageId ?: answer.messageId)
        }
    }
}
