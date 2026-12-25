package io.github.nanomuse.chat

import com.openminis.app.ui.markdown.MarkdownParser
import com.openminis.app.ui.markdown.MarkdownParser.Block
import org.junit.Assert.assertEquals
import org.junit.Test

/** 验证批量解析时标题、分隔线、缩进项目和正文边界。 */
class LongReplyMarkdownTest {
    /** 连续项目不能被吞进前一项的正文，井号标签也不是标题。 */
    @Test fun should_preserveItems_when_parsingLongReplies() {
        val input = List(500) { "# 记录$it\n  - 甲\n  - 乙\n---\n#标签" }.joinToString("\n\n")
        val blocks = MarkdownParser.parse(input)
        assertEquals(2000, blocks.size)
        assertEquals(Block.Heading(1, "记录499"), blocks[1996])
        assertEquals(2, (blocks[1997] as Block.BulletList).items.size)
        assertEquals(Block.ThematicBreak, blocks[1998])
        assertEquals(Block.Paragraph("#标签"), blocks.last())
    }
}
