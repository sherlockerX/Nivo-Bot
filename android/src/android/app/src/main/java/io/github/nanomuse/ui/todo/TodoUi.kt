package io.github.nanomuse.ui.todo

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.ui.home.MuseHeaderAction
import io.github.nanomuse.ui.home.MusePageHeader
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.flow.MutableStateFlow

/** 单一待办入口，模块切换不追加全局导航。 */
object TodoUi {
    val view = MutableStateFlow(TodoView.LIST)
    val backupAction = MutableStateFlow<String?>(null)
    /** The search field under the header, opened from the header's search button. */
    val searchOpen = MutableStateFlow(false)
    /** 子视图返回到默认任务列表。 */
    fun back() { view.value = TodoView.LIST }
}

/** 同一数据集的六个视图，图标仅辅助文字。 */
enum class TodoView(@StringRes val label: Int) {
    LIST(R.string.nm_todo_list), CALENDAR(R.string.nm_todo_calendar),
    QUADRANTS(R.string.nm_todo_quadrants), GROUPS(R.string.nm_todo_groups),
    CATEGORIES(R.string.nm_todo_categories), STATUS(R.string.nm_todo_status), STATS(R.string.nm_todo_statistics),
}

/** 模块图标由稳定枚举映射，菜单与页面共用。 */
internal fun todoViewIcon(view: TodoView): ImageVector = when (view) {
    TodoView.LIST -> Icons.Outlined.Checklist
    TodoView.CALENDAR -> Icons.Outlined.CalendarMonth
    TodoView.QUADRANTS -> Icons.Outlined.Dashboard
    TodoView.GROUPS -> Icons.Outlined.FolderOpen
    TodoView.CATEGORIES -> Icons.AutoMirrored.Outlined.Label
    TodoView.STATUS -> Icons.Outlined.DonutLarge
    TodoView.STATS -> Icons.Outlined.PieChartOutline
}

/**
 * The todo tab's header (docs/design.md): ≡, the title, search and the views menu. Inside a view
 * other than the list the arrow goes back to the list; the bar stays, since a view is the same
 * tasks seen another way.
 */
@Composable
fun TodoHeader(onOpenDrawer: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val view by TodoUi.view.collectAsState()
    val isSearching by TodoUi.searchOpen.collectAsState()
    var isMenuOpen by remember { mutableStateOf(false) }
    val isList = view == TodoView.LIST
    MusePageHeader(
        title = stringResource(if (isList) R.string.nm_todo_title else view.label),
        onNavigate = if (isList) onOpenDrawer else TodoUi::back,
        isRoot = isList,
        navigateLabel = stringResource(if (isList) R.string.nm_open_drawer else R.string.nm_todo_back_list),
        overline = if (isList) null else stringResource(R.string.nm_todo_title),
    ) {
        if (isList) MuseHeaderAction(if (isSearching) Icons.Outlined.SearchOff else Icons.Outlined.Search,
            stringResource(if (isSearching) R.string.nm_todo_search_close else R.string.nm_todo_search_open)) {
            TodoUi.searchOpen.value = !isSearching
        }
        Box {
            MuseHeaderAction(Icons.Outlined.ViewAgenda, stringResource(R.string.nm_todo_views)) { isMenuOpen = true }
            DropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                // 四组：看任务、整理、统计、数据。
                val groups = listOf(
                    R.string.nm_todo_menu_look to listOf(TodoView.LIST, TodoView.CALENDAR, TodoView.QUADRANTS, TodoView.STATUS),
                    R.string.nm_todo_menu_organize to listOf(TodoView.GROUPS, TodoView.CATEGORIES),
                    null to listOf(TodoView.STATS),
                )
                groups.forEachIndexed { index, (title, items) ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MuseTones.hairline)
                    title?.let { TodoMenuGroupTitle(stringResource(it)) }
                    items.forEach { item ->
                        DropdownMenuItem(text = { Text(stringResource(item.label), fontWeight = if (item == view) FontWeight.SemiBold else FontWeight.Normal) },
                            leadingIcon = { Icon(todoViewIcon(item), null, Modifier.size(20.dp)) },
                            trailingIcon = { if (item == view) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = MuseTones.action) },
                            onClick = { isMenuOpen = false; TodoUi.view.value = item })
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MuseTones.hairline)
                DropdownMenuItem(text = { Text(stringResource(R.string.nm_todo_widget_pin)) },
                    leadingIcon = { Icon(Icons.Outlined.Widgets, null) },
                    onClick = { isMenuOpen = false; io.github.nanomuse.todo.widget.TodoWidgetActions.pin(context) })
                TodoMenuGroupTitle(stringResource(R.string.nm_todo_menu_data))
                DropdownMenuItem(text = { Text(stringResource(R.string.nm_todo_export)) }, leadingIcon = { Icon(Icons.Outlined.FileUpload, null) },
                    onClick = { isMenuOpen = false; TodoUi.backupAction.value = "export" })
                DropdownMenuItem(text = { Text(stringResource(R.string.nm_todo_import)) }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) },
                    onClick = { isMenuOpen = false; TodoUi.backupAction.value = "import" })
            }
        }
    }
}

@Composable
private fun TodoMenuGroupTitle(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall,
        color = MuseTones.muted)
}
