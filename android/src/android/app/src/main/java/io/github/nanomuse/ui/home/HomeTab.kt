package io.github.nanomuse.ui.home

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.ui.graphics.vector.ImageVector
import com.openminis.app.R

/**
 * The home's pages. The five in the bar come first, in the bar's order: Chat, Tasks, Focus,
 * Mosaic, Coach (docs/design.md). Goals, Library and Ideas are not in the bar: they open from the
 * drawer as secondary pages, with a back arrow and no bar, and back returns to the page that was
 * showing before. Every icon belongs to one page only.
 */
enum class HomeTab(
    @StringRes val label: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
    val inBar: Boolean = true,
) {
    CHAT(R.string.nm_tab_chat, Icons.Outlined.ChatBubbleOutline, Icons.Filled.ChatBubble),
    TODO(R.string.nm_todo_title, Icons.Outlined.Checklist, Icons.Filled.Checklist),
    FOCUS(R.string.nm_focus_title, Icons.Outlined.Timer, Icons.Filled.Timer),
    MOSAIC(R.string.nm_tab_mosaic, Icons.Outlined.GridView, Icons.Filled.GridView),
    FEED(R.string.nm_tab_coach, Icons.Outlined.School, Icons.Filled.School), // Mosaic: the Coach tab
    GOALS(R.string.nm_tab_goals, Icons.Outlined.Flag, Icons.Filled.Flag, inBar = false),
    LIBRARY(R.string.nm_tab_library, Icons.Outlined.Folder, Icons.Filled.Folder, inBar = false),
    IDEAS(R.string.nm_tab_ideas, Icons.Outlined.Lightbulb, Icons.Filled.Lightbulb, inBar = false),
    ;

    /** A page that opens from the drawer over the current tab: back arrow, no bar. */
    val isSecondary: Boolean get() = !inBar
}
