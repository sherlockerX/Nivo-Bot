package io.github.nanomuse.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryAddCheck
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.theme.ChatColors
import androidx.compose.material.icons.outlined.Check
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import java.text.DateFormat
import java.util.Date

private val MIN_EXPANDED_DRAWER_HEIGHT = 400.dp

/**
 * The drawer (docs/design.md): the agent's name; New chat and search; the three pages that are
 * not in the bar (Goals, Library, Ideas) with a one-line summary each; then the conversations, the
 * main chat pinned first and the side chats by group; Settings and system files at the bottom.
 * The side chats' "…" holds new group, select and the full OpenMinis session list.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SideChatDrawer(
    agentName: String,
    chatRepository: ChatRepository,
    providerRepository: com.openminis.app.data.repository.ProviderRepository,
    mainSessionId: String?,
    currentSessionId: String?,
    onOpenMain: () -> Unit,
    onOpenSession: (String) -> Unit,
    onNewChat: () -> Unit,
    onAllChats: () -> Unit,
    onSettings: () -> Unit,
    onSetMain: (String) -> Unit,
    onSystemFiles: (() -> Unit)? = null,
    onDevices: (() -> Unit)? = null,
    onCoding: (() -> Unit)? = null,
    onGoals: (() -> Unit)? = null,
    onLibrary: (() -> Unit)? = null,
    onIdeas: (() -> Unit)? = null,
    currentTab: HomeTab = HomeTab.CHAT,
    isShowing: Boolean = true,
) {
    // 只有聊天页可见时，会话行才表示当前位置；目标、资源库和点子各自标出所在页面。
    val visibleSessionId = currentSessionId.takeIf { currentTab == HomeTab.CHAT }
    // Mosaic: subscribe once; the drawer recomposes on every frame of a drag.
    val sessions by remember(chatRepository) { chatRepository.observeSessions() }.collectAsState(initial = emptyList())
    // nanoMuse: the account's other devices, for the row under the main chat
    val hubConnected by io.github.nanomuse.hub.Hub.connected.collectAsState()
    val hubDevices by io.github.nanomuse.hub.Hub.devices.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val othersOnline = remember(hubDevices) { hubDevices.count { it.online && it.kind != "web" && it.id != io.github.nanomuse.hub.Hub.deviceId(context) } }
    // nanoMuse: computers whose runtime can show and steer coding agents (Cursor, Codex, Claude Code)
    val codingComputers = remember(hubDevices) {
        hubDevices.count { it.online && it.actions.contains("coding.sessions") && it.id != io.github.nanomuse.hub.Hub.deviceId(context) }
    }
    var query by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var isCreatingGroup by remember { mutableStateOf(false) }
    var requestChatSelection by remember { mutableStateOf(false) } // nanoMuse: 明确多选入口，不藏在长按菜单内。
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(isSearching) { if (isSearching) runCatching { searchFocus.requestFocus() } }
    val sideChats = remember(sessions, mainSessionId, query) {
        sessions
            .filter { it.id != mainSessionId }
            .filter { query.isBlank() || (it.title ?: "").contains(query, ignoreCase = true) }
            .sortedWith(compareByDescending<ChatSessionEntity> { it.pinnedAt ?: 0L }.thenByDescending { it.updatedAt })
    }
    val goalCount = rememberActiveGoalCount()
    val libraryNew = rememberLibraryNewCount(chatRepository, isShowing)
    val selectChats = {
        focusManager.clearFocus()
        keyboard?.hide()
        requestChatSelection = true
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ChatColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // 搜索和低高度窗口只保留一行工具，将入口收进菜单，为结果列表留出空间。
        val isCompact = isSearching || maxHeight < MIN_EXPANDED_DRAWER_HEIGHT * LocalDensity.current.fontScale
        Column(Modifier.fillMaxSize()) {
            val nmDark = ChatColors.isDark
            val nmRowSelected = if (nmDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f)
            val nmInk = ChatColors.primaryText
            val nmMuted = MuseTones.muted
            if (!isCompact) {
                Text(
                    text = agentName,
                    fontSize = MaterialTheme.typography.headlineMedium.fontSize,
                    fontWeight = FontWeight.Bold,
                    color = nmInk,
                    modifier = Modifier.padding(start = 20.dp, top = 22.dp, end = 20.dp, bottom = 14.dp),
                )
                // 新聊天是抽屉里唯一的主按钮，搜索紧挨着它。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                ) {
                    MusePrimaryButton(stringResource(R.string.nm_drawer_new_chat), onNewChat, Modifier.weight(1f), icon = Icons.Outlined.Edit)
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(MuseTones.surface2)
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.nm_drawer_search)) { isSearching = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.nm_drawer_search), tint = nmInk, modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                onGoals?.let { DrawerPageRow(HomeTab.GOALS, goalCount.takeIf { it > 0 }?.let { n -> stringResource(R.string.nm_drawer_goals_active, n) }, currentTab == HomeTab.GOALS, nmRowSelected, it) }
                onLibrary?.let { DrawerPageRow(HomeTab.LIBRARY, libraryNew.takeIf { it > 0 }?.let { n -> stringResource(R.string.nm_drawer_library_new, n) }, currentTab == HomeTab.LIBRARY, nmRowSelected, it) }
                onIdeas?.let { DrawerPageRow(HomeTab.IDEAS, null, currentTab == HomeTab.IDEAS, nmRowSelected, it) }

                // 连接其他设备时提供入口，并保留在线状态。
                if (onDevices != null) {
                    DrawerRow(Icons.Outlined.Devices, stringResource(R.string.nm_devices_title), when {
                        !hubConnected -> stringResource(R.string.nm_devices_off)
                        othersOnline == 0 -> stringResource(R.string.nm_hub_service_alone_short)
                        else -> pluralStringResource(R.plurals.nm_hub_service_devices, othersOnline, othersOnline)
                    }, isSelected = false, nmRowSelected, onDevices)
                }
                // 仅在可用编程设备在线时显示对应入口。
                if (onCoding != null && codingComputers > 0) {
                    DrawerRow(Icons.Outlined.Terminal, stringResource(R.string.nm_coding_title), codingComputers.toString(),
                        isSelected = false, nmRowSelected, onCoding)
                }

                HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MuseTones.hairline)

                // 对话历史：主对话置顶，只在聊天页显示主聊天时选中。
                val mainSelected = currentTab == HomeTab.CHAT && (currentSessionId == null || currentSessionId == mainSessionId)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (mainSelected) nmRowSelected else Color.Transparent)
                        .semantics { selected = mainSelected }
                        .clickable(onClick = onOpenMain)
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                ) {
                    Icon(Icons.Outlined.Home, contentDescription = null, modifier = Modifier.size(22.dp), tint = nmInk)
                    Spacer(Modifier.size(14.dp))
                    Text(
                        text = stringResource(R.string.nm_drawer_main_chat),
                        modifier = Modifier.weight(1f),
                        fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                        fontWeight = FontWeight.Medium,
                        color = nmInk,
                    )
                    mainSessionId?.let { SessionTaskDot(it) }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 26.dp, end = 12.dp, top = if (isCompact) 4.dp else 6.dp),
            ) {
                if (isSearching) {
                    BasicTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        textStyle = LocalTextStyle.current.copy(color = nmInk, fontSize = MaterialTheme.typography.bodyLarge.fontSize),
                        cursorBrush = SolidColor(nmInk), modifier = Modifier.weight(1f).focusRequester(searchFocus),
                        decorationBox = { field ->
                            Box {
                                if (query.isEmpty()) Text(stringResource(R.string.nm_drawer_search), color = nmMuted)
                                field()
                            }
                        },
                    )
                    IconButton(onClick = { isSearching = false; query = "" }) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.nm_drawer_close_search), tint = nmMuted)
                    }
                } else {
                    Text(stringResource(R.string.nm_drawer_side_chats), color = nmMuted,
                        modifier = Modifier.weight(1f), fontSize = MaterialTheme.typography.labelSmall.fontSize,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // 低高度窗口没有顶部的搜索按钮，在这一行补上。
                    if (isCompact) IconButton(onClick = { isSearching = true }) {
                        Icon(Icons.Outlined.Search, stringResource(R.string.nm_drawer_search), tint = nmMuted)
                    }
                }
                DrawerMenu(
                    entries = if (isCompact) listOfNotNull(
                        DrawerMenuEntry(R.string.nm_drawer_main_chat, Icons.Outlined.Home, onOpenMain,
                            currentTab == HomeTab.CHAT && (currentSessionId == null || currentSessionId == mainSessionId)),
                        DrawerMenuEntry(R.string.nm_drawer_new_chat, Icons.Outlined.Edit, onNewChat),
                        onGoals?.let { DrawerMenuEntry(HomeTab.GOALS.label, HomeTab.GOALS.icon, it, currentTab == HomeTab.GOALS) },
                        onLibrary?.let { DrawerMenuEntry(HomeTab.LIBRARY.label, HomeTab.LIBRARY.icon, it, currentTab == HomeTab.LIBRARY) },
                        onIdeas?.let { DrawerMenuEntry(HomeTab.IDEAS.label, HomeTab.IDEAS.icon, it, currentTab == HomeTab.IDEAS) },
                        DrawerMenuEntry(R.string.group_new_name_hint, Icons.Outlined.Forum, { isCreatingGroup = true }),
                        DrawerMenuEntry(R.string.nm_batch_select, Icons.Outlined.LibraryAddCheck, selectChats),
                        DrawerMenuEntry(R.string.nm_drawer_all_chats, Icons.Outlined.Archive, onAllChats),
                        onDevices?.let { DrawerMenuEntry(R.string.nm_devices_title, Icons.Outlined.Devices, it) },
                        onCoding?.takeIf { codingComputers > 0 }?.let { DrawerMenuEntry(R.string.nm_coding_title, Icons.Outlined.Terminal, it) },
                        onSystemFiles?.let { DrawerMenuEntry(R.string.nm_sysfiles_title, Icons.Outlined.Description, it) },
                        DrawerMenuEntry(R.string.nm_drawer_settings, Icons.Outlined.Settings, onSettings),
                    ) else listOf(
                        DrawerMenuEntry(R.string.group_new_name_hint, Icons.Outlined.Forum, { isCreatingGroup = true }),
                        DrawerMenuEntry(R.string.nm_batch_select, Icons.Outlined.LibraryAddCheck, selectChats),
                        DrawerMenuEntry(R.string.nm_drawer_all_chats, Icons.Outlined.Archive, onAllChats),
                    ),
                )
            }

            DrawerSessions(
                sessions = sideChats, repository = chatRepository, providers = providerRepository,
                currentSessionId = visibleSessionId, query = query,
                isCreatingGroup = isCreatingGroup, onCreatedGroup = { isCreatingGroup = false },
                onOpen = onOpenSession, onSetMain = onSetMain,
                requestSelection = requestChatSelection, onSelectionHandled = { requestChatSelection = false },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )

            // 底部只留设置和系统文件；紧凑布局里它们在菜单中。
            if (!isCompact) {
                HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MuseTones.hairline)
                DrawerRow(Icons.Outlined.Settings, stringResource(R.string.nm_drawer_settings), null, isSelected = false, nmRowSelected, onSettings)
                if (onSystemFiles != null) {
                    DrawerRow(Icons.Outlined.Description, stringResource(R.string.nm_sysfiles_title), null, isSelected = false, nmRowSelected, onSystemFiles)
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/** A drawer row that opens one of the pages outside the bar, with its summary on the right. */
@Composable
private fun DrawerPageRow(page: HomeTab, summary: String?, isSelected: Boolean, selectedColor: Color, onClick: () -> Unit) {
    DrawerRow(page.icon, stringResource(page.label), summary, isSelected, selectedColor, onClick)
}

/** One list row of the drawer: icon, label and a muted summary; 48 dp or taller. */
@Composable
private fun DrawerRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, summary: String?,
    isSelected: Boolean, selectedColor: Color, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) selectedColor else Color.Transparent)
            .semantics { selected = isSelected }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = ChatColors.primaryText)
        Spacer(Modifier.size(14.dp))
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontSize = MaterialTheme.typography.bodyLarge.fontSize,
            fontWeight = FontWeight.Medium,
            color = ChatColors.primaryText,
        )
        if (summary != null) Text(summary, fontSize = MaterialTheme.typography.bodySmall.fontSize, color = MuseTones.muted)
    }
}

private data class DrawerMenuEntry(
    val label: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val action: () -> Unit,
    val isCurrent: Boolean = false,
)

/** The side chats' "…"; in a short window or while searching it also holds the rows above. */
@Composable
private fun DrawerMenu(entries: List<DrawerMenuEntry>) {
    var isExpanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isExpanded = true }) {
            Icon(Icons.Outlined.MoreHoriz, stringResource(R.string.nm_more), tint = MuseTones.muted)
        }
        DropdownMenu(expanded = isExpanded, onDismissRequest = { isExpanded = false }) {
            entries.forEach { entry ->
                // 菜单中标出当前所在页面，用勾号和读屏选中态表达，不只靠颜色。
                DropdownMenuItem(
                    text = { Text(stringResource(entry.label), fontWeight = if (entry.isCurrent) FontWeight.SemiBold else null) },
                    leadingIcon = { Icon(entry.icon, contentDescription = null) },
                    trailingIcon = if (entry.isCurrent) ({ Icon(Icons.Outlined.Check, contentDescription = null) }) else null,
                    onClick = { isExpanded = false; entry.action() },
                    modifier = Modifier.semantics { selected = entry.isCurrent },
                )
            }
        }
    }
}

internal fun relativeDay(context: android.content.Context, ms: Long): String {
    val now = System.currentTimeMillis()
    val diff = now - ms
    return when {
        diff < 60_000L -> context.getString(R.string.nm_time_just_now)
        android.text.format.DateUtils.isToday(ms) -> DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
        diff < 7L * 24 * 3600_000L -> java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).format(Date(ms))
        else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(ms))
    }
}
