package io.github.nanomuse.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.lerp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.openminis.app.R
import com.openminis.app.ui.theme.ChatColors

/**
 * How far the list under a large-title header has scrolled: 0 at the top, 1 once it has moved
 * [COLLAPSE_RANGE]. The home shell puts [connection] on each page (nested scroll), so every list
 * on a page reports to it without the page passing a list state around; the header reads
 * [fraction] through [LocalPageCollapse]. Scrolling done in code is not seen, so whoever scrolls a
 * list to the top in code calls [reset].
 */
@Stable
class PageCollapse internal constructor(private val rangePx: Float) {
    private var offset by mutableFloatStateOf(0f)

    val fraction: Float get() = (offset / rangePx).coerceIn(0f, 1f)

    val connection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // The list moved up by -consumed.y; past the range the header is simply collapsed.
            offset = (offset - consumed.y).coerceIn(0f, rangePx * 4)
            return Offset.Zero
        }
    }

    fun reset() { offset = 0f }

    /** Bumped when the page's tab is tapped again while it shows; the page scrolls to the top. */
    var topRequests by mutableIntStateOf(0)
        private set

    fun requestTop() { topRequests++ }
}

/**
 * Scrolls [state] to the top when the page's tab is tapped again (docs/design.md). A request
 * made while the page was away is not replayed when it comes back.
 */
@Composable
fun ScrollToTopOnReselect(state: LazyListState) {
    val collapse = LocalPageCollapse.current ?: return
    val requests = collapse.topRequests
    var handled by rememberSaveable { mutableIntStateOf(requests) }
    LaunchedEffect(requests) {
        if (requests != handled) {
            handled = requests
            state.animateScrollToItem(0)
            collapse.reset()
        }
    }
}

/** One [PageCollapse] per page; [key] is the page. */
@Composable
fun rememberPageCollapse(key: Any?): PageCollapse {
    val range = with(LocalDensity.current) { COLLAPSE_RANGE.toPx() }
    return remember(key, range) { PageCollapse(range) }
}

/** One [PageCollapse] for each page of the home, kept while the home lives. */
@Composable
fun rememberPageCollapses(): Map<HomeTab, PageCollapse> {
    val range = with(LocalDensity.current) { COLLAPSE_RANGE.toPx() }
    return remember(range) { HomeTab.entries.associateWith { PageCollapse(range) } }
}

/** The page's collapse, for its header; null outside the home shell (the header stays large). */
val LocalPageCollapse = staticCompositionLocalOf<PageCollapse?> { null }

private val COLLAPSE_RANGE = 56.dp

/**
 * The large-title header of the four tabs other than the chat (docs/design.md): the drawer's
 * "≡" (a back arrow inside a sub-view), the title on the left, at most two icon buttons and a
 * "…" on the right. It never scrolls away: as the list moves the title shrinks from
 * `headlineSmall` to `titleMedium` and a hairline appears under it. [overline] names the page
 * above a sub-view's title ("Tasks" over "Calendar").
 */
@Composable
fun MusePageHeader(
    title: String,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier,
    isRoot: Boolean = true,
    navigateLabel: String = stringResource(if (isRoot) R.string.nm_open_drawer else R.string.nm_back),
    overline: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val collapse = LocalPageCollapse.current?.fraction ?: 0f
    val style = lerp(MaterialTheme.typography.headlineSmall, MaterialTheme.typography.titleMedium, collapse)
    Column(modifier.fillMaxWidth().background(ChatColors.background).statusBarsPadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp, vertical = lerp(8.dp, 0.dp, collapse)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onNavigate) {
                Icon(if (isRoot) Icons.Outlined.Menu else Icons.AutoMirrored.Outlined.ArrowBack, navigateLabel)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                if (overline != null && collapse < 0.5f) {
                    Text(overline, style = MaterialTheme.typography.labelSmall, color = MuseTones.muted, maxLines = 1)
                }
                Text(
                    title,
                    style = style,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            actions()
        }
        HorizontalDivider(color = MuseTones.hairline.copy(alpha = collapse))
    }
}

/** An icon button in a page header: a 48 dp target, a 22 dp glyph, a name for TalkBack. */
@Composable
fun MuseHeaderAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp)) }
}

/**
 * The top bar of a secondary page (Goals, Library, Ideas from the drawer; docs/design.md): back,
 * the title, at most two actions. The bar under it is hidden while the page shows.
 */
@Composable
fun MuseSecondaryTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    io.github.nanomuse.ui.muse.MuseTopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
        modifier = Modifier.background(ChatColors.background),
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nm_back))
            }
        },
        actions = actions,
    )
}
