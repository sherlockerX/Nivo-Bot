package io.github.nanomuse.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.openminis.app.ui.theme.ChatColors

/**
 * The few neutrals Muse's pages are built from. OpenMinis' Material scheme uses iOS grouped
 * colours (`surface` is the grey page, `surfaceVariant` the white card), which is the opposite
 * of what a Muse page needs, so the shell names its own.
 */
object MuseTones {
    private val dark: Boolean
        @Composable @ReadOnlyComposable get() = ChatColors.background.luminance() < 0.5f

    /** True in the dark theme (the chat palette's, which follows the in-app override). */
    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = dark

    /** Cards, pills, round buttons, sheets, the drawer. */
    val surface: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF1C1C1E) else Color.White

    /** A selected row, the active segment, the disc under the face. */
    val fill: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF2A2A2E) else Color(0xFFF1F1F4)

    /** The agent's message bubble and the composer pill (Muse: #E9EAEC on #FCFCFC). */
    val bubble: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF26262A) else Color(0xFFE9EAEC)

    /** The warm disc under the face (Muse's is a shade warmer than its greys). */
    val disc: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF2A2A2E) else Color(0xFFF1EFEB)

    /** Hairlines and row separators. */
    val hairline: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF3A3A3C) else Color(0xFFE5E5EA)

    /** The grey canvas a page of white cards sits on (the feed). */
    val canvas: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF000000) else Color(0xFFF3F3F5)

    /**
     * The brand accent: links, the status line, progress, switches and small selected marks
     * (docs/design.md). The same blue as the theme's primary, lighter in the dark theme.
     */
    val action: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF58A6FF) else Color(0xFF015CFB)

    /** Secondary text and timestamps; 4.5:1 or better on [canvas] and [surface] in both themes. */
    val muted: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF9D9DA4) else Color(0xFF6B6B71)

    /** Errors, destructive actions, a failed run. */
    val danger: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFFF453A) else Color(0xFFD70015)

    /** Done, connected, a finished run. */
    val success: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF30D158) else Color(0xFF1F7A3D)

    /** Waiting, running, needs a look. */
    val warning: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFFFD60A) else Color(0xFFB25000)

    /** The primary button, the send key, your message pill, the bar's selected tab: black in light, white in dark. */
    val ink: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color.White else Color.Black

    /** Text and glyphs on [ink]. */
    val onInk: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color.Black else Color.White

    /** A filled card, a chip, a secondary button on the white or black canvas (surface-2 in docs/design.md). */
    val surface2: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)

    /** Stable group identity, not its name or list position, chooses the drawer capsule's tint. */
    internal fun groupHeaderColors(groupId: String?, dark: Boolean): MuseGroupColors {
        if (groupId == null || groupId == io.github.nanomuse.chat.GroupNamePolicy.SYSTEM_ID) {
            return if (dark) MuseGroupColors(Color(0xFF26262A), Color(0xFFD0D0D6))
                else MuseGroupColors(Color(0xFFF2F2F7), Color(0xFF50505A))
        }
        val palette = if (dark) darkGroups else lightGroups
        return palette[(groupId.hashCode().toLong() and 0xFFFFFFFFL).rem(palette.size).toInt()]
    }

    private val lightGroups = listOf(
        MuseGroupColors(Color(0xFFE8EFF8), Color(0xFF344B6B)),
        MuseGroupColors(Color(0xFFE7F2EB), Color(0xFF315C46)),
        MuseGroupColors(Color(0xFFF1EBF6), Color(0xFF5D456D)),
        MuseGroupColors(Color(0xFFF9EFE0), Color(0xFF6C522C)),
    )
    private val darkGroups = listOf(
        MuseGroupColors(Color(0xFF1C2A3C), Color(0xFFBDD2EC)),
        MuseGroupColors(Color(0xFF1B3027), Color(0xFFB5DCC6)),
        MuseGroupColors(Color(0xFF2E2437), Color(0xFFD5C1E4)),
        MuseGroupColors(Color(0xFF362B1D), Color(0xFFE7D1AE)),
    )

    private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}

internal data class MuseGroupColors(val container: Color, val content: Color)
