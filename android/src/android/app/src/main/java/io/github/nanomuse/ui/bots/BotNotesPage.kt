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

import java.text.DateFormat
import java.util.Date

/** 记忆单独审核，支持检索、停用、到期、置顶和永久删除。 */
@Composable
internal fun NotesPage(vm: BotWorkspace) {
    val current = vm.note
    val projects = vm.library.projects.filter { vm.selected in it.roles }
    if (current != null) {
        EditNote(vm, current, projects)
        return
    }
    var search by remember { mutableStateOf("") }
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Section(stringResource(R.string.nm_bot_limit_note)) }
        item { Field(search, R.string.nm_drawer_search) { search = it } }
        item { BotRow(Icons.Outlined.Add, stringResource(R.string.nm_bot_note), onOpen = { vm.note = BotNote() }) }
        items(vm.notes.filter { it.body.contains(search.trim(), true) }.sortedByDescending { it.pinned }, key = { it.id }) { note ->
            val project = projects.firstOrNull { it.id == note.project }
            val detail = buildList {
                if (note.project.isNotBlank()) add(project?.name ?: stringResource(R.string.permissions_level_not_allowed))
                if (!note.enabled) add(stringResource(R.string.common_off))
                if (note.expiry > 0L) add(if (note.expiry <= now) stringResource(R.string.nm_bot_expired)
                    else DateFormat.getDateInstance().format(Date(note.expiry)))
                if (note.source.isNotBlank()) add(stringResource(R.string.browser_history_title))
            }
            BotRow(if (note.pinned) Icons.Outlined.Star else Icons.Outlined.Psychology, note.body,
                detail.joinToString(" · "), { vm.note = note }) {
                BotButton(Icons.Outlined.Delete, R.string.delete) {
                    vm.pending = context.getString(R.string.mcp_delete_title, note.body.take(40)) to { vm.updateNote(note, true) }
                }
            }
        }
    }
}

@Composable
private fun EditNote(vm: BotWorkspace, value: BotNote, projects: List<BotDoc>) {
    val enabled = !vm.busy
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Field(value.body, R.string.settings_memory, 5, enabled) { text -> vm.changeNote(value.id) { copy(body = text) } }
            Section(value.body.length.toString() + "/4000")
            vm.library.threads.firstOrNull { it.id == value.source }?.let { Section(it.title) }
            Choice(stringResource(R.string.common_on), value.enabled, enabled) { vm.changeNote(value.id) { copy(enabled = !this.enabled) } }
            Choice(stringResource(R.string.sessionlist_pin), value.pinned, enabled) { vm.changeNote(value.id) { copy(pinned = !pinned) } }
            val date = if (value.expiry == 0L) stringResource(R.string.model_group_detail_always)
                else DateFormat.getDateInstance().format(Date(value.expiry))
            Section(stringResource(R.string.nm_bot_due) + " · " + date)
            Row {
                listOf(0, 7, 30, 90).forEach { days ->
                    TextButton(enabled = enabled, onClick = {
                        val expiry = if (days == 0) 0L else System.currentTimeMillis() + days * 86_400_000L
                        vm.changeNote(value.id) { copy(expiry = expiry) }
                    }) { Text(if (days == 0) "∞" else stringResource(R.string.nm_bot_days, days)) }
                }
            }
            Section(stringResource(R.string.nm_bot_projects))
            Choice(vm.bot?.spec?.name.orEmpty() + " · " + stringResource(R.string.common_default), value.project.isBlank(), enabled) {
                vm.changeNote(value.id) { copy(project = "") }
            }
        }
        items(projects) { project ->
            Choice(project.name, value.project == project.id, enabled) { vm.changeNote(value.id) { copy(project = project.id) } }
        }
        item { Section(stringResource(R.string.nm_bot_private)) }
    }
}
