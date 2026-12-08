package io.github.nanomuse.hands

import android.content.Context
import io.github.nanomuse.hands.vscreen.ScreenForegroundService
import io.github.nanomuse.hands.vscreen.ScreenRuntime
import io.github.nanomuse.hands.vscreen.ScreenStartToken
import java.util.concurrent.Executors

/** 原手机操作的异步运行宿主，工具返回后仍能在同一聊天中澄清和继续。 */
object HandsRuns {
    private val executor = Executors.newSingleThreadExecutor { action -> Thread(action, "nivo-hands-run").apply { isDaemon = true } }
    private val controls = Executors.newSingleThreadExecutor { action -> Thread(action, "nivo-hands-control").apply { isDaemon = true } }
    @Volatile private var activeRun: RunOwner? = null

    /** 活跃归属独立于UI快照，账号迁移清空快照后仍可取消同一操作器。 */
    private class RunOwner(val runId: String, val sessionId: String, val operator: HandsOperator)

    /** 接受任务与启动回执分离，不能把已经启动报告为已经完成。 */
    fun start(context: Context, options: HandsOperator.Options, validateOrigin: () -> Unit): String {
        val sessionId = requireNotNull(options.sessionId?.takeIf { it.isNotBlank() }) { "SCREEN_CALL_UNTRUSTED" }
        val token = ScreenRuntime.reserveTask(context, sessionId, options.runId, validateOrigin)
        var owner: RunOwner? = null
        var isSubmitted = false
        try {
            ScreenRuntime.withStart(token) {
                val next = RunOwner(options.runId, sessionId, HandsOperator(context.applicationContext))
                check(Hands.claim()) { "BUSY" }
                owner = next
                activeRun = next
                Hands.current = next.operator
                HandsTaskState.begin(options.runId, sessionId)
            }
            ScreenRuntime.prepareTask(token)
            ScreenRuntime.startForeground(context, token)
            val accepted = requireNotNull(owner)
            ScreenRuntime.withStart(token) {
                executor.execute { execute(context, options, accepted, token) }
                isSubmitted = true
            }
            return options.runId
        } finally {
            if (!isSubmitted) {
                try {
                    ScreenRuntime.release(options.runId)
                } finally {
                    HandsTaskState.stopped(options.runId)
                    owner?.let(::clearOwner)
                    ScreenForegroundService.stop(context, options.runId)
                    ScreenRuntime.finishStart(token)
                }
            }
        }
    }

    /** 真实UI和已认证工具均需指定runId，旧按钮不影响新任务。 */
    fun control(runId: String, action: String, answer: String? = null) {
        check(activeRun?.runId == runId && Hands.active.value) { "RUN_NOT_ACTIVE" }
        require(action in setOf("pause", "resume", "takeover", "stop")) { "INVALID_ACTION" }
        if (action == "stop") {
            stop(runId)
            return
        }
        controls.execute {
            val owner = activeRun?.takeIf { it.runId == runId } ?: return@execute
            runCatching {
                when (action) {
                    "pause" -> owner.operator.requestPause()
                    "resume" -> owner.operator.requestResume(answer)
                    "takeover" -> owner.operator.requestTakeOver()
                }
            }.onFailure { problem ->
                HandsTaskState.snapshot.value?.takeIf { it.runId == runId }?.let {
                    HandsTaskState.publish(runId, it.sessionId, "paused", it.step, problem.message ?: "CONTROL_FAILED", it.question)
                }
            }
        }
    }

    /** 停止先使启动占位和本地输入失效，不依赖可能尚未发布或已清空的UI。 */
    fun stop(runId: String, reason: String = "stopped from the app") {
        ScreenRuntime.cancelStart(runId)
        activeRun?.takeIf { it.runId == runId }?.let {
            HandsTaskState.stopped(runId)
            it.operator.requestStop(reason)
        }
        ScreenRuntime.releaseAsync(runId)
    }

    /** 账号切换不影响宿主对旧run的清理定位。 */
    internal fun currentRunId(): String? = activeRun?.runId

    /** 聊天取消使用原始宿主归属，不以UI当前选中的聊天为准。 */
    internal fun runIdForSession(sessionId: String): String? =
        activeRun?.takeIf { it.sessionId == sessionId }?.runId

    private fun execute(
        context: Context,
        options: HandsOperator.Options,
        owner: RunOwner,
        token: ScreenStartToken,
    ) {
        try {
            HandsTaskState.finish(owner.operator.run(options))
        } catch (problem: Throwable) {
            HandsTaskState.finish(HandsOperator.Result(HandsOperator.Outcome.Failed(problem.message ?: "TASK_FAILED"),
                0, options.runId, null, null, emptyList(), null))
        } finally {
            try {
                ScreenRuntime.release(options.runId)
            } finally {
                clearOwner(owner)
                ScreenForegroundService.stop(context, options.runId)
                ScreenRuntime.finishStart(token)
            }
        }
    }

    private fun clearOwner(owner: RunOwner) {
        if (activeRun !== owner) return
        activeRun = null
        if (Hands.current === owner.operator) Hands.current = null
        Hands.setActive(false)
    }
}
