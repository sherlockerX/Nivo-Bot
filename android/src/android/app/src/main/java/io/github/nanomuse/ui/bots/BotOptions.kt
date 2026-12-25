package io.github.nanomuse.ui.bots

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.bots.*
import io.github.nanomuse.ui.home.MuseTones

/** 写入与读取分组；启用向量检索时必须指定已经建立的索引空间。 */
@Composable
internal fun ToolAndSearchOptions(vm: BotWorkspace, spec: BotSpec, enabled: Boolean) {
    val tools = BotActions.labels
    Collapsible(Icons.Outlined.Build, R.string.nm_bot_consent, spec.permissions.count { it in tools }) {
        tools.forEach { (id, label) ->
            Choice(stringResource(label), id in spec.permissions, enabled) {
                val granted = if (id in vm.draft.permissions) vm.draft.permissions - id else vm.draft.permissions + id
                vm.draft = vm.draft.copy(permissions = granted)
            }
        }
    }
    Collapsible(Icons.Outlined.ManageSearch, R.string.nm_bot_vectors, if (spec.vector != null) 1 else 0) {
        Section(stringResource(R.string.nm_bot_query_note))
        Choice(stringResource(R.string.nm_bot_fallback), spec.vector == null, enabled) { vm.draft = vm.draft.copy(vector = null) }
        vm.indexed.values.distinct().forEach { space ->
            Choice(space.model + "\n" + space.endpoint, space == spec.vector, enabled) { vm.draft = vm.draft.copy(vector = space) }
        }
        vm.library.docs.forEach { doc ->
            TextButton(onClick = { vm.indexDoc = doc }, enabled = enabled) {
                Text(stringResource(R.string.nm_bot_build_index) + " · " + doc.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 在用户确认以前不向网络发送任何文档内容。 */
@Composable
internal fun VectorDialog(vm: BotWorkspace, doc: BotDoc) {
    val old = vm.indexed[doc.id]
    var selected by remember(doc.id) { mutableStateOf(old ?: vm.vectorOptions.firstOrNull()?.first) }
    var model by remember(selected) { mutableStateOf(selected?.model.orEmpty()) }
    val close = { vm.indexDoc = null }
    AlertDialog(onDismissRequest = close, title = { Text(doc.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.vectorOptions.isEmpty()) item { Text(stringResource(R.string.nm_bot_unavailable)) }
            items(vm.vectorOptions) { (space, label) ->
                Choice(label + "\n" + space.endpoint, selected?.provider == space.provider && selected?.endpoint == space.endpoint, true) {
                    selected = space
                }
            }
            if (selected != null) item {
                Field(model, R.string.scheduled_task_field_model) { model = it.take(200) }
                Text(stringResource(R.string.nm_bot_index_note), style = MaterialTheme.typography.bodySmall)
            }
            if (old != null) item {
                Text(old.model + "\n" + old.endpoint, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { close(); vm.mutate { clearIndex(doc.id) } }) {
                    Text(stringResource(R.string.common_remove) + " · " + stringResource(R.string.nm_bot_vectors))
                }
            }
        } }, confirmButton = {
            val space = selected
            TextButton(enabled = !vm.busy && model.isNotBlank() && space != null && vm.vectorOptions.any {
                it.first.provider == space.provider && it.first.endpoint == space.endpoint
            }, onClick = { if (space != null) vm.buildIndex(doc, space.copy(model = model.trim())) }) {
                Text(stringResource(R.string.nm_bot_build_index))
            }
        }, dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}
