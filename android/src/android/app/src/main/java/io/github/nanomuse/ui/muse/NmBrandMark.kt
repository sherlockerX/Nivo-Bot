package io.github.nanomuse.ui.muse

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.data.repository.AppIconRepository

/** 首次设置、权限提示和关于页展示当前款式的原图，避免使用通知的小尺寸蒙版。 */
@Composable
fun NmBrandMark(size: Dp = 104.dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val variant = remember(context) { AppIconRepository.current(context) }
    val shape = RoundedCornerShape(24)
    Image(
        painter = painterResource(variant.artworkRes),
        contentDescription = null,
        modifier = modifier.size(size).clip(shape)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    )
}
