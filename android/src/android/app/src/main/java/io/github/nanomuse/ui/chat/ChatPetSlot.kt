package io.github.nanomuse.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nanomuse.ui.avatar.AgentAvatar
import io.github.nanomuse.ui.avatar.AgentAvatarDisc
import io.github.nanomuse.ui.avatar.AgentMood
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce

/** 收起时立即让出位置，等拖动和惯性滚动都结束后再移除视频视图。 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
internal fun ChatPetSlot(
    mood: AgentMood,
    size: Dp,
    collapsed: Boolean,
    disc: Boolean,
    state: LazyListState,
    gesture: ChatReadGesture,
    description: String,
    onClick: () -> Unit,
) {
    var retain by remember(state) { mutableStateOf(!collapsed) }
    LaunchedEffect(state, collapsed) {
        if (!collapsed) {
            retain = true
        } else if (retain) {
            snapshotFlow { gesture.isPressed || state.isScrollInProgress }.debounce(280).first { !it }
            retain = false
        }
    }
    val compact = if (disc) 10.dp else 0.dp
    Box(Modifier.height(if (collapsed) compact else size).clipToBounds()) {
        if (!collapsed || retain) {
            val frame = Modifier.then(if (collapsed) Modifier.clearAndSetSemantics { } else Modifier)
                .then(Modifier.graphicsLayer { alpha = if (collapsed) 0f else 1f })
                .then(Modifier.requiredSize(size))
            val click = onClick.takeUnless { collapsed }
            if (disc) AgentAvatarDisc(mood, size, frame, description, click)
            else AgentAvatar(mood, size, frame, description, click)
        }
    }
}
