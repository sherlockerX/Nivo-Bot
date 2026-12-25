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


/** 反向列表让新内容自然停在底部，回看时不会强制滚回最新一轮。 */
@Composable
internal fun Conversation(vm: BotWorkspace) {
    val trial = vm.page == BotPage.TRIAL
    val project = vm.library.projects.find { it.id == vm.projectId && vm.selected in it.roles }
    val accessible = trial || (vm.bot?.archived == false && (vm.projectId.isBlank() || project != null))
    Column(Modifier.fillMaxSize()) {
        if (trial || project != null || !accessible) Text(when {
            trial -> stringResource(R.string.nm_bot_preview)
            !accessible -> stringResource(R.string.nm_bot_blocked)
            else -> project?.name.orEmpty()
        }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MuseTones.muted)
        val scroll = rememberLazyListState()
        val turns = vm.turns
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, reverseLayout = true,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            if (vm.busy && vm.input.isNotBlank()) item { Messages(vm.input, vm.streaming) }
            items(turns.size, key = { turns.lastIndex - it }) { index ->
                val turn = turns[turns.lastIndex - index]
                Column {
                    Messages(turn.question, turn.answer)
                    TurnDetails(vm, turn, trial)
                }
            }
            if (vm.hasEarlier) item {
                TextButton(onClick = vm::earlier, enabled = !vm.busy) { Text(stringResource(R.string.nm_bot_earlier)) }
            }
        }
        if (accessible) Row(Modifier.padding(start = 12.dp, end = 8.dp, bottom = 10.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(vm.input, {
                vm.input = it.take(12000)
                if (it.isBlank()) vm.consulted = emptyList()
            }, Modifier.weight(1f), readOnly = vm.busy,
                placeholder = { Text(stringResource(R.string.nm_bot_ask)) }, maxLines = 5, shape = RoundedCornerShape(24.dp))
            Spacer(Modifier.width(6.dp))
            FilledIconButton(onClick = { vm.send() }, enabled = !vm.busy && vm.input.isNotBlank(),
                modifier = Modifier.size(48.dp), colors = IconButtonDefaults.filledIconButtonColors(MuseTones.ink, MuseTones.onInk)) {
                Icon(Icons.Outlined.ArrowUpward, stringResource(R.string.send))
            }
        }
    }
}

@Composable
private fun Messages(question: String, answer: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SelectionContainer(Modifier.align(Alignment.End).padding(start = 24.dp)
            .background(MuseTones.ink, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(question, color = MuseTones.onInk)
        }
        if (answer.isNotBlank()) SelectionContainer { Text(answer, color = MuseTones.ink) }
    }
}
