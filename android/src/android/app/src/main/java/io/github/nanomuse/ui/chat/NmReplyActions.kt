package io.github.nanomuse.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.chat.ChatMessage
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.components.MinisMenu
import io.github.nanomuse.chat.ChatBranch
import io.github.nanomuse.chat.ConversationRunLedger
import io.github.nanomuse.chat.TurnTimingStore
import io.github.nanomuse.speech.ReplySpeechStatus
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a reply says, as Markdown: its text blocks in order, or the whole content for older rows. */
internal fun replyMarkdown(reply: ChatMessage): String =
    reply.toolBlocks.filter { it.kind == "text" && it.content.isNotEmpty() }
        .joinToString("\n\n") { it.content }
        .ifEmpty { reply.content }

/** One action cell under a reply. Compose widens the touch area of a 40dp target to 48dp. */
private val REPLY_ACTION_CELL = 40.dp
private val REPLY_ACTION_GLYPH = 18.dp
/** The assistant bubble's text inset (NmAssistantBubble pads 14dp). */
private val BUBBLE_TEXT_INSET = 14.dp
/** How far the row tucks up under the reply, so the icons read as part of it rather than the next turn. */
private val REPLY_ACTION_TUCK = 6.dp

/**
 * 回复下方的操作栏：常显复制、朗读和（最新一条）重新回答，书签、分支和分享收进“更多”。
 * 第一个图标与气泡正文左缘对齐，紧贴在气泡下方；本轮用时跟在图标后面，不单独占一行。
 * 回复生成期间暂时禁用会改变对话的操作。
 */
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
    /** 回复画在灰色气泡里（主界面外壳）时为真，图标对齐气泡内的正文；否则对齐正文本身。 */
    bubbled: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val markdown = remember(reply) { replyMarkdown(reply) }
    val answer = remember(reply.toolBlocks, reply.content) { answerText(reply.toolBlocks, reply.content) }
    val bookmarkMessageId = reply.sourceDbIds.lastOrNull() ?: reply.id
    val playback by rememberReplyPlaybackState(speech, reply.id, answer, bookmarkMessageId)
    val anchor = rememberMessageAnchor(viewModel.currentSessionId, reply)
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
    var menu by remember { mutableStateOf(false) }
    var sharingImage by remember { mutableStateOf(false) }
    var branching by remember { mutableStateOf(false) }
    val timingRevision by TurnTimingStore.revision.collectAsState()
    val elapsed = remember(reply.id, reply.sourceDbIds, timingRevision) {
        TurnTimingStore.elapsedForMessage(reply.sourceDbIds + reply.id.substringBefore('#'))
    }
    val glyphInset = (REPLY_ACTION_CELL - REPLY_ACTION_GLYPH) / 2

    Column(
        Modifier
            .offset(x = (if (bubbled) BUBBLE_TEXT_INSET else 0.dp) - glyphInset)
            .tuckUp(REPLY_ACTION_TUCK),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ReplyActionIcon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, stringResource(R.string.nm_reply_copy)) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("reply", markdown))
                copied = true
            }
            NmReplyPlaybackButton(status = playback.status, enabled = answer.isNotBlank(), compact = true) {
                when (speech.status(reply.id, answer, bookmarkMessageId = bookmarkMessageId)) {
                    ReplySpeechStatus.PLAYING -> speech.pause()
                    ReplySpeechStatus.IDLE, ReplySpeechStatus.PAUSED ->
                        speech.read(reply.id, answer, bookmarkMessageId = bookmarkMessageId)
                    ReplySpeechStatus.COMPLETED ->
                        speech.restart(reply.id, answer, bookmarkMessageId = bookmarkMessageId)
                }
            }
            if (latest && question != null) {
                ReplyActionIcon(Icons.Outlined.Refresh, stringResource(R.string.nm_reply_regenerate), enabled = !busy) {
                    onMutate { viewModel.retryFromMessage(question.id) }
                }
            }
            // 已加书签的回复在栏里留一个实心标记，点一下取消；没加时入口在“更多”里。
            if (anchor.saved) {
                ReplyActionIcon(Icons.Outlined.Bookmark, stringResource(R.string.nm_anchor_remove),
                    enabled = anchor.enabled, tint = MuseTones.action, onClick = anchor.toggle)
            }
            Box {
                ReplyActionIcon(Icons.Outlined.MoreHoriz, stringResource(R.string.nm_more)) { menu = true }
                MinisMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!anchor.saved) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.nm_anchor_add)) },
                            leadingIcon = { Icon(Icons.Outlined.BookmarkBorder, contentDescription = null) },
                            enabled = anchor.enabled,
                            onClick = {
                                menu = false
                                anchor.toggle()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_reply_branch)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.CallSplit, contentDescription = null) },
                        enabled = !busy && !branching,
                        onClick = {
                            menu = false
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
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_reply_share_image)) },
                        leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                        onClick = {
                            menu = false
                            sharingImage = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_reply_share_text)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.TextSnippet, contentDescription = null) },
                        onClick = {
                            menu = false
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
            elapsed?.let {
                Text(
                    stringResource(R.string.nm_turn_elapsed, ConversationRunLedger.elapsed(it)),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MuseTones.muted,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 4.dp),
                )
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

/** A plain glyph in a round 40dp cell, muted like secondary text; [tint] marks an active state. */
@Composable
internal fun ReplyActionIcon(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val color = tint ?: MuseTones.muted
    Box(
        modifier = Modifier
            .size(REPLY_ACTION_CELL)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = color.copy(alpha = if (enabled) color.alpha else 0.38f),
            modifier = Modifier.size(REPLY_ACTION_GLYPH),
        )
    }
}

/** Draws the content [by] higher and gives that height back to the list, keeping the touch cells whole. */
private fun Modifier.tuckUp(by: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val shift = by.roundToPx().coerceAtMost(placeable.height)
    layout(placeable.width, placeable.height - shift) { placeable.place(0, -shift) }
}
