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
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

private fun Set<String>.toggle(id: String) = if (id in this) this - id else this + id

@Composable
internal fun Choice(name: String, checked: Boolean, enabled: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(enabled = enabled, onClick = change)
        .heightIn(min = 48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), color = MuseTones.ink)
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ImportDoc(vm: BotWorkspace) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importDocument(uri)
    }
    Row {
    TextButton(onClick = { launcher.launch(arrayOf("text/*", "application/pdf", "application/x-markdown")) }, enabled = !vm.busy) {
        Icon(Icons.Outlined.AttachFile, null)
        Text(stringResource(R.string.chat_attach_add_file))
    }
    TextButton(onClick = vm::browse, enabled = !vm.busy) {
        Icon(Icons.Outlined.Folder, null)
        Text(stringResource(R.string.nm_tab_library))
    }
    }
    vm.files?.let { files ->
        AlertDialog(onDismissRequest = { vm.files = null }, title = { Text(stringResource(R.string.nm_tab_library)) },
            text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (files.isEmpty()) item { Text(stringResource(R.string.nm_library_empty_artifacts_title)) }
                items(files) { file ->
                    BotRow(Icons.Outlined.Description, file.item.file.name, file.sessionTitle ?: file.linuxPath,
                        { vm.files = null; vm.importFile(file) })
                }
            } }, dismissButton = {}, confirmButton = {
                TextButton(onClick = { vm.files = null }) { Text(stringResource(R.string.cancel)) }
            })
    }
}

/** 角色草稿可独立试聊，模型、只读数据和技能按需配置。 */
@Suppress("DEPRECATION")
@Composable
internal fun Editor(vm: BotWorkspace) {
    val spec = vm.draft
    val clipboard = LocalClipboardManager.current
    var options by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<BotSpec?>(null) }
    val enabled = !vm.busy
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (spec.name.isBlank() && spec.instructions.isBlank()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.nm_bot_reviewer to R.string.nm_bot_review_guide,
                    R.string.nm_bot_editor to R.string.nm_bot_editor_guide).forEach { (label, guide) ->
                    val name = stringResource(label)
                    val instructions = stringResource(guide)
                    OutlinedButton(onClick = { vm.draft = vm.draft.copy(name = name, instructions = instructions) },
                        modifier = Modifier.weight(1f), enabled = enabled) { Text(name) }
                }
            }
        }
        Field(spec.name, R.string.soul_field_name, enabled = enabled) { vm.draft = vm.draft.copy(name = it.take(60)) }
        Field(spec.instructions, R.string.nm_bot_instructions, 5, enabled) { vm.draft = vm.draft.copy(instructions = it.take(8000)) }
        Row {
            TextButton(onClick = { restoring = spec; vm.design() }, enabled = enabled && spec.instructions.isNotBlank()) {
                Text(stringResource(R.string.nm_bot_design))
            }
            if (restoring != null) BotButton(Icons.Outlined.Undo, R.string.nm_bot_restore) {
                if (enabled) { vm.draft = vm.draft.copy(instructions = restoring!!.instructions); restoring = null }
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { vm.chat(trial = true) }, enabled = enabled && spec.valid()) { Text(stringResource(R.string.nm_bot_trial)) }
        }
        BotRow(Icons.Outlined.Tune, stringResource(R.string.scheduled_task_field_model),
            if (spec.model.isBlank()) stringResource(R.string.scheduled_task_model_default)
            else vm.models.find { it.first == spec.model }?.second ?: stringResource(R.string.model_picker_no_models),
            { options = !options })
        if (options) {
            Choice(stringResource(R.string.scheduled_task_model_default), spec.model.isBlank(), enabled) { vm.draft = vm.draft.copy(model = "") }
            vm.models.forEach { (id, name) -> Choice(name, id == spec.model, enabled) { vm.draft = vm.draft.copy(model = id) } }
        }
        Text(stringResource(R.string.nm_bot_private), color = MuseTones.muted, style = MaterialTheme.typography.bodySmall)
        Collapsible(Icons.Outlined.Book, R.string.nm_bot_docs, spec.docs.size) {
            vm.library.docs.forEach { doc ->
                Choice(doc.name, doc.id in spec.docs, enabled) { vm.draft = vm.draft.copy(docs = vm.draft.docs.toggle(doc.id)) }
            }
            ImportDoc(vm)
        }
        val reads = BotCapability.entries.count { it.key in spec.permissions }
        Collapsible(Icons.Outlined.Lock, R.string.nm_bot_methods, reads) {
            BotCapability.entries.forEach { item -> Choice(stringResource(item.label), item.key in spec.permissions, enabled) {
                vm.draft = vm.draft.copy(permissions = vm.draft.permissions.toggle(item.key))
            } }
        }
        ToolAndSearchOptions(vm, spec, enabled)
        if (vm.methods.isNotEmpty()) Collapsible(Icons.Outlined.Psychology, R.string.settings_skills, spec.skills.size) {
            vm.methods.forEach { (id, name) -> Choice(name, id in spec.skills, enabled && (id in spec.skills || spec.skills.size < 3)) {
                vm.draft = vm.draft.copy(skills = vm.draft.skills.toggle(id))
            } }
        }
        Row {
            TextButton(onClick = { clipboard.setText(AnnotatedString(vm.template())) }, enabled = enabled && spec.valid()) {
                Text(stringResource(R.string.mcp_export_copy))
            }
            TextButton(onClick = { vm.loadTemplate(clipboard.getText()?.text.orEmpty()) }, enabled = enabled) {
                Text(stringResource(R.string.skill_import_tab_paste))
            }
        }
    }
}

/** 项目选择角色与资料，单独维护共享边界。 */
@Composable
internal fun Materials(vm: BotWorkspace) {
    val project = vm.project
    val context = LocalContext.current
    val enabled = !vm.busy
    var note by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (vm.page) {
            BotPage.PROJECTS -> {
                item { BotRow(Icons.Outlined.Add, stringResource(R.string.nm_bot_projects), onOpen = { vm.editProject() }) }
                items(vm.library.projects, key = { it.id }) { item ->
                    BotRow(Icons.Outlined.Folder, item.name, onOpen = { vm.editProject(item.id) }) {
                        BotButton(Icons.Outlined.Delete, R.string.delete) {
                            vm.pending = context.getString(R.string.nm_bot_delete_project, item.name) to { vm.mutate { deleteProject(item.id) } }
                        }
                    }
                }
            }
            BotPage.PROJECT -> {
                item { Field(project.name, R.string.soul_field_name, enabled = enabled) { vm.project = vm.project.copy(name = it.take(80)) } }
                item { Field(project.brief, R.string.nm_bot_instructions, 3, enabled) { vm.project = vm.project.copy(brief = it.take(3000)) } }
                item { Section(stringResource(R.string.nm_bot_project_info)) }
                items(vm.library.bots.filterNot { it.archived }) { role ->
                    Choice(role.spec.name, role.id in project.roles, enabled) { vm.project = vm.project.copy(roles = vm.project.roles.toggle(role.id)) }
                }
                item { Section(stringResource(R.string.nm_bot_docs)) }
                items(vm.library.docs) { doc ->
                    Choice(doc.name, doc.id in project.docs, enabled) { vm.project = vm.project.copy(docs = vm.project.docs.toggle(doc.id)) }
                }
                item { ImportDoc(vm) }
                if (project.docs.isNotEmpty()) items(vm.library.bots.filter { it.id in project.roles }) { role ->
                    val granted = project.forRole(role.id).docs
                    Collapsible(Icons.Outlined.Lock, R.string.nm_bot_docs, granted.size, role.spec.name) {
                        vm.library.docs.filter { it.id in project.docs }.forEach { doc ->
                            Choice(doc.name, doc.id in granted, enabled) {
                                val current = vm.project
                                if (role.id in current.roles && doc.id in current.docs) {
                                    val access = current.forRole(role.id).docs.toggle(doc.id)
                                    vm.project = current.copy(individual = current.individual + (role.id to access))
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                item { ImportDoc(vm) }
                item { Field(title, R.string.soul_field_name, enabled = enabled) { title = it.take(100) } }
                item { Field(note, R.string.nm_bot_note, 3, enabled) { note = it.take(50000) } }
                item {
                    Button(onClick = {
                        val name = title.trim()
                        val body = note
                        vm.mutate { importDoc(name, body.chunked(1000)) }
                        title = ""
                        note = ""
                    }, enabled = enabled && note.isNotBlank() && title.isNotBlank()) { Text(stringResource(R.string.save)) }
                }
                items(vm.library.docs, key = { it.id }) { doc ->
                    BotRow(Icons.Outlined.Description, doc.name, onOpen = { vm.preview(doc) }) {
                        BotButton(if (doc.id in vm.indexed) Icons.Outlined.CheckCircle else Icons.AutoMirrored.Outlined.ManageSearch,
                            R.string.nm_bot_vectors) { vm.indexDoc = doc }
                        BotButton(Icons.Outlined.Delete, R.string.delete) {
                            vm.pending = context.getString(R.string.mcp_delete_title, doc.name) to { vm.mutate { deleteDoc(doc.id) } }
                        }
                    }
                }
            }
        }
    }
}

/** 手动交接、记忆审阅和版本恢复都要求明确操作。 */
@Composable
internal fun Review(vm: BotWorkspace) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (vm.page) {
            BotPage.HANDOFF -> {
                item { Field(vm.handoff, R.string.nm_bot_handoff, 5) { vm.handoff = it.take(12000) } }
                val targets = run {
                    val terms = BotSearch.tokens(vm.handoff.take(1200))
                    vm.library.bots.filter { !it.archived && it.id != vm.selected }.sortedByDescending { role ->
                        val name = BotSearch.tokens(role.spec.name)
                        val method = BotSearch.tokens(role.spec.instructions.take(600))
                        3 * name.intersect(terms).size + method.intersect(terms).size
                    }
                }
                if (targets.isEmpty()) item {
                    BotRow(Icons.Outlined.Add, stringResource(R.string.nm_bot_new), onOpen = { vm.edit() })
                }
                items(targets) { target ->
                    BotRow(Icons.Outlined.SmartToy, target.spec.name, target.spec.instructions, { vm.transfer(target.id) })
                }
            }
            else -> items(vm.versions) { role ->
                Section("v" + role.revision)
                SelectionContainer { Text(role.spec.instructions, color = MuseTones.ink) }
                if (role.revision != vm.bot?.revision) TextButton(onClick = { vm.edit(vm.bot, role.spec.portable()) }) {
                    Text(stringResource(R.string.nm_bot_restore))
                }
            }
        }
    }
}

@Composable
internal fun Collapsible(icon: ImageVector, label: Int, count: Int, name: String? = null, body: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val toggle = { expanded = !expanded }
    BotRow(icon, (name ?: stringResource(label)) + " · " + count, onOpen = toggle) {
        BotButton(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, label, toggle)
    }
    if (expanded) body()
}
