package io.github.nanomuse.bots

import kotlinx.coroutines.*

/** 会商答复暂存于当前界面，失败成员不影响其他结果。 */
internal data class BotOpinion(val role: BotVersion, val turn: BotTurn?)

/** 一层扇出，不递归、不自动写入，也不转交主笔历史或主笔记忆。 */
internal object BotCouncil {
    /** 每位参与者均分剩余预算，超长摘录用省略号标明，完整原文仍可在会商页查看。 */
    fun compose(brief: String, choices: List<BotOpinion>): String = buildString {
        require(choices.size in 1..3 && brief.length <= 8000)
        appendLine(brief)
        val budget = (12000 - length) / choices.size
        for (choice in choices) {
            val header = "\n[" + choice.role.spec.name + "]\n"
            val answer = checkNotNull(choice.turn).answer
            val available = budget - header.length - 1
            append(header)
            appendLine(if (answer.length > available) answer.take(available - 1) + "…" else answer)
        }
    }

    /** 每个参与者单独核对角色和项目资料，聚合时由用户选择可转交的文本。 */
    suspend fun ask(store: BotStore, engine: BotEngine, author: String, members: List<BotVersion>,
        brief: String, projectId: String): List<BotOpinion> = supervisorScope {
        require(brief.isNotBlank() && brief.length <= 8000 && members.size in 1..3)
        require(members.none { it.id == author } && members.distinctBy { it.id }.size == members.size)
        store.resolve(author, "", projectId)
        members.map { role -> async {
            try {
                val spec = store.resolve(role.id, "", projectId)
                check(spec == role.spec)
                val original = if (projectId.isBlank()) null else checkNotNull(store.project(projectId))
                val effective = original?.restrictDefaults(role.id, spec) ?: spec
                val memory = store.memory(role.id, projectId)
                val reply = engine.generate(effective, brief, project = original?.forRole(role.id), memory = memory)
                check(store.resolve(role.id, "", projectId) == spec && store.memory(role.id, projectId) == memory)
                if (original != null) check(store.project(projectId) == original)
                BotOpinion(role, reply)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { BotOpinion(role, null) }
        } }.awaitAll()
    }
}
