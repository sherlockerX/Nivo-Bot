package io.github.nanomuse.bots

import org.junit.Assert.*
import org.junit.Test

/** 限制历史版本的权限，确保资料检索和交接不会越界。 */
class BotPolicyTest {
    /** 项目成员只能获得指定资料，显式空集与未设置不同。 */
    @Test fun should_narrowSources_when_sharingProject() {
        val project = BotProject("项目", "目标", setOf("原始", "公开"), setOf("审稿", "编辑", "访客"),
            mapOf("编辑" to setOf("公开"), "访客" to emptySet()))
        assertEquals(project.docs, project.forRole("审稿").docs)
        assertEquals(setOf("公开"), project.forRole("编辑").docs)
        assertTrue(project.forRole("访客").docs.isEmpty())
        val default = BotSpec("编辑", "写作", docs = setOf("原始", "写作规范"))
        assertEquals(setOf("写作规范"), project.restrictDefaults("编辑", default).docs)
        assertTrue(runCatching { project.forRole("外部") }.isFailure)
        assertTrue(project.copy(docs = setOf("原始")).cleaned().forRole("编辑").docs.isEmpty())
    }

    /** 撤权后不能通过上一轮摘要或回答把旧内容再次传入模型。 */
    @Test fun should_omitHistory_when_contextChanges() {
        val role = BotSpec("审稿", "核查", permissions = setOf("todo"))
        fun context(doc: String = "甲", memory: String = "已确认", spec: BotSpec = role) =
            BotContext.boundary(spec, setOf(doc), null, memory, listOf("技能"))
        val turn = BotTurn("追问", "甲的结果", emptyList(), "模型", boundary = context())
        val history = listOf(turn)
        assertEquals(history, BotContext.recent(history, context()))
        assertTrue(BotContext.recent(history, context(doc = "乙")).isEmpty())
        assertTrue(BotContext.recent(history, context(memory = "")).isEmpty())
        assertTrue(BotContext.recent(history, context(spec = role.portable())).isEmpty())
        assertTrue(BotContext.recent(history + turn.copy(boundary = "changed"), context()).isEmpty())
    }

    /** 旧指令不变，新授予和撤销的能力都不能自动进入旧会话。 */
    @Test fun should_intersectPermissions_when_revisionChanges() {
        val past = BotSpec("审稿", "先看证据", docs = setOf("a", "b"), permissions = setOf("todo", "focus"))
        val active = past.copy(instructions = "改写", docs = setOf("b", "c"), permissions = setOf("todo", "profile"))
        val effective = past.restrict(active)
        assertEquals("先看证据", effective.instructions)
        assertEquals(setOf("b"), effective.docs)
        assertEquals(setOf("todo"), effective.permissions)
    }

    /** 化学式和样品编号不能匹配成其他材料，查询语法只产生词项。 */
    @Test fun should_preserveFormula_when_indexingMixedText() {
        val indexed = BotSearch.tokens("样品A12：SnF₂与退火条件")
        assertTrue(indexed.containsAll(listOf("a12", "snf2", "退火")))
        assertFalse("sni2" in indexed)
        assertTrue(BotSearch.tokens("\"*() ").isEmpty())
    }

    /** 交接导出不携带本地资料、模型、权限与用户记忆。 */
    @Test fun should_stripLocalBindings_when_exporting() {
        val spec = BotSpec("编辑", "提出选题", "remote", setOf("secret"), setOf("profile"), setOf("skill"))
        assertEquals(BotSpec("编辑", "提出选题"), spec.portable())
    }
}
