package io.github.nanomuse.ui.focus

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import io.github.nanomuse.ui.home.MuseHeaderAction
import io.github.nanomuse.ui.home.MusePageHeader
import kotlinx.coroutines.flow.MutableStateFlow

/** 专注内部页面由右上工具入口切换，待办入口只传任务ID。 */
object FocusUi {
    val view=MutableStateFlow("timer")
    val exportRequested=MutableStateFlow(false)
    val taskId=MutableStateFlow<String?>(null)
    /** The records page's segment: 0 history, 1 statistics. */
    val recordsSegment=MutableStateFlow(0)
    /** "How the timer works", opened from the header's menu. */
    val helpOpen=MutableStateFlow(false)
    fun openTask(id:String) { taskId.value=id;view.value="timer" }
}

/**
 * The focus tab's header (docs/design.md): ≡, the title, Records and "…". The lock pages and the
 * records page are sub-views with a back arrow; the bar is hidden while they show.
 */
@Composable
fun FocusHeader(onOpenDrawer:()->Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val view by FocusUi.view.collectAsState()
    var more by remember { mutableStateOf(false) }
    val isTimer=view=="timer"
    MusePageHeader(
        title=stringResource(when(view){"records","history","stats"->R.string.nm_focus_records
            "lock-permissions"->R.string.nm_lock_permissions;"lock-whitelist"->R.string.nm_lock_whitelist
            "lock-settings"->R.string.nm_lock_settings;"lock-plans"->R.string.nm_lock_plans;else->R.string.nm_focus_title}),
        onNavigate={if(isTimer) onOpenDrawer() else FocusUi.view.value="timer"},
        isRoot=isTimer,
        navigateLabel=stringResource(if(isTimer) R.string.nm_focus_menu else R.string.nm_focus_back),
        overline=if(isTimer) null else stringResource(R.string.nm_focus_title),
    ) {
        if(isTimer) {
            MuseHeaderAction(Icons.Outlined.History,stringResource(R.string.nm_focus_records)) { FocusUi.view.value="records" }
            Box {
                MuseHeaderAction(Icons.Outlined.MoreHoriz,stringResource(R.string.nm_lock_more)) { more=true }
                DropdownMenu(expanded=more,onDismissRequest={more=false}) {
                    DropdownMenuItem(text={Text(stringResource(R.string.nm_lock_plans))},onClick={more=false;FocusUi.view.value="lock-plans"})
                    DropdownMenuItem(text={Text(stringResource(R.string.nm_lock_whitelist))},onClick={more=false;FocusUi.view.value="lock-whitelist"})
                    DropdownMenuItem(text={Text(stringResource(R.string.nm_lock_permissions))},onClick={more=false;FocusUi.view.value="lock-permissions"})
                    DropdownMenuItem(text={Text(stringResource(R.string.nm_lock_settings))},onClick={more=false;FocusUi.view.value="lock-settings"})
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.nm_todo_widget_pin)) }, onClick = {
                        more = false
                        io.github.nanomuse.widget.WidgetLinks.pin(context, io.github.nanomuse.widget.WidgetTarget.FOCUS)
                    })
                    DropdownMenuItem(text={Text(stringResource(R.string.nm_focus_export))},onClick={more=false;FocusUi.exportRequested.value=true})
                    DropdownMenuItem(text={Text(stringResource(R.string.nm_focus_how_it_works))},onClick={more=false;FocusUi.helpOpen.value=true})
                }
            }
        }
    }
}
