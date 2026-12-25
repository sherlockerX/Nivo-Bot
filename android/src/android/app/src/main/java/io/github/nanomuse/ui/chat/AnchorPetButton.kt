package io.github.nanomuse.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.avatar.AvatarStore
import io.github.nanomuse.avatar.OwnClip
import io.github.nanomuse.ui.avatar.AgentMood

/** 只取宠物的静态封面，避免在每个聊天页再创建一个播放器。 */
@Composable
internal fun AnchorPetButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val custom by AvatarStore.current.collectAsState()
    val posters by OwnClip.moodPosters.collectAsState()
    val poster by OwnClip.poster.collectAsState()
    val image = custom?.forMood(AgentMood.IDLE) ?: posters[AgentMood.IDLE] ?: poster
    val colors = MaterialTheme.colorScheme
    IconButton(onClick = onClick, modifier = modifier.size(48.dp)) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            val frame = Modifier.size(38.dp).shadow(2.dp, CircleShape)
                .background(colors.surface, CircleShape).padding(2.dp).clip(CircleShape)
                .background(colors.primaryContainer)
            if (image != null) {
                Image(image, null, frame, contentScale = ContentScale.Crop)
            } else {
                Image(painterResource(AgentMood.IDLE.drawable), null, frame, contentScale = ContentScale.Crop)
            }
            Icon(Icons.Outlined.Bookmark, stringResource(R.string.nm_anchors),
                modifier = Modifier.align(Alignment.BottomEnd).size(18.dp)
                    .background(colors.surface, CircleShape).padding(1.dp)
                    .background(colors.primary, CircleShape).padding(2.dp),
                tint = colors.onPrimary)
        }
    }
}
