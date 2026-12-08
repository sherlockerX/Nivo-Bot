package io.github.nanomuse.ui.library

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.openminis.app.R
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.sandbox.FileItem
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.library.LibraryEntry
import io.github.nanomuse.library.LibraryIndex
import io.github.nanomuse.library.LibraryKind
import io.github.nanomuse.ui.home.relativeDay

/**
 * Muse's Library: a two-way segmented control (artifacts / media) over what the agent made,
 * newest first, with Muse's empty states. Rows open the existing file preview; long-press
 * shares or jumps to the conversation the file came from.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryTab(
    header: @Composable () -> Unit,
    chatRepository: ChatRepository,
    onPreview: (FileItem) -> Unit,
    onOpenSession: (String) -> Unit,
    bottomInset: Dp = 0.dp,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val accountEpoch by io.github.nanomuse.account.AccountData.epoch.collectAsState()
    var segment by rememberSaveable { mutableStateOf(0) }
    var entries by remember(accountEpoch) { mutableStateOf<List<LibraryEntry>?>(null) }
    var scanFailed by remember(accountEpoch) { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }

    // Rescan whenever the tab comes back to the foreground: the agent may have written
    // something while the user was in the chat.
    LaunchedEffect(lifecycleOwner, accountEpoch, retry) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            scanFailed = false
            try {
                val operation = io.github.nanomuse.account.AccountData.captureOperation()
                val owner = io.github.nanomuse.account.AccountData.key(context)
                val found = LibraryIndex.scan(context, chatRepository)
                operation.requireCurrent()
                entries = found
                io.github.nanomuse.ui.home.LibrarySeen.mark(context, owner)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { scanFailed = true }
        }
    }

    val shown = remember(entries, segment) {
        val kind = if (segment == 0) LibraryKind.ARTIFACT else LibraryKind.MEDIA
        entries.orEmpty().filter { it.kind == kind }
    }

    // The header stays put above the list; the list scrolls under it.
    Column(Modifier.fillMaxSize().background(ChatColors.background)) {
    header()
    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 24.dp + bottomInset),
    ) {
        item(key = "segments") {
            Segmented(
                labels = listOf(stringResource(R.string.nm_library_artifacts), stringResource(R.string.nm_library_media)),
                selected = segment,
                onSelect = { segment = it },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        if (scanFailed) {
            item(key = "error") {
                io.github.nanomuse.ui.home.MuseErrorState(stringResource(R.string.nm_library_scan_failed), onRetry = { retry += 1 })
            }
        } else if (entries == null) {
            // still scanning: grey rows where the files will be, not a blank page
            item(key = "loading") { io.github.nanomuse.ui.home.MuseLoadingRows() }
        } else if (shown.isEmpty()) {
            item(key = "empty") {
                io.github.nanomuse.ui.home.MuseEmptyState(
                    Icons.AutoMirrored.Outlined.LibraryBooks,
                    stringResource(if (segment == 0) R.string.nm_library_empty_artifacts_title else R.string.nm_library_empty_media_title),
                    body = stringResource(if (segment == 0) R.string.nm_library_empty_artifacts_body else R.string.nm_library_empty_media_body),
                )
            }
        } else {
            items(shown, key = { it.item.file.absolutePath }) { entry ->
                LibraryRow(entry = entry, onClick = { onPreview(entry.item) }, onOpenSession = onOpenSession)
            }
        }
    }
    }
}

/** Muse's pill-shaped two-way control: white track with a hairline, grey pill on the active side. */
@Composable
fun Segmented(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(CircleShape)
            .border(BorderStroke(1.dp, io.github.nanomuse.ui.home.MuseTones.hairline), CircleShape)
            .background(io.github.nanomuse.ui.home.MuseTones.surface)
            .padding(4.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val active = i == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(if (active) io.github.nanomuse.ui.home.MuseTones.fill else io.github.nanomuse.ui.home.MuseTones.surface)
                    // a tab with its state for TalkBack, not a bare clickable box
                    .semantics { this.selected = active }
                    .clickable(role = androidx.compose.ui.semantics.Role.Tab) { onSelect(i) },
            ) {
                Text(
                    label,
                    fontSize = MaterialTheme.typography.labelLarge.fontSize,
                    maxLines = 1,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private fun iconFor(item: FileItem): ImageVector = when (item.iconRes) {
    "text" -> Icons.Outlined.Description
    "code" -> Icons.Outlined.Code
    "terminal" -> Icons.Outlined.Terminal
    "image" -> Icons.Outlined.Image
    "audio" -> Icons.Outlined.AudioFile
    "video" -> Icons.Outlined.VideoFile
    "archive" -> Icons.Outlined.Archive
    "pdf" -> Icons.Outlined.PictureAsPdf
    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryRow(entry: LibraryEntry, onClick: () -> Unit, onOpenSession: (String) -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val item = entry.item
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = { menu = true })
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(io.github.nanomuse.ui.home.MuseTones.fill),
                contentAlignment = Alignment.Center,
            ) {
                if (item.isImageFile) {
                    AsyncImage(model = item.file, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                } else {
                    Icon(iconFor(item), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    item.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        relativeDay(context, item.modifiedMs),
                        android.text.format.Formatter.formatShortFileSize(LocalContext.current, item.size),
                        entry.sessionTitle ?: if (entry.sessionId == null) stringResource(R.string.nm_library_from_shared) else null,
                    ).joinToString(" · "),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.nm_library_share)) },
                onClick = {
                    menu = false
                    runCatching {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", item.file)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = context.contentResolver.getType(uri) ?: "*/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, item.name))
                    }.onFailure { Toast.makeText(context, context.getString(R.string.nm_library_share_failed), Toast.LENGTH_SHORT).show() }
                },
            )
            entry.sessionId?.let { sid ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.nm_library_open_chat)) },
                    onClick = { menu = false; onOpenSession(sid) },
                )
            }
        }
    }
}
