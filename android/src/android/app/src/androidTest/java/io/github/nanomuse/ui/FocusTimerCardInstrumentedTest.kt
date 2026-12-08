package io.github.nanomuse.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.R
import io.github.nanomuse.ui.focus.FocusTimerCard
import io.github.nanomuse.ui.focus.FocusTimerDigits
import io.github.nanomuse.ui.home.MusePrimaryButton
import io.github.nanomuse.ui.home.MuseSecondaryButton
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 测试实际卡片与数字显示，状态文本作为原计时器的内容槽输入。 */
@RunWith(AndroidJUnit4::class)
class FocusTimerCardInstrumentedTest {
    private val task = "完成今天的阅读记录并整理长任务名称中的重点"

    @Test fun should_keepTaskAndWallpaperTargetsAt48dp() {
        UiCardFixture().use { ui ->
            var picks = 0
            var wallpapers = 0
            ui.show {
                FocusTimerCard(null, task, { picks++ }, { wallpapers++ }, Modifier.testTag("card")) {
                    FocusTimerDigits("25:00")
                }
            }
            ui.waitFor("25:00")
            val card = ui.taggedBounds("card")
            assertEquals("默认卡片仍为220dp", 220 * ui.density, card.height, 1f)
            assertTrue("任务选择行实际高度至少48dp", ui.node(task).clickBounds.height >= 48 * ui.density - 1)
            assertTrue("任务选择触控至少48dp", ui.node(task).touchBounds.height >= 48 * ui.density - 1)
            val wallpaper = ui.context.getString(R.string.nm_focus_change_background)
            assertTrue("壁纸触控至少48dp", ui.actionBounds(wallpaper).height >= 48 * ui.density - 1)
            ui.clickText(task)
            ui.clickDescription(wallpaper)
            assertEquals(1, picks)
            assertEquals(1, wallpapers)
        }
    }

    @Test fun should_keepFullTimerSingleLine_inNarrowLargeReadyAndActiveCards() {
        for (dark in listOf(false, true)) for (scale in listOf(2f, 1f)) {
            UiCardFixture().use { ui ->
                val time = mutableStateOf("00:00")
                val mode = mutableStateOf("ready")
                var primary = 0
                var pause = 0
                var finish = 0
                var wallpapers = 0
                var picks = 0
                ui.show(dark = dark, fontScale = scale, appScale = if (scale == 2f) 1.21f else 1f) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            FocusTimerCard(null, task, if (mode.value == "ready") ({ picks++ }) else null,
                                { wallpapers++ }, Modifier.testTag("card")) {
                                FocusTimerDigits(time.value)
                                if (mode.value != "ready") {
                                    Text(if (mode.value == "paused") "正计时 · 已暂停 · 开始于下午 12:34" else "番茄计时",
                                        style = MaterialTheme.typography.labelLarge, color = Color.White)
                                    if (mode.value == "running") LinearProgressIndicator(progress = { .4f }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        item {
                            MusePrimaryButton(if (mode.value == "ready") "开始" else "全屏", { primary++ }, Modifier.fillMaxWidth())
                        }
                        if (mode.value != "ready") item {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                MuseSecondaryButton(if (mode.value == "paused") "继续" else "暂停", { pause++ }, Modifier.weight(1f))
                                MuseSecondaryButton("结束", { finish++ }, Modifier.weight(1f))
                            }
                        }
                    }
                }
                for ((value, state) in listOf("12:34:56" to "paused", "00:00" to "ready", "25:00" to "ready", "25:00" to "running")) {
                    ui.scenario.onActivity { time.value = value; mode.value = state }
                    ui.settle()
                    ui.waitFor(value)
                    val node = ui.node(value)
                    val layout = checkNotNull(node.layout) { "时间必须有真实文字布局结果" }
                    ui.shot("focus-${if (dark) "dark" else "light"}-$scale-$state-${value.replace(':', '-')}")
                    assertEquals("时间必须完整单行：$value scale=$scale state=$state", 1, layout.lineCount)
                    assertFalse("时间不能溢出：$value", layout.hasVisualOverflow)
                    assertFalse("时间不能省略", layout.isLineEllipsized(0))
                    assertEquals(value.length, layout.getLineEnd(0, visibleEnd = true))
                    assertTrue("自适应字号不能小于20sp", layout.layoutInput.style.fontSize.value >= 20f)
                    val card = ui.taggedBounds("card")
                    val wallpaper = ui.actionBounds(ui.context.getString(R.string.nm_focus_change_background))
                    assertTrue("文字必须落在卡片内", node.bounds.top >= card.top && node.bounds.bottom <= card.bottom)
                    assertEquals("整块时间文字不能被父容器裁宽", layout.size.width.toFloat(), node.bounds.width, 1f)
                    assertEquals("整块时间文字不能被父容器裁高", layout.size.height.toFloat(), node.bounds.height, 1f)
                    assertTrue("时间和壁纸操作不能重叠", wallpaper.bottom <= node.bounds.top)
                    assertTrue("任务名必须在卡片内", ui.node(task).bounds.bottom <= card.bottom)
                    assertTrue("默认至少220dp且不能无限撑高", card.height >= 220 * ui.density - 1 && card.height < 500 * ui.density)
                    if (scale == 2f && state == "paused") assertTrue("大字号多行状态按内容撑高卡片", card.height > 220 * ui.density)
                    ui.clickDescription(ui.context.getString(R.string.nm_focus_change_background))
                    if (state == "ready") ui.clickText(task)
                    ui.clickText(if (state == "ready") "开始" else "全屏")
                    if (state != "ready") { ui.clickText(if (state == "paused") "继续" else "暂停"); ui.clickText("结束") }
                }
                assertEquals(4, primary)
                assertEquals(4, wallpapers)
                assertEquals(2, picks)
                assertEquals(2, pause)
                assertEquals(2, finish)
            }
        }
    }
}
