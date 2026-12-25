package io.github.nanomuse.ui.muse

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.AppIconRepository
import com.openminis.app.data.repository.AppIconRepository.Variant

/** 切换桌面入口，单独设置的通知图标仍使用自己的选择。 */
@Composable
internal fun NivoIconPicker() {
    val context = LocalContext.current
    var selected by remember(context) { mutableStateOf(AppIconRepository.current(context)) }
    val choose: (Variant) -> Unit = { variant ->
        if (selected != variant) {
            if (AppIconRepository.apply(context, variant)) {
                selected = variant
            } else {
                Toast.makeText(context, R.string.nm_icon_switch_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    NivoIconOptions(selected, choose)
}

/** 桌面和通知复用同一组原图，窄屏或大字号下自动分行。 */
@Composable
internal fun NivoIconOptions(selected: Variant, choose: (Variant) -> Unit) {
    val minWidth = 62.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val gap = 6.dp
    BoxWithConstraints(Modifier.fillMaxWidth().padding(10.dp)) {
        val columns = when {
            maxWidth >= minWidth * 5 + gap * 4 -> 5
            maxWidth >= minWidth * 3 + gap * 2 -> 3
            maxWidth >= minWidth * 2 + gap -> 2
            else -> 1
        }
        val tileWidth = ((maxWidth - gap * (columns - 1)) / columns).coerceAtMost(100.dp)
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Variant.entries.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { variant ->
                        IconOption(variant, variant == selected, Modifier.width(tileWidth)) { choose(variant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun IconOption(variant: Variant, isSelected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24)
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.clip(RoundedCornerShape(16.dp))
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box {
            Image(
                painter = painterResource(variant.artworkRes),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).border(
                    width = if (isSelected) 2.dp else 0.5.dp,
                    color = if (isSelected) colors.primary else colors.outlineVariant,
                    shape = shape,
                ),
            )
            if (isSelected) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.align(Alignment.BottomEnd).size(19.dp)
                        .background(Color.White, CircleShape),
                )
            }
        }
        Text(
            text = stringResource(variant.labelRes),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isSelected) colors.primary else colors.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}
