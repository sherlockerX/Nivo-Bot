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

/** 各成员只接收用户核对后的任务文字。回复分别展示，不自动相互广播。 */
@Composable
internal fun TeamPage(vm: BotWorkspace) {
    val project = vm.library.projects.firstOrNull { it.id == vm.projectId }
    val bots = vm.library.bots.filter { !it.archived && it.id != vm.selected &&
        (vm.projectId.isBlank() || project?.roles?.contains(it.id) == true) }
    val enabled = !vm.busy
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Section(stringResource(R.string.nm_bot_team_note))
            Text("${vm.brief.length}/8000", color = if (vm.brief.length > 8000) MuseTones.danger else MuseTones.muted)
            Field(vm.brief, R.string.nm_bot_ask, 3, enabled) {
                vm.brief = it.take(12000)
                vm.opinions = emptyList()
                vm.accepted = emptySet()
            }
        }
        items(bots, key = { it.id }) { role ->
            val model = vm.models.firstOrNull { it.first == role.spec.model }?.second
                ?: stringResource(if (role.spec.model.isBlank()) R.string.scheduled_task_model_default else R.string.model_picker_no_models)
            val selected = role.id in vm.participants
            val access = BotCapability.entries.filter { it.key in role.spec.permissions }.map { stringResource(it.label) }
            val label = listOfNotNull(role.spec.name, model, role.spec.vector?.model, access.joinToString(" · ").ifBlank { null })
            Choice(label.joinToString("\n"), selected, enabled && (selected || vm.participants.size < 3)) {
                vm.participants = if (selected) vm.participants - role.id else vm.participants + role.id
                vm.opinions = emptyList()
                vm.accepted = emptySet()
            }
        }
        if (bots.isEmpty()) item { Section(stringResource(R.string.nm_bot_project_info)) }
        item {
            Button(onClick = vm::askPeers, enabled = enabled && vm.brief.isNotBlank() && vm.brief.length <= 8000 && vm.participants.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nm_bot_team) + " · " + vm.participants.size) }
        }
        items(vm.opinions) { opinion ->
            val id = opinion.role.id
            val reply = opinion.turn
            val chosen = id in vm.accepted
            Choice(opinion.role.spec.name, chosen, enabled && reply != null) {
                vm.accepted = if (chosen) vm.accepted - id else vm.accepted + id
            }
            if (reply == null) Text(stringResource(R.string.nm_bot_failed), color = MuseTones.danger)
            else {
                SelectionContainer { Text(reply.answer, color = MuseTones.ink) }
                TurnDetails(vm, reply, true)
            }
        }
        if (vm.opinions.isNotEmpty()) item {
            Button(onClick = vm::combine, enabled = enabled && vm.accepted.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.nm_bot_combine))
            }
        }
    }
}

/** 展示本次真实检索方式、协作来源和操作回执。 */
@Composable
internal fun TurnExtras(vm: BotWorkspace, turn: BotTurn) {
    if (turn.semantic.isNotEmpty()) Section(if (turn.semantic == "fallback") stringResource(R.string.nm_bot_fallback)
        else stringResource(R.string.nm_bot_vectors) + " · " + turn.semantic)
    if (turn.peers.isNotEmpty()) Section(stringResource(R.string.nm_bot_team) + " · " + turn.peers.joinToString())
    turn.actions.forEach { action ->
        val label = BotActions.labels[action.kind] ?: return@forEach
        val receipt = vm.receipts[action.id]
        val latest = turn === vm.turns.lastOrNull()
        var expired by remember(action.id) { mutableStateOf(false) }
        LaunchedEffect(action.id) {
            kotlinx.coroutines.delay((action.created + 900_000L - System.currentTimeMillis()).coerceIn(0L, 900_000L))
            expired = true
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).background(MuseTones.surface2, RoundedCornerShape(20.dp)).padding(14.dp)) {
            Text(stringResource(label) + if (action.minutes > 0) " · " + stringResource(R.string.nm_bot_minutes, action.minutes) else "", fontWeight = FontWeight.SemiBold)
            Text(action.title)
            when {
                receipt == BotActions.DECLINED -> Section(stringResource(R.string.permissions_level_not_allowed))
                receipt == BotActions.UNVERIFIED -> Section(stringResource(R.string.nm_bot_unverified))
                receipt != null -> Section(stringResource(R.string.nm_tool_done))
                expired || !latest -> Section(stringResource(R.string.nm_bot_expired))
                else -> Row {
                    Button(onClick = { vm.decide(action, true) }, enabled = !vm.busy) { Text(stringResource(R.string.offload_perm_allow_once)) }
                    TextButton(onClick = { vm.decide(action, false) }, enabled = !vm.busy) { Text(stringResource(R.string.cancel)) }
                }
            }
        }
    }
}
