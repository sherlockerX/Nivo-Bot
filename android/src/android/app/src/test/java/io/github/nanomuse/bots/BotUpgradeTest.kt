package io.github.nanomuse.bots

import org.junit.Assert.*
import org.junit.Test

/** 检查长期记忆、向量检索、协作和操作授权的边界。 */
class BotUpgradeTest {
    /** 所有成员在长回答场景都能保留可识别正文。 */
    @Test fun should_keepEveryOpinion_when_limitingSynthesis() {
        val opinions = (1..3).map { index ->
            val role = BotVersion("id$index", 1, BotSpec("角色$index", "指令"), false, false)
            BotOpinion(role, BotTurn("Q", "REPLY$index" + "a".repeat(12000), emptyList(), "model"))
        }
        val draft = BotCouncil.compose("a".repeat(8000), opinions)
        assertTrue(draft.length <= 12000)
        assertTrue((1..3).all { draft.contains("REPLY$it") })
    }

    /** 失效、停用和其他项目的记忆均不进入模型。 */
    @Test fun should_excludeInactiveNotes_when_composingContext() {
        val base = BotNote(body = "通用")
        val notes = listOf(base, base.copy(body = "项目甲", project = "A", pinned = true),
            base.copy(body = "已过期", expiry = 20), base.copy(body = "已停用", enabled = false))
        assertEquals("通用", BotNotes.context(notes, "B", 20))
        assertEquals("项目甲\n通用", BotNotes.context(notes, "A", 20))
        assertEquals("通用", BotNotes.context(notes, "", 20))
    }

    /** 相反方向、无穷值、维度变化和零向量不得作为命中。 */
    @Test fun should_validateVectors_when_fusingResults() {
        val x = BotVectors.normalize(floatArrayOf(3f, 4f))
        assertEquals(1f, BotVectors.cosine(x, BotVectors.unpack(BotVectors.pack(x))), .0001f)
        assertTrue(BotVectors.cosine(x, floatArrayOf(-1f, 0f)) < 0f)
        assertTrue(runCatching { BotVectors.normalize(floatArrayOf(0f)) }.isFailure)
        assertTrue(runCatching { BotVectors.normalize(floatArrayOf(Float.NaN)) }.isFailure)
        assertTrue(runCatching { BotVectors.cosine(x, floatArrayOf(1f)) }.isFailure)
        val a = BotSource("a", "A", 1, "甲")
        val b = BotSource("b", "B", 1, "乙")
        val c = BotSource("c", "C", 1, "丙")
        assertEquals(listOf(b, a, c), BotVectors.fuse(listOf(a, b), listOf(c, b)))
    }

    /** 工具授权不能通过试聊、定时或他人交接继承。 */
    @Test fun should_limitActions_when_notInteractive() {
        val role = BotSpec("甲", "指令", permissions = setOf("create_todo", "start_focus"))
        assertEquals(2, BotActions.definitions(role, true).size)
        assertTrue(BotActions.definitions(role, false).isEmpty())
        assertTrue(BotActions.definitions(role.portable(), true).isEmpty())
        assertFalse(BotProposal(kind = "start_focus", title = "阅读", minutes = 0).valid())
        assertFalse(BotProposal(kind = "delete", title = "阅读").valid())
    }
}
