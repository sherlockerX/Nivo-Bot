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

import io.github.nanomuse.account.AccountData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 单行显示置顶角色，窄屏可横滑，不压缩旁聊区域。 */
@Composable
internal fun BotShortcuts(open: (String) -> Unit) {
    val app = LocalContext.current.applicationContext
    val epoch by AccountData.epoch.collectAsState()
    var pinned by remember(epoch) { mutableStateOf<List<BotDoc>>(emptyList()) }
    LaunchedEffect(epoch) {
        pinned = withContext(Dispatchers.IO) {
            runCatching { BotStore(app).use { it.pinned() } }.getOrDefault(emptyList())
        }
    }
    if (pinned.isNotEmpty()) androidx.compose.foundation.lazy.LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(pinned) { role ->
            AssistChip(onClick = { open(role.id) }, shape = CircleShape, label = {
                Text(role.name, Modifier.widthIn(max = 160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            })
        }
    }
}
