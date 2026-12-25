package io.github.nanomuse.bots

import java.text.Normalizer
import java.util.Locale
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.Serializable

/** 角色版本只保存声明和引用，不含凭据和长效授权。 */
@Serializable
internal data class BotSpec(
    val name: String,
    val instructions: String,
    val model: String = "",
    val docs: Set<String> = emptySet(),
    val permissions: Set<String> = emptySet(),
    val skills: Set<String> = emptySet(),
    val vector: VectorSpace? = null,
) {
    /** 旧角色只能保留两版共同允许的范围。 */
    fun restrict(current: BotSpec) = copy(
        docs = docs intersect current.docs,
        permissions = permissions intersect current.permissions,
        skills = skills intersect current.skills,
        vector = vector?.takeIf { it == current.vector },
    )

    /** 导出模板或复制角色时不附带本机资料、模型或授权。 */
    fun portable() = BotSpec(name, instructions)

    /** 所有创建路径共用的限制。 */
    fun valid() = name.isNotBlank() && name.length <= 60 && instructions.isNotBlank() && instructions.length <= 8000
}

/** 角色指令的不可变修订。 */
internal data class BotVersion(val id: String, val revision: Int, val spec: BotSpec, val pinned: Boolean, val archived: Boolean)
/** 会话固定角色版本，项目资料只在该会话内按需选择。 */
internal data class BotThread(val id: String, val bot: String, val revision: Int, val title: String, val project: String)
/** 文档作为独立资源，可同时授权给不同角色。 */
internal data class BotDoc(val id: String, val name: String, val roles: Set<String> = emptySet())
/** 可查看的原文片段，位置为页码或文本段号。 */
@Serializable
internal data class BotSource(val id: String, val name: String, val position: Int, val body: String)
/** 只持久化已完成的问答，流式中断不伪造回复。 */
@Serializable
internal data class BotTurn(val question: String, val answer: String, val sources: List<BotSource>, val model: String,
    val tokens: Long? = null, val scopes: Set<String> = emptySet(), val boundary: String = "", val schedule: String = "",
    val actions: List<BotProposal> = emptyList(), val semantic: String = "", val peers: List<String> = emptyList())

/** 资料、项目、记忆或技能变化后，旧回答只在本地展示，阻断多轮间接引用。 */
internal object BotContext {
    /** 摘要只用于比较上下文，不重复持久化私有数据。 */
    fun boundary(spec: BotSpec, documents: Set<String>, project: BotProject?, memory: String, methods: List<String>): String {
        val values = listOf(spec.permissions.sorted(), documents.sorted(), listOf(spec.vector?.toString().orEmpty(), project?.name.orEmpty(),
            project?.brief.orEmpty(), memory), methods.sorted())
        return MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(values).toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    /** 仅延续同一授权边界下连续的最近问答。 */
    fun recent(history: List<BotTurn>, boundary: String) = history.takeLast(8).takeLastWhile { it.boundary == boundary }
}
/** 本地工作空间列表，不预加载知识正文。 */
internal data class BotLibrary(val bots: List<BotVersion> = emptyList(), val threads: List<BotThread> = emptyList(),
    val docs: List<BotDoc> = emptyList(), val projects: List<BotDoc> = emptyList())

/** 中日韩统一汉字按相邻双字分词；数字、拉丁字母连写使化学式和样品编号保持完整。 */
internal object BotSearch {
    private val terms = Regex("[一-鿿]+|[a-z0-9]+|[\\p{L}&&[^一-鿿a-z]]+")

    /** 规范化下标、大小写和全半角后建立相同的查询词。 */
    fun tokens(text: String): Set<String> = buildSet {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        for (match in terms.findAll(normalized)) {
            val word = match.value
            if (word.first() in '一'..'鿿' && word.length > 1) addAll(word.windowed(2))
            else if (word.length <= 80) add(word)
        }
    }
}

/** 默认资料由成员共享；针对特定角色可以进一步收窄范围，包括明确选择空集。 */
@Serializable
internal data class BotProject(val name: String, val brief: String, val docs: Set<String>, val roles: Set<String>,
    val individual: Map<String, Set<String>> = emptyMap()) {
    /** 成员之间不共享私聊；仅交付该成员可见的资料。 */
    fun forRole(id: String): BotProject {
        require(id in roles)
        return copy(docs = individual[id]?.intersect(docs) ?: docs, roles = setOf(id), individual = emptyMap())
    }

    /** 取消选择不会在重新选中资料时意外恢复许可。 */
    fun cleaned() = copy(individual = individual.filterKeys { it in roles }.mapValues { it.value intersect docs })

    /** 项目明确排除的同一文档优先于角色的默认资料。 */
    fun restrictDefaults(id: String, spec: BotSpec) = spec.copy(docs = spec.docs - (docs - forRole(id).docs))
}
