package io.github.nanomuse.ui.bots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.chat.AssistantBlock
import com.openminis.app.ui.chat.ToolBlockStatus
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.bots.BotCreation
import io.github.nanomuse.bots.BotStore
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun BotCreationReceipt(session: String, message: String?, block: AssistantBlock, navigate: ((String) -> Unit)?) {
    val context = LocalContext.current.applicationContext
    val epoch by AccountData.epoch.collectAsState()
    val operation = remember(epoch) { AccountData.captureOperation() }
    val result = remember(block.content) {
        runCatching { JSONObject(block.content.substringBefore("\n")) }.getOrNull()
    }
    val status = result?.optString("status")
    val saved = block.toolStatus == ToolBlockStatus.SUCCESS && (status == "created" || status == "already_saved")
    val conflict = block.toolStatus == ToolBlockStatus.FAILED && status == "name_taken"
    val lookup = (saved || conflict) && !message.isNullOrBlank() && session.isNotBlank()
    val local by key(epoch, session, message, block.id, block.content, block.toolStatus) {
        produceState<BotCreation?>(null) {
            if (!lookup) return@produceState
            value = try {
                withContext(Dispatchers.IO) {
                    operation.files { BotStore(context) }.use { store ->
                        val name = if (conflict) result?.optString("name").orEmpty() else ""
                        store.chatCreation(session, checkNotNull(message), name)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null } ?: BotCreation("save_unconfirmed")
        }
    }
    if (lookup && local == null) return
    val bot = local?.bot?.takeIf { it.id == result?.optString("bot_id") &&
        ((saved && local?.status == "already_saved") || (conflict && local?.status == "name_taken")) }
    val label = when {
        bot != null && saved -> if (status == "created") R.string.nm_bot_created else R.string.nm_bot_already_saved
        conflict -> R.string.nm_bot_name_taken
        local?.status == "deleted" || status == "deleted" -> R.string.nm_bot_removed
        block.toolStatus == ToolBlockStatus.CANCELLED || status == "declined" || status == "timeout" -> R.string.nm_bot_not_created
        else -> R.string.nm_bot_unconfirmed
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        .background(MuseTones.surface2, RoundedCornerShape(20.dp)).padding(14.dp)) {
        Text(stringResource(label), color = MuseTones.ink, style = MaterialTheme.typography.titleSmall)
        if (bot != null) Text(bot.spec.name, color = MuseTones.ink)
        if (navigate != null) {
            if (bot != null) {
                val chat = saved && !bot.archived
                TextButton(onClick = {
                    if (operation.isCurrent()) navigate((if (chat) "pin-" else "manage-") + bot.id)
                }) { Text(stringResource(if (chat) R.string.nm_library_open_chat else R.string.nm_bot_manage)) }
            }
            TextButton(onClick = { if (operation.isCurrent()) navigate("false") }) { Text(stringResource(R.string.nm_bot_library)) }
        }
    }
}
