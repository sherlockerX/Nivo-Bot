package io.github.nanomuse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.chat.ChatViewModel
import io.github.nanomuse.chat.ImageProcessingNote
import io.github.nanomuse.chat.ImageProcessingNotice
import io.github.nanomuse.chat.ImageProcessingReason
import io.github.nanomuse.chat.ScreenshotBudget

/** 只为本次用户输入受影响显示一次提醒，普通整理与压缩都留在执行详情。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImageProcessingNoticeEffect(
    viewModel: ChatViewModel,
    snackbarHostState: SnackbarHostState,
    isVisible: Boolean,
    hasError: Boolean,
) {
    val notice by viewModel.nmImageProcessingNotice.collectAsState()
    val context = LocalContext.current
    var details by remember(viewModel) { mutableStateOf<ImageProcessingNotice?>(null) }
    LaunchedEffect(viewModel, notice?.id, isVisible, hasError) {
        if (!isVisible) {
            details = null
            return@LaunchedEffect
        }
        val current = notice ?: return@LaunchedEffect
        if (hasError) {
            // 错误提示优先，相关图片说明仍可在执行记录查看，不在错误之后再排队提醒。
            viewModel.clearImageProcessingNotice(current.id)
            return@LaunchedEffect
        }
        try {
            val result = snackbarHostState.showSnackbar(
                message = context.getString(R.string.nm_images_input_affected, current.affectedInputCount),
                actionLabel = context.getString(R.string.nm_images_view_details),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                details = viewModel.nmImageProcessingNotice.value?.takeIf { it.id == current.id } ?: current
            }
        } finally {
            // 错误或切页中断时让出提示条，已经开始展示的提醒不再排队重播。
            viewModel.clearImageProcessingNotice(current.id)
        }
    }
    details?.takeIf { isVisible }?.let { current ->
        ModalBottomSheet(onDismissRequest = { details = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).padding(horizontal = 24.dp)) {
                item {
                    Text(stringResource(R.string.nm_images_details_title), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 12.dp))
                    Text(stringResource(R.string.nm_images_details_body), style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 16.dp))
                }
                itemsIndexed(current.notes) { _, note ->
                    ImageProcessingNoteText(note, current.userId, Modifier.padding(bottom = 16.dp))
                }
                item {
                    TextButton(onClick = { details = null }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.nm_images_close_details))
                    }
                }
            }
        }
    }
}

/** 在提示详情和思考与执行中复用同一套可本地化的原因说明。 */
@Composable
internal fun ImageProcessingNoteText(note: ImageProcessingNote, userId: String?, modifier: Modifier = Modifier) {
    val reason = when (note.reason) {
        ImageProcessingReason.TOOL_HISTORY_LIMIT -> stringResource(R.string.nm_images_reason_tool_limit, ScreenshotBudget.MAX_SCREENSHOTS)
        ImageProcessingReason.REQUEST_BYTES -> stringResource(R.string.nm_images_reason_request_bytes)
        ImageProcessingReason.ATTACHMENT_BYTES -> stringResource(R.string.nm_images_reason_attachment_bytes)
        ImageProcessingReason.SOURCE_BYTES -> stringResource(R.string.nm_images_reason_source_bytes)
        ImageProcessingReason.BATCH_BYTES -> stringResource(R.string.nm_images_reason_batch_bytes)
        ImageProcessingReason.READ_FAILED -> stringResource(R.string.nm_images_reason_read_failed)
        ImageProcessingReason.SOURCE_UNAVAILABLE -> stringResource(R.string.nm_images_reason_unavailable)
        ImageProcessingReason.COMPRESSED -> stringResource(R.string.nm_images_reason_compressed)
    }
    val source = stringResource(when {
        note.isToolImage -> R.string.nm_images_source_tool
        userId != null && note.userMessageId == userId -> R.string.nm_images_source_current
        else -> R.string.nm_images_source_attachment
    })
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(source, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        note.fileName?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        note.path?.let {
            Text(stringResource(R.string.nm_images_file_reference, it), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
