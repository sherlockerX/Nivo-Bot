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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.nanomuse.account.AccountData

/** 仅在新会话类型上提供独立角色选项；失效绑定仍显示，必须手动重选。 */
@Composable
internal fun ScheduledBotPicker(binding: String?, select: (String?) -> Unit) {
    val app = LocalContext.current.applicationContext
    val epoch by AccountData.epoch.collectAsState()
    var roles by remember(epoch) { mutableStateOf<List<BotVersion>>(emptyList()) }
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(epoch) {
        roles = withContext(Dispatchers.IO) { runCatching {
            BotStore(app).use { it.library().bots.filterNot(BotVersion::archived) }
        }.getOrDefault(emptyList()) }
    }
    if (roles.isEmpty() && binding == null) return
    val selected = roles.firstOrNull { BotSchedule.binding(it) == binding }
    val subtitle = if (binding == null) stringResource(R.string.nm_drawer_main_chat)
        else selected?.let { it.spec.name + " · v" + it.revision } ?: stringResource(R.string.nm_bot_failed)
    BotRow(Icons.Outlined.SmartToy, stringResource(R.string.nm_bot_library), subtitle, { show = true })
    if (binding != null) Text(stringResource(R.string.nm_bot_schedule), color = MuseTones.muted,
        style = MaterialTheme.typography.bodySmall)
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text(stringResource(R.string.nm_bot_library)) },
        text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { BotRow(Icons.Outlined.Chat, stringResource(R.string.nm_drawer_main_chat), onOpen = { select(null); show = false }) }
            items(roles) { role ->
                BotRow(Icons.Outlined.SmartToy, role.spec.name, "v" + role.revision, { select(BotSchedule.binding(role)); show = false })
            }
        } }, confirmButton = { TextButton(onClick = { show = false }) { Text(stringResource(R.string.cancel)) } })
}
