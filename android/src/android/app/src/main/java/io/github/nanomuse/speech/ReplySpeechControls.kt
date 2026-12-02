package io.github.nanomuse.speech

import com.openminis.app.speech.ReadAloudPlayer
import com.openminis.app.speech.VoiceOutputState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 胶囊展示的回复状态，progress表示正文位置而非音频时长。 */
data class ReplySpeechControlState(val status: ReplySpeechStatus, val progress: Float)

/** 将胶囊操作交给实际占用输出的回复控制器，选区朗读不会误控旧回复。 */
object ReplySpeechControls {
    private data class Registration(
        val owner: Any,
        val snapshot: () -> ReplySpeechControlState?,
        val toggle: () -> Unit,
        val restart: () -> Unit,
    )

    private val registrations = mutableMapOf<ReadAloudPlayer, Registration>()
    private val mutableState = MutableStateFlow<ReplySpeechControlState?>(null)
    val state: StateFlow<ReplySpeechControlState?> = mutableState.asStateFlow()

    /** 注册一个回复播放器，每次读取状态时仍核对全局实际输出所有者。 */
    fun bind(
        owner: Any,
        player: ReadAloudPlayer,
        snapshot: () -> ReplySpeechControlState?,
        toggle: () -> Unit,
        restart: () -> Unit,
    ) {
        registrations[player] = Registration(owner, snapshot, toggle, restart)
        refresh()
    }

    /** 页面释放后删除闭包引用，避免持有已关闭的聊天和正文。 */
    fun unbind(owner: Any) {
        registrations.entries.removeAll { it.value.owner === owner }
        refresh()
    }

    /** 输出所有者或进度发生变化时刷新胶囊。 */
    fun refresh() {
        mutableState.value = registrations[VoiceOutputState.activePlayer]?.snapshot?.invoke()
    }

    /** 暂停当前回复，或恢复用户已暂停的回复。 */
    fun toggle() {
        registrations[VoiceOutputState.activePlayer]?.toggle?.invoke()
        refresh()
    }

    /** 用户明确要求时从头朗读当前回复。 */
    fun restart() {
        registrations[VoiceOutputState.activePlayer]?.restart?.invoke()
        refresh()
    }
}
