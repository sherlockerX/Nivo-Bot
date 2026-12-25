package io.github.nanomuse.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.theme.ChatColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** 主要聊天固定在列表上方，五个工具入口独立于会话滚动区域。 */
@Composable
fun SideChatDrawer(
    agentName: String,
    chatRepository: ChatRepository,
    providerRepository: ProviderRepository,
    mainSessionId: String?,
    currentSessionId: String?,
    onOpenMain: () -> Unit,
    onOpenSession: (String) -> Unit,
    onNewChat: () -> Unit,
    onAllChats: () -> Unit,
    onSettings: () -> Unit,
    onScheduledTasks: () -> Unit,
    onNewSchedule: () -> Unit,
    onBots: (Boolean) -> Unit,
    onPinnedBot: (String) -> Unit,
    onSetMain: (String) -> Unit,
    onSystemFiles: () -> Unit,
    onGoals: () -> Unit,
    onLibrary: () -> Unit,
    onIdeas: () -> Unit,
    currentTab: HomeTab = HomeTab.CHAT,
    isShowing: Boolean = true,
) {
    val visibleSessionId = currentSessionId.takeIf { currentTab == HomeTab.CHAT }
    val sessions by remember(chatRepository) { chatRepository.observeSessions() }.collectAsState(initial = emptyList())
    var query by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var isCreatingGroup by remember { mutableStateOf(false) }
    var requestSelection by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val search = query.trim()
    val sideChats = remember(sessions, mainSessionId) {
        sessions.filter { it.id != mainSessionId }
            .sortedWith(compareByDescending<ChatSessionEntity> { it.pinnedAt ?: 0L }.thenByDescending { it.updatedAt })
    }
    val matches = remember(sideChats, search) {
        if (search.isEmpty()) sideChats else sideChats.filter { it.title.orEmpty().contains(search, ignoreCase = true) }
    }
    val closeSearch = {
        focusManager.clearFocus()
        query = ""
        isSearching = false
    }
    BackHandler(enabled = isShowing && isSearching, onBack = closeSearch)
    LaunchedEffect(isShowing) {
        if (!isShowing) {
            isSearching = false
            query = ""
        }
    }
    val tools = listOf(
        DrawerAction(R.string.nm_drawer_settings, Icons.Outlined.Settings, onSettings),
        DrawerAction(HomeTab.GOALS.label, HomeTab.GOALS.icon, onGoals, currentTab == HomeTab.GOALS),
        DrawerAction(HomeTab.IDEAS.label, HomeTab.IDEAS.icon, onIdeas, currentTab == HomeTab.IDEAS),
        DrawerAction(HomeTab.LIBRARY.label, HomeTab.LIBRARY.icon, onLibrary, currentTab == HomeTab.LIBRARY),
        DrawerAction(R.string.nm_sysfiles_title, Icons.Outlined.Description, onSystemFiles),
    )
    BoxWithConstraints(Modifier.fillMaxSize().background(ChatColors.background)
        .statusBarsPadding().navigationBarsPadding().imePadding()) {
        val compact = maxHeight < 320.dp * LocalDensity.current.fontScale
        val showDock = maxHeight >= 190.dp
        val showSchedule = !isSearching && maxHeight >= 242.dp
        val compactSchedule = compact || maxHeight < 430.dp
        val showBots = !compact && !isSearching && maxHeight >= 470.dp
        val showPinned = showBots && isShowing && maxHeight >= 540.dp
        val mainSelected = currentTab == HomeTab.CHAT && (currentSessionId == null || currentSessionId == mainSessionId)
        val menu = buildList {
            if (!showBots) {
                add(DrawerAction(R.string.nm_bot_library, Icons.Outlined.SmartToy, { onBots(false) }))
                add(DrawerAction(R.string.nm_bot_new, Icons.Outlined.Add, { onBots(true) }))
            }
            if (!showSchedule) {
                add(DrawerAction(R.string.scheduled_tasks_title, Icons.Outlined.Schedule, onScheduledTasks))
                add(DrawerAction(R.string.scheduled_task_new, Icons.Outlined.Add, onNewSchedule))
            }
            if (compact || isSearching) {
                add(DrawerAction(R.string.nm_drawer_main_chat, Icons.Outlined.Home, onOpenMain, mainSelected))
            }
            if (isSearching) add(DrawerAction(R.string.nm_drawer_new_chat, Icons.Outlined.Edit, onNewChat))
            add(DrawerAction(R.string.group_new_name_hint, Icons.Outlined.Forum, { isCreatingGroup = true }))
            add(DrawerAction(R.string.nm_batch_select, Icons.Outlined.LibraryAddCheck, {
                focusManager.clearFocus()
                requestSelection = true
            }))
            add(DrawerAction(R.string.nm_drawer_all_chats, Icons.Outlined.Archive, onAllChats))
            if (!showDock) addAll(tools)
        }
        Column(Modifier.fillMaxSize()) {
            if (isSearching) {
                SearchHeader(query, { query = it }, closeSearch, menu)
            } else {
                if (!compact) {
                    Text(agentName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        color = ChatColors.primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 22.dp, end = 20.dp, top = 18.dp, bottom = 14.dp))
                }
                if (!compact) {
                    MainChatShortcut(mainSessionId, mainSelected, onOpenMain)
                }
                if (showBots) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                            .clickable(role = Role.Button) { onBots(false) }.padding(start = 18.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Outlined.SmartToy, null, Modifier.size(22.dp), tint = MuseTones.ink)
                            Text(stringResource(R.string.nm_bot_library), color = MuseTones.ink, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        }
                        DrawerButton(Icons.Outlined.Add, R.string.nm_bot_new, { onBots(true) })
                    }
                    if (showPinned) io.github.nanomuse.ui.bots.BotShortcuts(onPinnedBot)
                }
                SideChatHeader(sideChats.size, onNewChat, { isSearching = true }, menu, compact)
            }
            DrawerSessions(
                sessions = matches, repository = chatRepository, providers = providerRepository,
                currentSessionId = visibleSessionId, query = search,
                isCreatingGroup = isCreatingGroup, onCreatedGroup = { isCreatingGroup = false },
                onOpen = onOpenSession, onSetMain = onSetMain,
                requestSelection = requestSelection, onSelectionHandled = { requestSelection = false },
                schedule = if (showSchedule) DrawerScheduleActions(isShowing, compactSchedule, onScheduledTasks, onNewSchedule) else null,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            if (showDock) DrawerDock(tools, isShowing)
        }
    }
}

/** 入口使用同一份名称和操作，极短窗口也能通过更多菜单访问。 */
private data class DrawerAction(val label: Int, val icon: ImageVector, val action: () -> Unit, val isCurrent: Boolean = false)

/** 主聊突出当前位置，运行中的任务仍在右侧显示状态点。 */
@Composable
private fun MainChatShortcut(sessionId: String?, isCurrent: Boolean, onOpen: () -> Unit) {
    Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth().heightIn(min = 60.dp)
        .clip(CircleShape).background(if (isCurrent) MuseTones.ink else MuseTones.surface2)
        .semantics { selected = isCurrent }.clickable(role = Role.Button, onClick = onOpen)
        .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val ink = if (isCurrent) MuseTones.onInk else MuseTones.ink
        Icon(HomeTab.CHAT.icon, null, Modifier.size(22.dp), tint = ink)
        Text(stringResource(R.string.nm_drawer_main_chat), modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        sessionId?.let { SessionTaskDot(it) }
        if (isCurrent) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = ink)
    }
}

/** 新建与搜索始终位于旁聊标题右侧。 */
@Composable
private fun SideChatHeader(count: Int, onNew: () -> Unit, onSearch: () -> Unit, menu: List<DrawerAction>, compact: Boolean) {
    Row(Modifier.padding(start = 22.dp, end = 10.dp, top = if (compact) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val title = stringResource(R.string.nm_drawer_side_chats)
        Text(if (count == 0) title else "$title  $count", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
            color = MuseTones.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DrawerButton(Icons.Outlined.Search, R.string.nm_drawer_search, onSearch)
        DrawerButton(Icons.Outlined.Edit, R.string.nm_drawer_new_chat, onNew)
        DrawerMenu(menu)
    }
}

/** 搜索只占一行，查询时为键盘和结果留出空间。 */
@Composable
private fun SearchHeader(query: String, onChange: (String) -> Unit, onClose: () -> Unit, menu: List<DrawerAction>) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clip(CircleShape).background(MuseTones.surface2).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = MuseTones.muted)
            BasicTextField(value = query, onValueChange = onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MuseTones.ink),
                cursorBrush = SolidColor(MuseTones.ink), modifier = Modifier.weight(1f).focusRequester(focus),
                decorationBox = { field ->
                    Box {
                        if (query.isEmpty()) Text(stringResource(R.string.nm_drawer_search), color = MuseTones.muted, maxLines = 1)
                        field()
                    }
                })
            DrawerButton(Icons.Outlined.Close, R.string.nm_drawer_close_search, onClose)
        }
        DrawerMenu(menu)
    }
}

/** 在点击处理之前裁剪，水波纹和长按反馈都不会露出直角。 */
@Composable
private fun DrawerButton(icon: ImageVector, label: Int, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, stringResource(label), Modifier.size(22.dp), tint = MuseTones.ink)
    }
}

/** 工具栏常驻，长按仅说明图标用途，不触发跳转。 */
@Composable
private fun DrawerDock(tools: List<DrawerAction>, isShowing: Boolean) {
    var hint by remember(isShowing) { mutableStateOf<Int?>(null) }
    val ink = MuseTones.ink
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth().clip(CircleShape).background(MuseTones.surface2).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            tools.forEach { tool ->
                val name = stringResource(tool.label)
                Box(Modifier.weight(1f).height(48.dp).clip(CircleShape)
                    .background(if (tool.isCurrent) ink else Color.Transparent)
                    .semantics { selected = tool.isCurrent }
                    .combinedClickable(role = Role.Button, onLongClickLabel = name,
                        onLongClick = { hint = tool.label }, onClick = { hint = null; tool.action() }),
                    contentAlignment = Alignment.Center) {
                    Icon(tool.icon, name, Modifier.size(23.dp), tint = if (tool.isCurrent) MuseTones.onInk else ink)
                }
            }
        }
        // 提示层不参与列表测量，靠边图标的名称向内对齐，避免超出抽屉边缘。
        hint?.let { label ->
            val anchor = tools.indexOfFirst { it.label == label }.coerceAtLeast(0)
            val bias = 2f * anchor / (tools.size - 1) - 1f
            Text(stringResource(label), color = MuseTones.onInk, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(androidx.compose.ui.BiasAlignment(bias, -1f))
                    .offset(y = (-44).dp)
                    .clip(CircleShape).background(ink).padding(horizontal = 12.dp, vertical = 6.dp))
            LaunchedEffect(label) { delay(1800); hint = null }
        }
    }
}

/** 常用操作放在列表外，低高度时补充折叠的入口。 */
@Composable
private fun DrawerMenu(entries: List<DrawerAction>) {
    var isExpanded by remember { mutableStateOf(false) }
    Box {
        DrawerButton(Icons.Outlined.MoreHoriz, R.string.nm_more) { isExpanded = true }
        DropdownMenu(expanded = isExpanded, onDismissRequest = { isExpanded = false }) {
            entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(stringResource(entry.label)) },
                    leadingIcon = { Icon(entry.icon, contentDescription = null) },
                    trailingIcon = if (entry.isCurrent) ({ Icon(Icons.Outlined.Check, null) }) else null,
                    onClick = { isExpanded = false; entry.action() },
                    modifier = Modifier.padding(horizontal = 6.dp).clip(CircleShape).semantics { selected = entry.isCurrent },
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
