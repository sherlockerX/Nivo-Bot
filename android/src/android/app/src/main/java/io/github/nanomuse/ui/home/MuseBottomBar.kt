package io.github.nanomuse.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import kotlinx.coroutines.delay
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import io.github.nanomuse.ui.chat.NM_CHAT_COMPOSER_BOTTOM_GAP

/**
 * nanoMuse's bottom bar: a floating frosted-glass pill, five glyphs, icons only. The pill blurs
 * whatever is behind it (Haze, in the Pixel taskbar's manner) and carries a hairline edge. The
 * current tab shows a filled glyph on a soft indicator pill that springs in; the others are
 * outlined. No labels: the fill and the indicator are the state; a long press shows the name,
 * and a ring around the Focus glyph shows a session running while another tab is in front.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MuseBottomBar(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    /** [rememberFocusRing]: how far the running focus session has come, null when none runs. */
    focusRing: Float? = null,
) {
    var shownName by remember { mutableStateOf<HomeTab?>(null) }
    val nameLift = with(LocalDensity.current) { 44.dp.roundToPx() }
    val barBackground = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f)
    val nmDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val window = LocalConfiguration.current
    val surroundExtent = maxOf(window.screenWidthDp, window.screenHeightDp).dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 12.dp)
            // The pill is as wide as the composer above it: the same 16 dp
            // margins ChatScreen gives the home composer, so the two capsules
            // stack with one edge. A wide screen caps it and centres it.
            .padding(horizontal = PILL_INSET),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                // widthIn before fillMaxWidth: the other way round the fill
                // pins the constraints and the cap has nothing to shrink.
                .widthIn(max = PILL_MAX_WIDTH)
                .fillMaxWidth()
                // Keep the chat surround outside the glass and its blur source.
                .then(
                    if (nmDark && selected == HomeTab.CHAT) {
                        Modifier.amoledNavPillSurround(
                            extent = surroundExtent,
                            topGap = NM_CHAT_COMPOSER_BOTTOM_GAP,
                        )
                    } else Modifier,
                )
                // Clip first: it must wrap the haze drawing, otherwise the
                // blurred rect paints unclipped and the pill's ends look square.
                .clip(CircleShape)
                // Sources: the blur takes exactly what the shell marks with hazeSource.
                .hazeBlur(
                    input = HazeInput.Sources(hazeState),
                    style = HazeBlurStyle {
                        backgroundColor(barBackground)
                        blurRadius(28.dp)
                        noiseFactor(0.08f)
                        colorEffects(emptyList())
                    },
                )
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    shape = CircleShape,
                )
                .padding(horizontal = 14.dp, vertical = PILL_PADDING_V),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeTab.entries.filter { it.inBar }.forEach { tab ->
                // Five slots share the pill's width; the indicator disc keeps
                // its 60 x 46 inside the slot (narrower only when the slot is).
                MuseTabSlot(
                    tab = tab,
                    selected = selected,
                    focusRing = focusRing,
                    isNameShown = shownName == tab,
                    onNameShown = { shown -> shownName = if (shown) tab else shownName.takeIf { it != tab } },
                    onSelect = onSelect,
                    nameAlignment = Alignment.TopCenter,
                    nameOffset = IntOffset(0, -nameLift),
                    modifier = Modifier.weight(1f).height(TAB_HEIGHT),
                )
            }
        }
    }
}

/**
 * The bar on a wide window (840 dp and wider, docs/design.md): the same five glyphs down the
 * left edge on the page's own background, with a hairline between it and the page. It stays
 * while a secondary page or a sub-page is open; a long press shows the name beside the glyph.
 */
@Composable
fun MuseNavRail(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
    modifier: Modifier = Modifier,
    focusRing: Float? = null,
) {
    var shownName by remember { mutableStateOf<HomeTab?>(null) }
    val nameShift = with(LocalDensity.current) { (RAIL_WIDTH + 4.dp).roundToPx() }
    val hairline = MuseTones.hairline
    Column(
        modifier = modifier
            .fillMaxHeight()
            .drawBehind {
                val x = size.width - 0.5.dp.toPx()
                drawLine(hairline, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
            }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .width(RAIL_WIDTH)
            .selectableGroup(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        HomeTab.entries.filter { it.inBar }.forEach { tab ->
            MuseTabSlot(
                tab = tab,
                selected = selected,
                focusRing = focusRing,
                isNameShown = shownName == tab,
                onNameShown = { shown -> shownName = if (shown) tab else shownName.takeIf { it != tab } },
                onSelect = onSelect,
                nameAlignment = Alignment.CenterStart,
                nameOffset = IntOffset(nameShift, 0),
                modifier = Modifier.width(RAIL_WIDTH).height(TAB_HEIGHT),
            )
        }
    }
}

/**
 * One glyph of the bar or the rail: the filled glyph on the ink disc when it is the current tab,
 * the outlined one otherwise, the focus ring when a session runs behind another tab, and the
 * name in a capsule for a moment after a long press.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MuseTabSlot(
    tab: HomeTab,
    selected: HomeTab,
    focusRing: Float?,
    isNameShown: Boolean,
    onNameShown: (Boolean) -> Unit,
    onSelect: (HomeTab) -> Unit,
    nameAlignment: Alignment,
    nameOffset: IntOffset,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    // The selected tab: a white disc with a black glyph in the dark theme,
    // inverted in light. Follows the chat background, not the system setting,
    // since the app has its own theme override.
    val nmDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val nmSelectedBg = if (nmDark) Color.White else Color.Black
    val nmSelectedFg = if (nmDark) Color.Black else Color.White
    val isSelected = tab == selected
    val indicator by animateColorAsState(
        targetValue = if (isSelected) nmSelectedBg
        else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "nmTabIndicator",
    )
    val name = stringResource(tab.label)
    // The ring: a focus session runs while another tab is showing.
    val ring = focusRing?.takeIf { tab == HomeTab.FOCUS && !isSelected }
    Box(
        modifier = modifier
            // a tab for TalkBack, with its state: the glyph alone would read as a
            // plain button and the current one as any other
            .semantics { role = Role.Tab; this.selected = isSelected }
            // No labels in the bar: a long press shows the name above the glyph.
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClickLabel = name,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onNameShown(true)
                },
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    onSelect(tab)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = TAB_WIDTH)
                .fillMaxWidth()
                .height(TAB_HEIGHT)
                .clip(CircleShape)
                .background(indicator),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isSelected) tab.selectedIcon else tab.icon,
                contentDescription = name,
                tint = if (isSelected) nmSelectedFg
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(26.dp)
                    .then(if (ring != null) Modifier.focusRing(ring, MuseTones.hairline, MuseTones.action) else Modifier),
            )
        }
        if (isNameShown) {
            Popup(
                alignment = nameAlignment,
                offset = nameOffset,
                onDismissRequest = { onNameShown(false) },
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.labelLarge,
                    color = nmSelectedFg,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(nmSelectedBg)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            LaunchedEffect(tab) {
                delay(1_500)
                onNameShown(false)
            }
        }
    }
}

/** A ring a little outside the glyph: the track in hairline, the progress in the accent from the top. */
private fun Modifier.focusRing(progress: Float, track: Color, color: Color): Modifier = drawBehind {
    val stroke = 2.5.dp.toPx()
    val radius = size.minDimension / 2 + 5.dp.toPx()
    val topLeft = Offset(center.x - radius, center.y - radius)
    val arc = Size(radius * 2, radius * 2)
    drawCircle(track, radius = radius, style = Stroke(stroke))
    drawArc(color, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false,
        topLeft = topLeft, size = arc, style = Stroke(stroke, cap = StrokeCap.Round))
}

/** The composer's horizontal margin in the home shell (ChatScreen, `nmPill`). */
private val PILL_INSET = 16.dp

/** Wider screens get a centred pill of this width, not a bar across the window. */
private val PILL_MAX_WIDTH = 420.dp

/** Vertical padding inside the pill; the bar's height follows from it (46 + 2 x 6 = 58). */
private val PILL_PADDING_V = 6.dp

/** The indicator disc behind the selected glyph. */
private val TAB_WIDTH = 60.dp
private val TAB_HEIGHT = 46.dp

/** The rail's width on a wide window: the indicator disc and a margin either side. */
private val RAIL_WIDTH = 80.dp
