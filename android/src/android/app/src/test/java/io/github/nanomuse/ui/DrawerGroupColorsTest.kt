package io.github.nanomuse.ui

import androidx.compose.ui.graphics.luminance
import io.github.nanomuse.chat.GroupNamePolicy
import io.github.nanomuse.ui.home.MuseTones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerGroupColorsTest {
    @Test fun should_keepColorsForSameGroup_when_otherGroupsAreReordered() {
        val ids = listOf("study", "ideas", "reading", "travel", "negative-hash-identity")
        val before = ids.associateWith { MuseTones.groupHeaderColors(it, dark = false) }
        assertEquals(before, ids.reversed().associateWith { MuseTones.groupHeaderColors(it, dark = false) })
        assertTrue("不同分组应有多种色系", before.values.toSet().size > 1)
    }

    @Test fun should_keepTextContrastAboveAA_inBothThemes() {
        for (dark in listOf(false, true)) {
            for (id in (0..80).map { "fixture-$it" } + listOf(null, GroupNamePolicy.SYSTEM_ID)) {
                val colors = MuseTones.groupHeaderColors(id, dark)
                val high = maxOf(colors.content.luminance(), colors.container.luminance())
                val low = minOf(colors.content.luminance(), colors.container.luminance())
                val ratio = (high + 0.05f) / (low + 0.05f)
                assertTrue("分组文字对比度不足，dark=$dark id=$id ratio=$ratio", ratio >= 4.5f)
            }
        }
    }

    @Test fun should_keepSystemAndUngroupedNeutral() {
        for (dark in listOf(false, true)) {
            assertEquals(MuseTones.groupHeaderColors(null, dark),
                MuseTones.groupHeaderColors(GroupNamePolicy.SYSTEM_ID, dark))
        }
    }
}
