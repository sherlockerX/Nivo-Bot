package io.github.nanomuse.ui.focus

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R

/** 只绘制专注卡片，计时状态和刷新仍由调用方持有。 */
@Composable
internal fun FocusTimerCard(
    background: java.io.File?,
    title: String?,
    onPickTask: (() -> Unit)?,
    onChangeBackground: () -> Unit,
    modifier: Modifier = Modifier,
    clock: @Composable ColumnScope.() -> Unit,
) {
    val white = Color.White
    val shade = Color.Black
    Surface(shape = RoundedCornerShape(26.dp), modifier = modifier) {
        Box(Modifier.fillMaxWidth().heightIn(min = 220.dp)) {
            FocusLandscape(Modifier.matchParentSize())
            background?.let { coil.compose.AsyncImage(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, shade.copy(alpha = .6f)))))
            IconButton(onClick = onChangeBackground,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(48.dp)) {
                Icon(Icons.Outlined.Wallpaper, stringResource(R.string.nm_focus_change_background), tint = white,
                    modifier = Modifier.background(shade.copy(alpha = .3f), androidx.compose.foundation.shape.CircleShape).padding(7.dp).size(20.dp))
            }
            // Reserve the corner action above the content, including when status text wraps.
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 56.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                clock()
                val label = title ?: stringResource(R.string.nm_focus_choose_task)
                if (onPickTask != null) Row(Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = stringResource(R.string.nm_focus_choose_task), onClick = onPickTask)
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f, fill = false), color = white, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = white)
                } else Text(label, color = white, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 准备与进行中的时间共用同一套数字排版。 */
@Composable
internal fun FocusTimerDigits(value: String) {
    val style = MaterialTheme.typography.displayMedium.copy(
        fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    Text(value, modifier = Modifier.fillMaxWidth(), style = style, color = Color.White,
        maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = style.fontSize))
}
