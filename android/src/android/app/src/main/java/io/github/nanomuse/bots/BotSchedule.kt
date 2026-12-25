package io.github.nanomuse.bots

import android.content.Context
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.debug.HeadlessChatRunner
import com.openminis.app.scheduled.ScheduledTargetMode
import com.openminis.app.scheduled.ScheduledTask
import kotlinx.coroutines.*

/** 调度器只提供时间和任务文本；专业角色始终走自己的受限会话。 */
internal object BotSchedule {
    /** 锁定角色版本，权限或模型修改后需要用户重新绑定。 */
    fun binding(role: BotVersion) = role.id + ":" + role.revision

    private fun resolve(store: BotStore, task: ScheduledTask): BotVersion? {
        if (task.targetMode !is ScheduledTargetMode.NewSession || task.scriptId != null || task.origin != "user_ui") return null
        if (task.prompt.isBlank() || task.prompt.length > 12000 || task.hidden || task.goalId != null) return null
        val role = store.library().bots.singleOrNull { !it.archived && binding(it) == task.botBinding } ?: return null
        return role.takeIf { store.available(role.spec.docs) == role.spec.docs }
    }

    /** 预检不调用模型，不创建新会话。 */
    fun valid(context: Context, task: ScheduledTask): Boolean = runCatching {
        BotStore(context).use { resolve(it, task) != null }
    }.getOrDefault(false)

    /** 定时结果仅写入Bot库；共享通知和调度日志中不出现专业内容。 */
    suspend fun run(app: MinisApp, task: ScheduledTask): HeadlessChatRunner.PromptResult = withContext(Dispatchers.IO) {
        try {
            BotStore(app).use { store ->
                val role = checkNotNull(resolve(store, task))
                val engine = BotEngine(app, app.providerRepository, app.skillRepository, store)
                val memory = store.memory(role.id)
                val turn = engine.generate(role.spec, task.prompt, memory = memory)
                ensureActive()
                check(resolve(store, task)?.revision == role.revision && store.memory(role.id) == memory)
                if (!task.debug) store.append(role, "", "", role.spec, turn.copy(schedule = task.id))
                val status = app.getString(R.string.nm_bot_library) + " · " + app.getString(R.string.nm_tool_done)
                HeadlessChatRunner.PromptResult("Completed", status, false)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { HeadlessChatRunner.PromptResult("Error", app.getString(R.string.nm_bot_failed), false, 4) }
    }
}
