package io.github.nanomuse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.speech.ReplySpeechControls
import io.github.nanomuse.speech.ReplySpeechStatus
import java.text.NumberFormat
import java.util.Locale

/** 当前回复的朗读状态和以整数百分比表示的正文位置。 */
@Immutable
internal data class NmReplyPlaybackState(val status: ReplySpeechStatus, val textPercent: Int)

/** 仅在这条回复的朗读状态或显示的百分比改变时刷新操作行。 */
@Composable
internal fun rememberReplyPlaybackState(
    speech: NmReplySpeech,
    messageId: String,
    answer: String,
    bookmarkMessageId: String,
): State<NmReplyPlaybackState> {
    val revision = speech.revision.collectAsState()
    return remember(revision, speech, messageId, answer, bookmarkMessageId) {
        derivedStateOf(structuralEqualityPolicy()) {
            revision.value
            val status = speech.status(messageId, answer, bookmarkMessageId = bookmarkMessageId)
            val percent = when (status) {
                ReplySpeechStatus.PLAYING, ReplySpeechStatus.PAUSED ->
                    (speech.progress(messageId, answer, bookmarkMessageId = bookmarkMessageId) * 100)
                        .toInt().coerceIn(0, 100)
                ReplySpeechStatus.IDLE, ReplySpeechStatus.COMPLETED -> 0
            }
            NmReplyPlaybackState(status, percent)
        }
    }
}

/** 胶囊只订阅控制状态，无需随正文进度重新绘制。 */
@Composable
internal fun rememberCapsuleReplyStatus(): State<ReplySpeechStatus?> {
    val playback = ReplySpeechControls.state.collectAsState()
    return remember(playback) {
        derivedStateOf(structuralEqualityPolicy()) { playback.value?.status }
    }
}

/** 回复操作行和播放胶囊使用相同的朗读动作图标与无障碍名称。 */
@Composable
internal fun NmReplyPlaybackButton(
    status: ReplySpeechStatus,
    enabled: Boolean = true,
    /** 回复下方的操作栏用小一号的格子，和复制、重新回答一致；播放胶囊保留48。 */
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val (icon, label) = when (status) {
        ReplySpeechStatus.IDLE -> Icons.AutoMirrored.Outlined.VolumeUp to R.string.nm_reply_read
        ReplySpeechStatus.PLAYING -> Icons.Outlined.Pause to R.string.nm_reply_speech_pause
        ReplySpeechStatus.PAUSED -> Icons.Outlined.PlayArrow to R.string.nm_reply_speech_resume
        ReplySpeechStatus.COMPLETED -> Icons.Outlined.Replay to R.string.nm_reply_speech_restart
    }
    val colors = MaterialTheme.colorScheme
    val active = status == ReplySpeechStatus.PLAYING || status == ReplySpeechStatus.PAUSED
    if (compact) {
        ReplyActionIcon(icon, stringResource(label), enabled = enabled, tint = if (active) colors.primary else null, onClick = onClick)
        return
    }
    val tint = if (active) colors.primary else colors.onSurfaceVariant
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.iconButtonColors(contentColor = tint),
    ) {
        Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(18.dp))
    }
}

/** 朗读期间显示正文位置，并提供从头朗读的入口。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NmReplyPlaybackDetails(playback: NmReplyPlaybackState, onRestart: () -> Unit) {
    val statusLabel = when (playback.status) {
        ReplySpeechStatus.PLAYING -> R.string.nm_reply_speech_reading_position
        ReplySpeechStatus.PAUSED -> R.string.nm_reply_speech_paused_position
        ReplySpeechStatus.IDLE, ReplySpeechStatus.COMPLETED -> return
    }
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val percentFormat = remember(locale) { NumberFormat.getPercentInstance(locale) }
    val position = remember(playback.textPercent, percentFormat) {
        percentFormat.format(playback.textPercent / 100.0)
    }
    FlowRow(
        modifier = Modifier.padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(statusLabel, position),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        TextButton(onClick = onRestart, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.nm_reply_speech_restart))
        }
    }
}
