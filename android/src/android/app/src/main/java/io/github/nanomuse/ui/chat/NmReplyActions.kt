package io.github.nanomuse.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.chat.ChatMessage
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.chat.ChatBranch
import io.github.nanomuse.chat.ConversationRunLedger
import io.github.nanomuse.chat.TurnTimingStore
import io.github.nanomuse.speech.ReplySpeechStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a reply says, as Markdown: its text blocks in order, or the whole content for older rows. */
internal fun replyMarkdown(reply: ChatMessage): String =
    reply.toolBlocks.filter { it.kind == "text" && it.content.isNotEmpty() }
        .joinToString("\n\n") { it.content }
        .ifEmpty { reply.content }

/**
 * 回复下方提供复制、朗读、重新生成、分支和分享操作。
 * 回复生成期间暂时禁用会改变对话的操作。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NmReplyActions(
    reply: ChatMessage,
    messages: List<ChatMessage>,
    viewModel: ChatViewModel,
    speech: NmReplySpeech,
    chatRepository: ChatRepository,
    busy: Boolean,
    /** 修改消息列表前先收起选区工具栏。 */
    onMutate: (() -> Unit) -> Unit,
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val markdown = remember(reply) { replyMarkdown(reply) }
    val answer = remember(reply.toolBlocks, reply.content) { answerText(reply.toolBlocks, reply.content) }
    val bookmarkMessageId = reply.sourceDbIds.lastOrNull() ?: reply.id
    val playback by rememberReplyPlaybackState(speech, reply.id, answer, bookmarkMessageId)
    val question = remember(reply.id, messages) {
        val at = messages.indexOfFirst { it.id == reply.id }
        if (at <= 0) null else messages.subList(0, at).lastOrNull { it.role == "user" }
    }
    val latest = messages.lastOrNull { it.role == "assistant" }?.id == reply.id
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    var shareMenu by remember { mutableStateOf(false) }
    var sharingImage by remember { mutableStateOf(false) }
    var branching by remember { mutableStateOf(false) }
    val timingRevision by TurnTimingStore.revision.collectAsState()
    val elapsed = remember(reply.id, reply.sourceDbIds, timingRevision) {
        TurnTimingStore.elapsedForMessage(reply.sourceDbIds + reply.id.substringBefore('#'))
    }

    Column {
        elapsed?.let {
            Text(
                stringResource(R.string.nm_turn_elapsed, ConversationRunLedger.elapsed(it)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(modifier = Modifier.padding(start = 2.dp, bottom = 4.dp)) {
            MessageAnchorButton(viewModel.currentSessionId, reply)
            ActionIcon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, stringResource(R.string.nm_reply_copy)) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("reply", markdown))
                copied = true
            }
            NmReplyPlaybackButton(status = playback.status, enabled = answer.isNotBlank()) {
                when (speech.status(reply.id, answer, bookmarkMessageId = bookmarkMessageId)) {
                    ReplySpeechStatus.PLAYING -> speech.pause()
                    ReplySpeechStatus.IDLE, ReplySpeechStatus.PAUSED ->
                        speech.read(reply.id, answer, bookmarkMessageId = bookmarkMessageId)
                    ReplySpeechStatus.COMPLETED ->
                        speech.restart(reply.id, answer, bookmarkMessageId = bookmarkMessageId)
                }
            }
            if (latest && question != null) {
                ActionIcon(Icons.Outlined.Refresh, stringResource(R.string.nm_reply_regenerate), enabled = !busy) {
                    onMutate { viewModel.retryFromMessage(question.id) }
                }
            }
            ActionIcon(Icons.AutoMirrored.Outlined.CallSplit, stringResource(R.string.nm_reply_branch), enabled = !busy && !branching) {
                branching = true
                scope.launch {
                    val made = runCatching { branch(context, viewModel, chatRepository, reply, question) }.getOrNull()
                    branching = false
                    if (made == null) {
                        Toast.makeText(context, R.string.nm_reply_branch_failed, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, R.string.nm_reply_branch_done, Toast.LENGTH_SHORT).show()
                        onOpenSession(made)
                    }
                }
            }
            Box {
                ActionIcon(Icons.Outlined.Share, stringResource(R.string.nm_reply_share)) { shareMenu = true }
                DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_reply_share_image)) },
                        leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                        onClick = {
                            shareMenu = false
                            sharingImage = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_reply_share_text)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.TextSnippet, contentDescription = null) },
                        onClick = {
                            shareMenu = false
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, markdown)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(send, context.getString(R.string.nm_reply_share_text)))
                            }
                        },
                    )
                }
            }
        }
        NmReplyPlaybackDetails(playback) {
            speech.restart(reply.id, answer, bookmarkMessageId = bookmarkMessageId)
        }
    }
    if (sharingImage) {
        NmReplyShareDialog(question = question?.content, answer = markdown, onDismiss = { sharingImage = false })
    }
}

/** Makes the branch and returns its id; null when the chat has not been saved yet or there is nothing to copy. */
private suspend fun branch(
    context: Context,
    viewModel: ChatViewModel,
    chatRepository: ChatRepository,
    reply: ChatMessage,
    question: ChatMessage?,
): String? {
    val sessionId = viewModel.realSessionId.ifEmpty { return null }
    viewModel.nmLoadAllMessages() // 分支按整段用户消息计数定位
    val history = viewModel.messages.value
    val at = history.indexOfFirst { it.id == reply.id }
    if (at < 0) return null
    val turns = history.subList(0, at + 1).count { it.role == "user" && !it.isQueued }
    // Named after the question that led here; the main chat's own title says little about one turn.
    val topic = question?.content?.trim()?.take(20).orEmpty()
        .ifEmpty { chatRepository.getSession(sessionId)?.title?.trim().orEmpty() }
    val title = if (topic.isEmpty()) {
        context.getString(R.string.nm_reply_branch_untitled)
    } else {
        context.getString(R.string.nm_reply_branch_title, topic)
    }
    return ChatBranch.create(chatRepository, sessionId, turns, title)
}

@Composable
private fun ActionIcon(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(
            icon,
            contentDescription = label,
            tint = ChatColors.secondaryText.copy(alpha = if (enabled) 1f else 0.4f),
            modifier = Modifier.size(18.dp),
        )
    }
}
