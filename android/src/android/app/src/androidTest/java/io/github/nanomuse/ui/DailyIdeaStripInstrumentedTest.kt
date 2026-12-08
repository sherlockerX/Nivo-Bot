package io.github.nanomuse.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.R
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.ideas.DailyHotTopicPrompt
import io.github.nanomuse.ideas.DailyIdea
import io.github.nanomuse.ideas.DailyIdeaCategory
import io.github.nanomuse.ideas.DailyIdeaEdition
import io.github.nanomuse.ideas.DailyIdeaSection
import io.github.nanomuse.ui.ideas.DailyIdeaStripContent
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DailyIdeaStripInstrumentedTest {
    private val date = LocalDate.of(2026, 12, 3)
    private val edition = DailyIdeaEdition(date, listOf(
        DailyIdeaSection(DailyIdeaCategory.IDEAS, "点子", listOf(DailyIdea("idea", "💡", "整理想法", "保留这段普通字号摘要", "合成草稿\n保留原文与换行"))),
        DailyIdeaSection(DailyIdeaCategory.WORK, "工作", listOf(DailyIdea("work", "📝", "准备会议", "先写出讨论要点", "会议草稿：先列三个要点。"))),
        DailyIdeaSection(DailyIdeaCategory.MEDIA, "热榜", listOf(DailyIdea("media", "📰", "核对一条消息", "从原始出处开始", "查找这条合成消息的出处。"))),
    ))

    @Test fun should_hideSummaryAtLargeActualDensity_andKeepLoadingHeight() {
        for (scale in listOf(1f, 1.3f, 2f)) for (appScale in listOf(1f, 1.21f)) {
            UiCardFixture().use { ui ->
                val snapshot = mutableStateOf(edition.copy(sections = emptyList()))
                ui.show(fontScale = scale, appScale = appScale) {
                    DailyIdeaStripContent(snapshot.value, {}, {}, Modifier.testTag("strip"))
                }
                val emptyHeight = ui.taggedBounds("strip").height
                ui.scenario.onActivity { snapshot.value = edition }
                ui.settle()
                ui.waitFor("💡整理想法")
                assertEquals("加载完成不能推动正文，system=$scale app=$appScale",
                    emptyHeight, ui.taggedBounds("strip").height, 1f)
                val hasBody = ui.onUi { nodes -> nodes.any { it.text() == "保留这段普通字号摘要" } }
                assertEquals("摘要应根据实际文字密度精简，system=$scale app=$appScale", scale <= 1.3f, hasBody)
            }
        }
    }

    @Test fun should_keepInkSelectionAndDraftActions_inLightAndDarkLargeText() {
        for (dark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            UiCardFixture().use { ui ->
                val drafts = mutableListOf<String>()
                var opened = 0
                var titleColor = Color.Unspecified
                ui.show(dark = dark, fontScale = scale) {
                    titleColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                    Column {
                        Text("每日点子验收", color = ChatColors.primaryText)
                        DailyIdeaStripContent(edition, drafts::add, { opened++ })
                    }
                }
                val ideas = ui.context.getString(R.string.nm_daily_category_ideas)
                val work = ui.context.getString(R.string.nm_daily_category_work)
                ui.waitFor("💡整理想法")
                val headingPrefix = ui.context.getString(R.string.nm_daily_ideas_title)
                val heading = ui.onUi { nodes -> nodes.mapNotNull { it.text() }.first { it.startsWith(headingPrefix + " · ") } }
                assertEquals("标题必须采用当前主题前景色", titleColor,
                    checkNotNull(ui.node(heading).layout).layoutInput.style.color)
                val chip = ui.node(ideas)
                assertEquals(true, chip.selected)
                assertTrue("筛选触控高度至少48dp", chip.touchBounds.height >= 48 * ui.density - 1)
                val target = if (dark) Color.White.toArgb() else Color.Black.toArgb()
                ui.bitmap().let { image ->
                    try {
                        val rect = chip.clickBounds
                        var matching = 0
                        var total = 0
                        for (y in (rect.top + 4).toInt() until (rect.bottom - 4).toInt()) {
                            for (x in (rect.left + 4).toInt() until (rect.right - 4).toInt()) {
                                if (x !in 0 until image.width || y !in 0 until image.height) continue
                                val pixel = image.getPixel(x, y)
                                val delta = kotlin.math.abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(target)) +
                                    kotlin.math.abs(android.graphics.Color.green(pixel) - android.graphics.Color.green(target)) +
                                    kotlin.math.abs(android.graphics.Color.blue(pixel) - android.graphics.Color.blue(target))
                                if (delta <= 18) matching++
                                total++
                            }
                        }
                        assertTrue("采样区域不能为空", total > 100)
                        assertTrue("选中筛选必须呈现墨色，匹配=$matching/$total", matching > total * .35)
                    } finally { image.recycle() }
                }
                val card = ui.node("💡整理想法").clickBounds
                val surface = if (dark) Color(0xFF1C1C1E).toArgb() else Color(0xFFF2F2F7).toArgb()
                ui.bitmap().let { image ->
                    try {
                        var matching = 0
                        var total = 0
                        // 取卡片下方中央的内部区域，避开文字和圆角。
                        for (y in (card.bottom - 6 * ui.density).toInt() until (card.bottom - 2 * ui.density).toInt()) {
                            for (x in (card.left + 30 * ui.density).toInt() until (card.right - 30 * ui.density).toInt()) {
                                if (x !in 0 until image.width || y !in 0 until image.height) continue
                                if (image.getPixel(x, y) == surface) matching++
                                total++
                            }
                        }
                        assertTrue("卡片内部采样不能为空", total > 100)
                        assertTrue("卡片必须使用共用灰底，匹配=$matching/$total", matching > total * .9)
                    } finally { image.recycle() }
                }
                ui.clickText("💡整理想法")
                assertEquals(listOf("合成草稿\n保留原文与换行"), drafts)
                ui.scrollFirstRowTo(DailyIdeaCategory.WORK.ordinal)
                ui.clickText(work)
                ui.waitFor("📝准备会议")
                assertEquals("切换分类不应填草稿或发送", 1, drafts.size)
                assertEquals(true, ui.node(work).selected)
                ui.clickText("📝准备会议")
                assertEquals("会议草稿：先列三个要点。", drafts.last())
                ui.clickText(ui.context.getString(R.string.nm_daily_ideas_all))
                assertEquals(1, opened)
                ui.scrollFirstRowTo(DailyIdeaCategory.MEDIA.ordinal)
                ui.clickText(ui.context.getString(R.string.nm_daily_category_media))
                ui.waitFor("📰核对一条消息")
                ui.clickText(ui.context.getString(R.string.nm_daily_ideas_check_hot_topic))
                assertEquals(DailyHotTopicPrompt.create(date, ui.context.resources.configuration.locales[0].language), drafts.last())
                assertEquals(3, drafts.size)
                ui.scrollFirstRowTo(DailyIdeaCategory.IDEAS.ordinal)
                ui.clickText(ideas)
                ui.shot("ideas-${if (dark) "dark" else "light"}-${scale}")
            }
        }
    }
}
