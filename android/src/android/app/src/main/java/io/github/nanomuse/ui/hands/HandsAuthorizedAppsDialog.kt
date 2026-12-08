package io.github.nanomuse.ui.hands

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.hands.HandsApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 多选明确授权的应用，取消授权立即沿用宿主撤销策略。 */
@Composable
internal fun HandsAuthorizedAppsDialog(allowed: Set<String>, isUpdating: Boolean,
    onDismiss: () -> Unit, onChange: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var apps by remember { mutableStateOf<List<HandsApps.App>?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    // 搜索只过滤可见项，授权集合始终由宿主按包名保存。
    val visibleApps = remember(apps, searchQuery) {
        val query = searchQuery.trim()
        apps.orEmpty().filter { app ->
            query.isEmpty() || app.label.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
        }
    }
    LaunchedEffect(context) { apps = withContext(Dispatchers.IO) { HandsApps.launchable(context) } }
    LaunchedEffect(searchQuery) { listState.scrollToItem(0) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.nm_screen_apps)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.nm_screen_done)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.nm_screen_apps_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.nm_screen_apps_search_clear))
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                )
                Text(stringResource(R.string.nm_screen_apps_count, allowed.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (apps == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (apps != null && visibleApps.isEmpty()) {
                    Text(stringResource(if (apps.orEmpty().isEmpty()) R.string.nm_screen_apps_empty
                        else R.string.nm_screen_apps_no_matches))
                }
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 420.dp), state = listState) {
                    items(visibleApps, key = { it.packageName }) { app ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = app.packageName in allowed,
                            enabled = !isUpdating, role = Role.Checkbox,
                            onValueChange = { onChange(app.packageName, it) }).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = app.packageName in allowed, onCheckedChange = null,
                                enabled = !isUpdating)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        })
}
