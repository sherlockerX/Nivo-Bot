package io.github.nanomuse.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nanomuse.ui.home.MuseTones

/**
 * The pill's "+" and mic discs are 38dp; a one-line field is as tall, so its text sits on their
 * centre line. Compose still widens the discs' touch area to 48dp without growing the pill.
 */
private val PILL_CELL = 38.dp
/** Room between the "+" cell and the text, as in the pill before the redesign. */
private val PILL_TEXT_INSET = 12.dp

/**
 * The composer pill's text style: the line box is 24/16.5 at scale 1 and the glyphs sit in its
 * middle, so typed text and the placeholder share one baseline.
 */
fun nmPillTextStyle(base: TextStyle, scale: Float): TextStyle = base.copy(
    lineHeight = (24f * scale).sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/**
 * The field inside the composer pill. The text and the placeholder share one box: on one line the
 * box is as tall as the buttons beside it and centres them both; with more lines it grows upward
 * while the buttons stay on the bottom row, and the last line keeps their centre line.
 */
@Composable
fun NmPillFieldDecoration(
    showPlaceholder: Boolean,
    placeholder: String,
    textStyle: TextStyle,
    innerTextField: @Composable () -> Unit,
) {
    val line = with(LocalDensity.current) {
        if (textStyle.lineHeight.isSp) textStyle.lineHeight.toDp() else 24.dp
    }
    val vertical = ((PILL_CELL - line) / 2).coerceAtLeast(4.dp)
    Box(
        modifier = Modifier
            .heightIn(min = PILL_CELL)
            .padding(horizontal = PILL_TEXT_INSET, vertical = vertical),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (showPlaceholder) {
            Text(
                placeholder,
                style = textStyle.copy(color = MuseTones.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        innerTextField()
    }
}
