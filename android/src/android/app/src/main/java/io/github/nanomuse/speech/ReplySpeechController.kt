package io.github.nanomuse.speech

/** 已确定归属和稳定正文的单条朗读请求。 */
data class ReplySpeechRequest(val key: ReplySpeechKey, val messageId: String, val text: String)

/** 播放器与进度控制器之间的边界，所有调用和回调使用同一线程。 */
interface ReplySpeechEngine {
    val isPaused: Boolean
    /** 从正文偏移开始播放，进度仍以完整正文为坐标。 */
    fun play(text: String, startOffset: Int, observer: ReplySpeechObserver)
    /** 保留可恢复的音频实例和最后确认的位置。 */
    fun pause()
    /** 恢复保留的音频，实例已失效时返回false。 */
    fun resume(): Boolean
    /** 放弃音频实例。位置由控制器在调用前保存。 */
    fun stop()
}

/** 协调一条正在朗读的回复，其余历史进度从共享书签存储读取。 */
class ReplySpeechController(
    private val storage: ReplySpeechBookmarkStorage,
    private val onChanged: () -> Unit = {},
    private val onCheckpoint: (Boolean) -> Unit = {},
) {
    private class Binding(
        val request: ReplySpeechRequest,
        val engine: ReplySpeechEngine,
        val session: ReplySpeechSession,
        var playback: ReplySpeechSession.Playback?,
    )

    private var binding: Binding? = null
    private var isReleased = false

    /** 当前音频对应的回复，暂停时继续保留。 */
    val currentRequest: ReplySpeechRequest? get() = binding?.request

    /** 优先使用正在播放的状态；暂停后允许另一页面更新共享书签。 */
    fun status(request: ReplySpeechRequest): ReplySpeechStatus = sessionFor(request).status

    /** 返回已经确认的位置，不能把预计时长当作已读进度。 */
    fun offset(request: ReplySpeechRequest): Int = sessionFor(request).offset

    /** 开始、继续或显式重播，切换回复前保存上一条进度。 */
    fun read(request: ReplySpeechRequest, engine: ReplySpeechEngine, restart: Boolean = false) {
        if (isReleased) return
        val previous = binding
        if (!restart && previous?.request?.key == request.key &&
            previous.session.status == ReplySpeechStatus.PLAYING) return
        if (!restart && canResume(previous, request, engine)) {
            val current = requireNotNull(previous)
            current.playback = current.session.start()
            if (engine.resume()) {
                save(current, force = true)
                return
            }
            current.session.pause()
            current.playback = null
        }
        replace(request, engine, restart)
    }

    /** 暂停并立即安排保存，播放器同步提供的最后位置仍可被接收。 */
    fun pause() {
        val current = binding ?: return
        if (current.session.status != ReplySpeechStatus.PLAYING) return
        current.engine.pause()
        interrupt(current)
    }

    /** 页面销毁时先保存再释放，后到的回调不能再写进度。 */
    fun release() {
        if (isReleased) return
        pause()
        val previous = binding
        binding = null
        isReleased = true
        previous?.engine?.stop()
        onCheckpoint(true)
        onChanged()
    }

    private fun sessionFor(request: ReplySpeechRequest): ReplySpeechSession {
        val current = binding
        if (current?.request?.key == request.key && current.session.status == ReplySpeechStatus.PLAYING) {
            return current.session
        }
        return ReplySpeechSession(request.text, storage.read(request.key))
    }

    private fun canResume(previous: Binding?, request: ReplySpeechRequest, engine: ReplySpeechEngine): Boolean =
        previous != null && previous.request.key == request.key && previous.engine === engine &&
            previous.session.status == ReplySpeechStatus.PAUSED && engine.isPaused &&
            storage.read(request.key) == previous.session.bookmark

    private fun replace(request: ReplySpeechRequest, engine: ReplySpeechEngine, restart: Boolean) {
        pause()
        val previous = binding
        binding = null
        previous?.engine?.stop()
        val session = ReplySpeechSession(request.text, storage.read(request.key))
        val playback = session.start(restart) ?: return
        val current = Binding(request, engine, session, playback)
        binding = current
        save(current, force = true)
        engine.play(request.text, playback.offset, observer(current))
    }

    private fun observer(current: Binding) = object : ReplySpeechObserver {
        override fun onPosition(offset: Int) {
            val playback = current.playback ?: return
            if (binding !== current || !current.session.recordProgress(playback, offset)) return
            save(current, force = false)
        }

        override fun onCompleted() {
            val playback = current.playback ?: return
            if (binding !== current || !current.session.complete(playback)) return
            current.playback = null
            save(current, force = true)
        }

        override fun onInterrupted() = interrupt(current)
    }

    private fun interrupt(current: Binding) {
        val playback = current.playback ?: return
        if (binding !== current || !current.session.pause(playback)) return
        current.playback = null
        save(current, force = true)
    }

    private fun save(current: Binding, force: Boolean) {
        storage.write(current.request.key, current.session.bookmark)
        onCheckpoint(force)
        onChanged()
    }
}
