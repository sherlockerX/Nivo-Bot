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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.activity.compose.BackHandler
import androidx.lifecycle.viewmodel.compose.viewModel
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.data.repository.SkillRepository
import io.github.nanomuse.account.AccountData

internal const val BOT_ROUTE = "personal-bots"

/** 只在进程内暂存一份明确交接的草稿，导航参数不包含正文。 */
internal object BotDrafts {
    private var pending: Pair<String, String>? = null

    /** 单次引用带账号代次，旧请求不能被另一个账号接手。 */
    fun route(text: String): String {
        val token = "draft-" + AccountData.epoch.value + "-" + java.util.UUID.randomUUID()
        pending = token to text.take(12000)
        return "$BOT_ROUTE/$token"
    }

    /** 消费后即释放正文，进程重启后只打开角色库。 */
    fun take(token: String): String? {
        val draft = pending ?: return null
        if (draft.first != token) return null
        pending = null
        return draft.second.takeIf { token.startsWith("draft-" + AccountData.epoch.value + "-") }
    }
}

/** 与其他主页功能共用一个导航栈，横竖屏切换沿用页面级状态。 */
@Composable
internal fun BotScreen(providers: ProviderRepository, skills: SkillRepository?, create: Boolean, target: String = "",
    prefillMain: (String) -> Unit, exit: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val epoch by AccountData.epoch.collectAsState()
    val vm = viewModel<BotWorkspace>(key = "bots-$epoch") {
        BotWorkspace(context, providers, skills, create, BotDrafts.take(target), target.removePrefix("pin-"))
    }
    val back = { vm.back(exit) }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(MuseTones.surface).safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BotButton(Icons.Outlined.ArrowBack, R.string.back, back)
            Text(pageTitle(vm), Modifier.weight(1f), color = MuseTones.ink, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!vm.busy) Actions(vm) else BotButton(Icons.Outlined.Stop, R.string.browser_stop, vm::stop)
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = MuseTones.ink)
        if (vm.progress.isNotEmpty()) Text(vm.progress, color = MuseTones.muted)
        if (vm.issue != 0) Text(stringResource(vm.issue), Modifier.fillMaxWidth().clickable { vm.issue = 0 }.padding(16.dp), color = MuseTones.danger)
        Box(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()) {
            key(vm.page) {
                when (vm.page) {
                    BotPage.LIBRARY -> BotList(vm, prefillMain)
                    BotPage.DETAIL -> Detail(vm)
                    BotPage.EDIT -> Editor(vm)
                    BotPage.PROJECTS, BotPage.DOCS, BotPage.PROJECT -> Materials(vm)
                    BotPage.MEMORY -> NotesPage(vm)
                    BotPage.TEAM -> TeamPage(vm)
                    BotPage.HISTORY, BotPage.HANDOFF -> Review(vm)
                    BotPage.TRIAL, BotPage.CHAT -> Conversation(vm)
                }
            }
        }
    }
    vm.indexDoc?.let { VectorDialog(vm, it) }
    vm.pending?.let { (message, action) ->
        AlertDialog(onDismissRequest = { vm.pending = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { vm.pending = null; action() }) { Text(stringResource(R.string.delete), color = MuseTones.danger) } },
            dismissButton = { TextButton(onClick = { vm.pending = null }) { Text(stringResource(R.string.cancel)) } })
    }
    if (vm.previewParts.isNotEmpty()) {
        AlertDialog(onDismissRequest = { vm.previewParts = emptyList() }, title = { Text(vm.previewParts.first().name) },
            text = { LazyColumn { items(vm.previewParts) { SelectionContainer { Text(it.body) } } } },
            confirmButton = { TextButton(onClick = { vm.previewParts = emptyList() }) { Text(stringResource(R.string.back)) } })
    }
    vm.source?.let { source ->
        AlertDialog(onDismissRequest = { vm.source = null }, title = { Text(source.name + " · #" + source.position) },
            text = { LazyColumn { item { SelectionContainer { Text(source.body) } } } },
            confirmButton = { TextButton(onClick = { vm.source = null }) { Text(stringResource(R.string.back)) } })
    }
}

@Composable
private fun pageTitle(vm: BotWorkspace): String = when (vm.page) {
    BotPage.LIBRARY -> stringResource(R.string.nm_bot_library)
    BotPage.EDIT -> stringResource(if (vm.editing == null) R.string.nm_bot_new else R.string.common_edit)
    BotPage.CHAT -> vm.bot?.spec?.name.orEmpty() + " · v" +
        (vm.library.threads.find { it.id == vm.thread }?.revision ?: vm.bot?.revision)
    BotPage.DETAIL -> vm.bot?.spec?.name.orEmpty()
    BotPage.TRIAL -> stringResource(R.string.nm_bot_trial)
    BotPage.PROJECTS, BotPage.PROJECT -> stringResource(R.string.nm_bot_projects)
    BotPage.DOCS -> stringResource(R.string.nm_bot_docs)
    BotPage.MEMORY -> stringResource(R.string.settings_memory)
    BotPage.TEAM -> stringResource(R.string.nm_bot_team)
    BotPage.HISTORY -> stringResource(R.string.nm_bot_versions)
    BotPage.HANDOFF -> stringResource(R.string.nm_bot_handoff)
}

@Composable
private fun Actions(vm: BotWorkspace) {
    when (vm.page) {
        BotPage.LIBRARY -> BotButton(Icons.Outlined.Add, R.string.nm_bot_new) { vm.edit() }
        BotPage.DETAIL -> BotButton(Icons.Outlined.Edit, R.string.common_edit) { vm.edit(vm.bot) }
        BotPage.PROJECTS -> BotButton(Icons.Outlined.Add, R.string.nm_a11y_add) { vm.editProject() }
        BotPage.EDIT -> Save(vm.draft.valid()) { vm.save() }
        BotPage.MEMORY -> vm.note?.let { note ->
            Save(note.body.isNotBlank() && note.body.length <= 4000) {
                vm.note?.takeIf { it.id == note.id }?.let { vm.updateNote(it) }
            }
        } ?: BotButton(Icons.Outlined.Add, R.string.nm_a11y_add) { vm.note = BotNote() }
        BotPage.CHAT -> BotButton(Icons.Outlined.Groups, R.string.nm_bot_team) { vm.consult() }
        BotPage.PROJECT -> Save(vm.project.name.isNotBlank() && vm.project.roles.isNotEmpty()) { vm.saveProject() }
        else -> Unit
    }
}

@Composable
private fun Save(enabled: Boolean, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, colors = ButtonDefaults.buttonColors(MuseTones.ink, MuseTones.onInk)) {
        Text(stringResource(R.string.save))
    }
}

/** 使用标准触摸尺寸与可读标签。 */
@Composable
internal fun BotButton(icon: ImageVector, label: Int, click: () -> Unit) {
    IconButton(onClick = click, modifier = Modifier.size(48.dp)) {
        Icon(icon, stringResource(label), tint = MuseTones.ink, modifier = Modifier.size(22.dp))
    }
}

/** 图标和名称组成一个按钮，右侧可以放独立动作。 */
@Composable
internal fun BotRow(icon: ImageVector, name: String, subtitle: String = "", onOpen: () -> Unit,
    end: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MuseTones.surface2),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 54.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onOpen)
            .padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = MuseTones.ink, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(name, color = MuseTones.ink, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, color = MuseTones.muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        end()
    }
}

/** 标注输入用途，避免仅靠提示文字识别字段。 */
@Composable
internal fun Field(text: String, label: Int, lines: Int = 1, enabled: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(text, onChange, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(label)) },
        enabled = enabled, minLines = lines, maxLines = if (lines == 1) 1 else 12, singleLine = lines == 1,
        shape = RoundedCornerShape(18.dp))
}

/** 简短分区标题。 */
@Composable
internal fun Section(text: String) {
    Text(text, color = MuseTones.muted, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
private fun BotList(vm: BotWorkspace, prefillMain: (String) -> Unit) {
    val example = stringResource(R.string.nm_bot_creation_example)
    var filter by remember { mutableStateOf("") }
    var archive by remember { mutableStateOf(false) }
    val bots = vm.library.bots.filter { it.archived == archive && it.spec.name.contains(filter.trim(), true) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Field(filter, R.string.nm_drawer_search) { filter = it } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { BotRow(Icons.Outlined.Book, stringResource(R.string.nm_bot_docs),
                    vm.library.docs.size.toString(), { vm.open(BotPage.DOCS) }) }
                Box(Modifier.weight(1f)) { BotRow(Icons.Outlined.Folder, stringResource(R.string.nm_bot_projects),
                    vm.library.projects.size.toString(), { vm.open(BotPage.PROJECTS) }) }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (archive) R.string.nm_bot_archive else R.string.nm_bot_library), Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold, color = MuseTones.ink)
                TextButton(onClick = { archive = !archive }) { Text(stringResource(if (archive) R.string.nm_bot_library else R.string.nm_bot_archive)) }
            }
        }
        if (bots.isEmpty() && !vm.busy && vm.issue == 0) item {
            Column(Modifier.fillMaxWidth().background(MuseTones.surface2, RoundedCornerShape(22.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    filter.isNotBlank() -> {
                        Text(stringResource(R.string.nm_bot_no_match), color = MuseTones.ink)
                        TextButton(onClick = { filter = "" }) { Text(stringResource(R.string.nm_bot_clear_filter)) }
                    }
                    archive -> {
                        Text(stringResource(R.string.nm_bot_empty_archive), color = MuseTones.muted)
                        TextButton(onClick = { archive = false }) { Text(stringResource(R.string.nm_bot_library)) }
                    }
                    else -> {
                        Text(stringResource(R.string.nm_bot_empty_library), color = MuseTones.ink)
                        Text(example, color = MuseTones.muted, style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = { prefillMain(example) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.nm_drawer_main_chat))
                        }
                    }
                }
            }
        }
        items(bots, key = { it.id }) { role ->
            val latest = vm.library.threads.firstOrNull { it.bot == role.id }
            val open: () -> Unit = {
                vm.select(role.id)
                if (!role.archived) vm.chat(latest)
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MuseTones.surface2)) {
                BotRow(if (role.pinned) Icons.Outlined.Star else Icons.Outlined.SmartToy, role.spec.name,
                    role.spec.instructions.trim(), onOpen = open)
                if (latest != null) Text(stringResource(R.string.nm_bot_latest_chat, latest.title),
                    Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall,
                    color = MuseTones.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!role.archived) TextButton(onClick = open, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                        Text(stringResource(if (latest == null) R.string.new_chat else R.string.nm_bot_resume))
                    }
                    TextButton(onClick = { vm.select(role.id) }, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.nm_bot_manage))
                    }
                }
            }
        }
        if (!archive) item {
            Button(onClick = { vm.edit() }, Modifier.fillMaxWidth().heightIn(min = 50.dp),
                colors = ButtonDefaults.buttonColors(MuseTones.ink, MuseTones.onInk)) {
                Text(stringResource(R.string.nm_bot_new))
            }
        }
    }
}

@Composable
private fun Detail(vm: BotWorkspace) {
    val role = vm.bot ?: return
    val confirm = stringResource(R.string.nm_bot_delete)
    val context = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            var showAll by remember { mutableStateOf(false) }
            SelectionContainer { Text(role.spec.instructions, color = MuseTones.ink,
                maxLines = if (showAll) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis) }
            if (role.spec.instructions.length > 75 || role.spec.instructions.count { it == '\n' } > 4) {
                TextButton(onClick = { showAll = !showAll }) { Text(stringResource(if (showAll) R.string.back else R.string.nm_more)) }
            }
        }
        if (!role.archived) item {
            BotRow(Icons.Outlined.Add, stringResource(R.string.new_chat), onOpen = { vm.chat() })
        }
        if (!role.archived) items(vm.library.projects.filter { role.id in it.roles }) { project ->
            BotRow(Icons.Outlined.Folder, project.name, stringResource(R.string.new_chat), { vm.chat(projectKey = project.id) })
        }
        item { BotRow(Icons.Outlined.Psychology, stringResource(R.string.settings_memory), onOpen = { vm.reviewMemory() }) }
        item { BotRow(Icons.Outlined.History, stringResource(R.string.nm_bot_versions), "v" + role.revision, { vm.revisions() }) }
        item { BotRow(Icons.Outlined.ContentCopy, stringResource(R.string.sessionlist_duplicate), onOpen = { vm.edit(spec = role.spec.portable()) }) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { vm.mutate { mark(role.id, !role.pinned, role.archived) } }) {
                    Text(stringResource(if (role.pinned) R.string.sessionlist_unpin else R.string.sessionlist_pin))
                }
                TextButton(onClick = { vm.mutate { mark(role.id, role.pinned, !role.archived) } }) {
                    Text(stringResource(if (role.archived) R.string.nm_bot_restore else R.string.nm_bot_archive))
                }
                BotButton(Icons.Outlined.Delete, R.string.delete) {
                    vm.pending = confirm to { vm.mutate(true) { deleteBot(role.id) } }
                }
            }
        }
        if (vm.library.threads.any { it.bot == role.id }) item { Section(stringResource(R.string.browser_history_title)) }
        items(vm.library.threads.filter { it.bot == role.id }, key = { it.id }) { row ->
            val title = vm.library.projects.find { it.id == row.project }?.name.orEmpty()
            BotRow(Icons.Outlined.ChatBubbleOutline, row.title, "v" + row.revision + "  " + title, { vm.chat(row) }) {
                BotButton(Icons.Outlined.Delete, R.string.delete) {
                    vm.pending = context.getString(R.string.mcp_delete_title, row.title) to { vm.mutate { deleteThread(row.id) } }
                }
            }
        }
    }
}

@Composable
internal fun TurnDetails(vm: BotWorkspace, turn: BotTurn, trial: Boolean) {
    val clipboard = LocalClipboardManager.current
    TurnExtras(vm, turn)
    if (turn.schedule.isNotBlank()) Section(stringResource(R.string.scheduled_tasks_title))
    if (turn.sources.isNotEmpty()) Section(stringResource(R.string.nm_bot_sources))
    turn.sources.forEachIndexed { index, source ->
        TextButton(onClick = { vm.source = source }) {
            Text("[${index + 1}] ${source.name} · #${source.position}", maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Text(turn.model + turn.tokens?.let { " · $it tokens" }.orEmpty(), color = MuseTones.muted,
        style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
    if (!trial) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        BotButton(Icons.Outlined.ContentCopy, R.string.common_copy) { clipboard.setText(AnnotatedString(turn.answer)) }
        BotButton(Icons.Outlined.Psychology, R.string.nm_bot_remember) { vm.reviewMemory(turn.answer) }
        BotButton(Icons.Outlined.SwapHoriz, R.string.nm_bot_handoff) {
            vm.handoff = turn.answer.take(12000)
            vm.open(BotPage.HANDOFF)
        }
    }
}
