package io.github.nanomuse.ui.mosaic

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import io.github.nanomuse.ui.home.MuseHeaderAction
import io.github.nanomuse.ui.home.MusePageHeader
import io.github.nanomuse.widget.WidgetLinks
import io.github.nanomuse.widget.WidgetTarget

/**
 * The gallery and calendar stay directly accessible. The menu holds the tab's other actions.
 */
@Composable
fun MosaicHeader(onOpenDrawer: () -> Unit, onGallery: () -> Unit, onCalendar: () -> Unit, onHabits: () -> Unit, onToday: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var more by remember { mutableStateOf(false) }
    MusePageHeader(title = stringResource(R.string.nm_tab_mosaic), onNavigate = onOpenDrawer) {
        MuseHeaderAction(Icons.Outlined.Image, stringResource(R.string.nm_mosaic_gallery_title)) { onGallery() }
        MuseHeaderAction(Icons.Outlined.CalendarMonth, stringResource(R.string.nm_mosaic_pick_date)) {
            onCalendar()
        }
        Box {
            MuseHeaderAction(Icons.Outlined.MoreHoriz, stringResource(R.string.nm_more)) { more = true }
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.nm_mosaic_today)) },
                    onClick = { more = false; onToday() })
                DropdownMenuItem(text = { Text(stringResource(R.string.nm_mosaic_habits_title)) },
                    onClick = { more = false; onHabits() })
                DropdownMenuItem(text = { Text(stringResource(R.string.nm_todo_widget_pin)) },
                    onClick = { more = false; WidgetLinks.pin(context, WidgetTarget.MOSAIC) })
            }
        }
    }
}
