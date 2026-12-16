package io.github.nanomuse.coach

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 把知识讲解与达标分开：可以先看下一点，但只对当前单元的真实作答记证据。 */
internal object CoachLessonGuide {
    private const val MAX_ATTEMPTS_PER_DIMENSION = 2
    private val explanationRequests = setOf("讲透原理", "换个反例", "继续往下讲",
        "explain the principle", "give a counterexample", "keep explaining")
    private val commands = explanationRequests + setOf("继续点评", "进入场景", "resume feedback", "start a scene")
    private val hasExplicitNonAction = Regex(
        "(?:还没(?:有)?|尚未|并未|没有(?:实际)?|没(?:有)?(?:实际)?|从未)\\s*(?:做|发|进行|执行|完成|实践|开始|尝试|试过|行动|问|练|联系|发送)|" +
            "(?:我\\s*)?(?:只(?:是)?(?:打算|计划|准备|模拟)|打算|计划|准备|假设|假如|如果|会|将要?|想要?)\\s*(?:再\\s*)?" +
            "(?:在)?(?:明天|下周|下周[一二三四五六日天]|周[一二三四五六日天]|以后|之后|近期|稍后|周末|本周末|下个月|月底前?|本月底|明年)?\\s*(?:再\\s*)?(?:去\\s*)?" +
            "(?:做|发|进行|执行|完成|实践|开始|尝试|试|行动|问|练|联系|发送)|" +
            "(?:我\\s*)?(?:明天|下周|以后|之后|近期|稍后|周末|本周末|下个月)\\s*(?:(?:我\\s*)?(?:再|会|要|准备|计划|打算))|" +
            "\\bi (?:haven['’]t|have not|didn['’]t|did not|won['’]t|will not)\\b|" +
            "\\bi (?:plan to|intend to|will|am going to|am planning to|want to|hope to|expect to)\\b|" +
            "\\bi['’]m (?:going to|planning to)\\b|\\bi['’]ll\\b",
        RegexOption.IGNORE_CASE,
    )
    private val clauses = Regex("[。！？；，,;!\\n]|\\.\\s+|(?:但是|不过|然而|但|\\bbut\\b)", RegexOption.IGNORE_CASE)
    private val concreteReport = Regex(
        "(?:已经|实际|刚才|刚刚|今天|昨天|上周).{0,24}(?:做过|做了|完成了|发了|发过|发给.{0,16}了|发送了|发送过|提交了|交了|练过|练了|问了|问过|试过|试了|联系了|联系过|参加了|参加过|拒绝了|表达了|说过|告诉了|确认了)|" +
            "(?:我\\s*)?(?:确实|已经|实际|刚才|刚刚)?(?:做过|做了|完成了|发了|发过|发给.{0,16}了|发送了|发送过|提交了|交了|练过|练了|问了|问过|试过|试了|联系了|联系过|参加了|参加过|拒绝了|表达了|说过|告诉了|确认了)|" +
            "\\bi (?:sent|did|completed|asked|tried|finished|emailed|contacted|practiced|practised|attended|declined|expressed|told|submitted|shared|spoke|talked|checked|confirmed)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** 只有打包时已审阅的原文才适用这份讲义。 */
    fun note(course: CoachCourse, unitId: String): CoachFieldNote? {
        val id = course.builtInSourceId.takeIf { it.isNotBlank() } ?: return null
        val unit = course.units.singleOrNull { it.id == unitId } ?: return null
        if (CoachBuiltInUnits.target(id, unitId, unit.source) == null) return null
        return CoachFieldNotes.find(id, unitId)
    }

    /** 快捷操作是听课意图，不构成作答，也不占复试次数。 */
    fun isTeachingRequest(text: String): Boolean = text.trim().lowercase() in commands

    /** 拒绝明显的计划或否定句；通过此检查仍需模型逐条判断实际行为、次数和结果。 */
    fun isPlausibleReport(text: String): Boolean {
        if (isTeachingRequest(text)) return false
        return clauses.split(text).any { clause ->
            concreteReport.containsMatchIn(clause) && !hasExplicitNonAction.containsMatchIn(clause.trim())
        }
    }

    /** 一次独立成功或两次尝试后，本课在该维度停止追问。 */
    fun canCheck(lesson: CoachSession, dimension: String): Boolean {
        val request = lesson.turns.lastOrNull { it.role == "user" && !it.sourceInvalidated }
        if (request?.text?.trim()?.lowercase() in explanationRequests) return false
        val attempts = lesson.turns.filter { it.role == "user" && it.purpose == "attempt" &&
            it.dimension == dimension && !it.sourceInvalidated }
        if (attempts.size >= MAX_ATTEMPTS_PER_DIMENSION) return false
        return lesson.evidence.none { evidence -> evidence.met && !evidence.disputed &&
            attempts.any { it.id == evidence.turnId } &&
            runCatching { CoachTeachingProtocol.validateEvidence(lesson, evidence) }.isSuccess }
    }

    /** 只传当前教材与相邻知识点，预习不会修改已选单元，也不提供下一道考题的答案。 */
    fun material(course: CoachCourse, unitId: String): JsonObject = buildJsonObject {
        val index = course.units.indexOfFirst { it.id == unitId }
        if (index < 0) return@buildJsonObject
        val unit = course.units[index]
        put("title", unit.title.take(160))
        note(course, unitId)?.let { field ->
            put("mechanism", field.mechanism)
            put("boundary", field.boundary)
            put("contrast", field.contrast)
        }
        course.units.getOrNull(index + 1)?.let { next ->
            put("previewOnly", buildJsonObject {
                put("title", next.title.take(160))
                put("mechanism", note(course, next.id)?.mechanism ?: next.focus.take(300))
            })
        }
    }

    /** 供授课模型逐回合读取，不以一次成功推断稳定掌握。 */
    fun pacing(lesson: CoachSession): JsonObject = buildJsonObject {
        for (dimension in CoachTeachingProtocol.DIMENSIONS) put(dimension, canCheck(lesson, dimension))
        val recent = lesson.turns.lastOrNull { it.role == "user" && !it.sourceInvalidated }
        if (recent != null && isTeachingRequest(recent.text)) put("requested", recent.text)
        lesson.turns.lastOrNull { it.id == lesson.pendingTurnId && !it.sourceInvalidated }?.let {
            put("pendingPurpose", it.purpose)
        }
    }

    /** 复核时仅去掉大小写、空白和句末标点，保留公式内的运算符和数值。 */
    fun questionKey(text: String): String = text.trim().lowercase().trimEnd('。', '.', '!', '！', '?', '？')
        .filterNot { it.isWhitespace() }
}
