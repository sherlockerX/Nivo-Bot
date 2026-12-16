package io.github.nanomuse.ui.todo

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import io.github.nanomuse.ui.home.MuseTones
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.todo.TodoTask
import io.github.nanomuse.todo.TodoEditorSnapshot
import io.github.nanomuse.todo.widget.TodoWidgetActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID

private const val MAX_BACKUP_BYTES = io.github.nanomuse.todo.TodoBackupLimits.MAX_BACKUP_BYTES

/** 编辑入口和提交快照共用恢复方式，避免重建后丢失原修订号或跨账号复用。 */
internal fun todoEditorTaskSaver(ownerKey: String): Saver<TodoTask?, String> = Saver(
    save = { task -> task?.let(TodoEditorSnapshot::save) },
    restore = { value -> TodoEditorSnapshot.restore(value, ownerKey) },
)

/** 本地待办统一入口；账号变更销毁旧编辑状态，不使用模型服务。 */
@Composable
fun TodoTab(
    header: @Composable () -> Unit = {},
    bottomInset: Dp = 0.dp,
    onOpenEditor: (String) -> Unit = {},
    onOpenFocus: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val epoch by AccountData.epoch.collectAsState()
    key(epoch) {
        val store = remember(epoch) { runCatching { TodoStore.get(context) }.getOrNull() }
        if (store == null) Column { header(); Text(stringResource(R.string.nm_todo_unavailable), Modifier.padding(24.dp)) }
        else TodoPage(store, header, bottomInset, onOpenEditor, onOpenFocus)
    }
}

@Composable
private fun TodoPage(store: TodoStore, header: @Composable () -> Unit, bottomInset: Dp, onOpenEditor: (String) -> Unit, onOpenFocus: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    var reloadVersion by remember { mutableStateOf(0) }
    var hasLoadFailed by remember(store) { mutableStateOf(false) }
    var isLoading by remember(store) { mutableStateOf(true) }
    val tasks by remember(store, reloadVersion) {
        store.observeTasks().onEach { isLoading = false; hasLoadFailed = false }.catch {
            if (it is CancellationException) throw it
            isLoading = false
            hasLoadFailed = true
            emit(emptyList())
        }
    }.collectAsState(initial = emptyList())
    val categories by remember(store) { store.observeCategories() }.collectAsState(emptyList())
    val view by TodoUi.view.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var quickTitle by rememberSaveable { mutableStateOf("") }
    var isAdding by remember { mutableStateOf(false) }
    var changingTaskIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var attemptedTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var quickOperationId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    // 恢复窗口时使用打开编辑器时的完整快照，原revision继续参与冲突校验。
    var editTask by rememberSaveable(store.ownerKey, stateSaver = todoEditorTaskSaver(store.ownerKey)) {
        mutableStateOf<TodoTask?>(null)
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingTask by remember { mutableStateOf<TodoTask?>(null) }
    var isDoneOpen by rememberSaveable { mutableStateOf(false) }
    val isSearching by TodoUi.searchOpen.collectAsState()
    // 关掉搜索就清空关键词，列表回到分段视图。
    LaunchedEffect(isSearching) { if (!isSearching) query = "" }
    val listState = rememberLazyListState()
    io.github.nanomuse.ui.home.ScrollToTopOnReselect(listState)
    var isImportReview by remember { mutableStateOf(false) }
    var importContent by remember { mutableStateOf<String?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    var importSummary by remember { mutableStateOf<String?>(null) }
    val destination by TodoWidgetActions.destination.collectAsState()
    // 现有编辑器和确认弹窗优先，保留草稿，等任务实际载入后才解析桌面目标。
    val isOccupied = editTask != null || deletingTask != null || isImportReview || importSummary != null
    LaunchedEffect(destination, isLoading, hasLoadFailed, isOccupied) {
        val target = destination ?: return@LaunchedEffect
        if (target.isNew && editTask?.id == "") {
            TodoWidgetActions.destination.compareAndSet(target, null)
            return@LaunchedEffect
        }
        if (isLoading || isOccupied || hasLoadFailed) return@LaunchedEffect
        if (!TodoWidgetActions.destination.compareAndSet(target, null)) return@LaunchedEffect
        TodoUi.back()
        TodoUi.searchOpen.value = false
        selectedStatus = null
        query = ""
        selectedId = null
        when {
            target.owner.isNotEmpty() && target.owner != TodoWidgetActions.ownerToken(store.ownerKey) ->
                snackbars.showSnackbar(context.getString(R.string.nm_todo_refresh_selection))
            target.isNew -> editTask = TodoTask(ownerKey = store.ownerKey, title = quickTitle, scheduledDay = LocalDate.now().toEpochDay())
            target.taskId == null -> listState.scrollToItem(0)
            tasks.any { it.id == target.taskId } -> selectedId = target.taskId
            else -> snackbars.showSnackbar(context.getString(R.string.nm_todo_refresh_selection))
        }
    }
    val selectedTask = tasks.firstOrNull { it.id == selectedId }
    // 排序和标签JSON解析只随数据变化执行，输入每个字时只匹配已缓存的字段。
    val searchable = remember(tasks) { tasks.sortedWith(compareBy<TodoTask> { it.status == "done" }
        .thenBy { it.dueDay ?: Long.MAX_VALUE }.thenByDescending { it.updatedAt }).map { task ->
            task to listOf(task.id, task.title, task.notes, task.groupName, task.tags().joinToString(" "))
        } }
    val filtered = remember(searchable, query, selectedStatus) { searchable.filter { (task, fields) ->
        (selectedStatus == null || task.status == selectedStatus) &&
            (query.isBlank() || fields.any { it.contains(query.trim(), ignoreCase = true) })
    }.map { it.first } }
    val sections = remember(filtered) {
        val today = LocalDate.now().toEpochDay()
        val grouped = filtered.groupBy { todoSection(it, today) }
        TodoSection.entries.mapNotNull { section -> grouped[section]?.let { section to it } }
    }
    val density = LocalDensity.current
    var footerHeight by remember { mutableStateOf(84.dp) }
    val failureText = stringResource(R.string.nm_todo_save_failed)
    // 文件选择器返回时重新核对发起身份，账号切换后不把旧文件交给新账号。
    var backupOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var backupEpoch by rememberSaveable { mutableStateOf<Long?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && backupOwner == store.ownerKey && backupEpoch == store.ownerEpoch) scope.launch {
            try {
                val json = store.exportJson()
                check(AccountData.epoch.value == store.ownerEpoch)
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(json) }
                }
                snackbars.showSnackbar(context.getString(R.string.nm_todo_exported))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbars.showSnackbar(context.getString(R.string.nm_todo_backup_failed)) }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && backupOwner == store.ownerKey && backupEpoch == store.ownerEpoch) scope.launch {
            try {
                check(AccountData.epoch.value == store.ownerEpoch)
                val text = withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var count = input.read(buffer)
                        while (count >= 0) {
                            require(output.size() + count <= MAX_BACKUP_BYTES)
                            output.write(buffer, 0, count)
                            count = input.read(buffer)
                        }
                        output.toByteArray().toString(Charsets.UTF_8)
                    }
                }
                check(AccountData.epoch.value == store.ownerEpoch)
                importContent = text
                isImportReview = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbars.showSnackbar(context.getString(R.string.nm_todo_backup_failed)) }
        }
    }
    val backupAction by TodoUi.backupAction.collectAsState()
    LaunchedEffect(backupAction) {
        if (backupAction != null) {
            backupOwner = store.ownerKey
            backupEpoch = store.ownerEpoch
        }
        when (backupAction) {
            "export" -> exportLauncher.launch("nanomuse-tasks-${LocalDate.now()}.json")
            "import" -> importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        if (backupAction != null) TodoUi.backupAction.value = null
    }

    // 新建之后提示框里直接给出“开始专注”，点了就到专注页并选中这条待办。
    fun offerFocus(task: TodoTask) {
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            val result = snackbars.showSnackbar(context.getString(R.string.nm_todo_added, task.title),
                actionLabel = context.getString(R.string.nm_todo_start_focus), withDismissAction = true,
                duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) onOpenFocus(task.id)
        }
    }
    fun addQuickTask() {
        if (isAdding || quickTitle.isBlank()) return
        val title = quickTitle
        if (attemptedTitle != null && attemptedTitle != title) quickOperationId = UUID.randomUUID().toString()
        attemptedTitle = title
        isAdding = true
        scope.launch {
            try {
                val saved = store.saveTask(TodoTask(ownerKey = store.ownerKey, title = title), quickOperationId)
                offerFocus(saved)
                quickTitle = ""
                attemptedTitle = null
                quickOperationId = UUID.randomUUID().toString()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbars.showSnackbar(failureText) }
            finally { isAdding = false }
        }
    }
    fun toggleTask(task: TodoTask) {
        if (task.id in changingTaskIds) return
        changingTaskIds = changingTaskIds + task.id
        scope.launch {
            try {
                store.changeStatus(task.id, if (task.status == "done") "todo" else "done", task.revision,
                    UUID.randomUUID().toString(), if (task.status == "done") null else LocalDate.now().toEpochDay())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbars.showSnackbar(failureText) }
            finally { changingTaskIds = changingTaskIds - task.id }
        }
    }
    fun postponeTask(task: TodoTask) {
        if (task.id in changingTaskIds) return
        changingTaskIds = changingTaskIds + task.id
        scope.launch {
            try {
                // 推到明天：计划日改为明天；已过的截止日一并顺延，否则任务仍留在“逾期”里。
                val tomorrow = LocalDate.now().plusDays(1).toEpochDay()
                store.saveTask(task.copy(scheduledDay = tomorrow, dueDay = task.dueDay?.let { maxOf(it, tomorrow) }),
                    UUID.randomUUID().toString())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbars.showSnackbar(failureText) }
            finally { changingTaskIds = changingTaskIds - task.id }
        }
    }
    fun deleteTask(task: TodoTask) {
        if (task.id in changingTaskIds) return
        changingTaskIds = changingTaskIds + task.id
        scope.launch {
            try {
                store.deleteTask(task.id, task.revision, UUID.randomUUID().toString())
                deletingTask = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbars.showSnackbar(failureText) }
            finally { changingTaskIds = changingTaskIds - task.id }
        }
    }
    val row: @Composable (TodoTask, Int, Int) -> Unit = { task, index, count ->
        TodoListRow(task, todoRowShape(index, count), isLast = index == count - 1, isBusy = task.id in changingTaskIds,
            onOpen = { selectedId = it.id }, onToggle = { toggleTask(task) }, onFocus = { onOpenFocus(it.id) },
            onPostpone = { postponeTask(task) }, onDelete = { deletingTask = task })
    }
    val pageBackground = ChatColors.background
    Box(Modifier.fillMaxSize().background(pageBackground).imePadding()) {
        Column(Modifier.fillMaxSize()) {
            header()
            if (isSearching && view == TodoView.LIST) {
                val focus = remember { FocusRequester() }
                OutlinedTextField(query, { query = it }, placeholder = { Text(stringResource(R.string.nm_todo_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(20.dp)) },
                    singleLine = true, shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp).focusRequester(focus),
                    colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MuseTones.surface2,
                        focusedContainerColor = MuseTones.surface2, unfocusedBorderColor = Color.Transparent,
                        focusedBorderColor = Color.Transparent))
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
            // 与点子页一致，内容可滚到悬浮导航背后；末项通过contentPadding完整露出。
            LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(start = 18.dp, end = 18.dp,
                top = 8.dp, bottom = bottomInset + footerHeight + 14.dp)) {
                // 顶部各项带固定key：加载条或错误提示出现、消失时，下面的各项不会被当成另一项重建。
                if (isLoading) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
                if (hasLoadFailed) item(key = "failed") {
                    io.github.nanomuse.ui.home.MuseErrorState(stringResource(R.string.nm_todo_load_failed), Modifier.padding(bottom = 8.dp)) {
                        isLoading = true; hasLoadFailed = false; reloadVersion++
                    }
                }
                if (view == TodoView.LIST) {
                    item(key = "filters") { TodoFilterChips(tasks, selectedStatus) { selectedStatus = it } }
                    if (filtered.isEmpty() && !isLoading && !hasLoadFailed) item(key = "empty") { TodoEmptyState(stringResource(
                        if (tasks.isEmpty()) R.string.nm_todo_no_tasks else R.string.nm_todo_empty)) }
                    // 没有筛选和搜索时按逾期、今天、之后、无日期分段，已完成折叠在最后；筛选或搜索时平铺结果。
                    if (selectedStatus == null && query.isBlank()) sections.forEach { (section, rows) ->
                        val isDone = section == TodoSection.DONE
                        item(key = "section-${section.name}", contentType = "todo_section") {
                            TodoSectionHeader(section, rows.size, isFolded = if (isDone) !isDoneOpen else null,
                                onToggle = if (isDone) ({ isDoneOpen = !isDoneOpen }) else null)
                        }
                        // 勾选完成后任务会换位置，带上位移动画，不再瞬间跳到列表底部。
                        if (!isDone || isDoneOpen) itemsIndexed(rows, key = { _, task -> task.id }, contentType = { _, _ -> "todo_task" }) { index, task ->
                            Box(Modifier.animateItem()) { row(task, index, rows.size) }
                        }
                    } else {
                        item(key = "flat-gap") { Spacer(Modifier.height(12.dp)) }
                        itemsIndexed(filtered, key = { _, task -> task.id }, contentType = { _, _ -> "todo_task" }) { index, task ->
                            Box(Modifier.animateItem()) { row(task, index, filtered.size) }
                        }
                    }
                } else item(key = "view-${view.name}") {
                    when (view) {
                        TodoView.CALENDAR -> TodoCalendar(tasks) { selectedId = it.id }
                        TodoView.QUADRANTS -> TodoQuadrants(tasks) { selectedId = it.id }
                        TodoView.GROUPS -> TodoGroups(tasks, categories.filter { it.kind == "group" }.map { it.name }) { selectedId = it.id }
                        TodoView.CATEGORIES -> TodoCategoryManager(store, categories)
                        TodoView.STATUS -> TodoStatuses(tasks) { selectedId = it.id }
                        TodoView.STATS -> TodoStatisticsView(tasks) { selectedId = it.id }
                        TodoView.LIST -> Unit
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(pageBackground.copy(alpha = 0f), pageBackground, pageBackground)))
            .padding(bottom = bottomInset)) {
            Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 420.dp).fillMaxWidth()
                .onSizeChanged { size -> footerHeight = with(density) { size.height.toDp() } }) {
            if (view == TodoView.LIST) TodoQuickComposer(quickTitle, { quickTitle = it.take(500) }, isAdding, ::addQuickTask,
                onDetails = { editTask = TodoTask(ownerKey = store.ownerKey, title = quickTitle) })
            else {
                io.github.nanomuse.ui.home.MuseSecondaryButton(stringResource(R.string.nm_todo_new_task),
                    { editTask = TodoTask(ownerKey = store.ownerKey) },
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), icon = Icons.Outlined.Add)
            }
            }
        }
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + footerHeight))
    }
    editTask?.let { task -> TodoEditDialog(task, store, onDismiss = { editTask = null }, onSaved = { saved ->
        editTask = null
        if (task.id.isEmpty()) offerFocus(saved)
        if (task.id.isEmpty() && quickTitle == task.title) quickTitle = ""
    }) }
    if (selectedTask != null && editTask == null) TodoDetailDialog(selectedTask, store,
        onDismiss = { selectedId = null }, onEdit = { editTask = selectedTask }, onDeleted = { selectedId = null },
        onOpenEditor = { route -> selectedId = null; onOpenEditor(route) },
        onOpenFocus = { id -> selectedId = null; onOpenFocus(id) })
    deletingTask?.let { task -> AlertDialog(onDismissRequest = { if (task.id !in changingTaskIds) deletingTask = null },
        title = { Text(stringResource(R.string.nm_todo_delete)) }, text = { Text(stringResource(R.string.nm_todo_delete_notice)) },
        confirmButton = { TextButton(enabled = task.id !in changingTaskIds, onClick = { deleteTask(task) }) {
            Text(stringResource(R.string.nm_todo_delete), color = MuseTones.danger) } },
        dismissButton = { TextButton(onClick = { deletingTask = null }) { Text(stringResource(R.string.nm_todo_cancel)) } }) }
    importSummary?.let { summary -> AlertDialog(onDismissRequest = { importSummary = null },
        title = { Text(stringResource(R.string.nm_todo_import)) }, text = { Text(summary) },
        confirmButton = { TextButton(onClick = { importSummary = null }) { Text(stringResource(R.string.nm_todo_close)) } }) }
    if (isImportReview) AlertDialog(onDismissRequest = { if (!isImporting) { isImportReview = false; importContent = null } },
        title = { Text(stringResource(R.string.nm_todo_import)) },
        text = { Text(stringResource(R.string.nm_todo_import_notice)) },
        confirmButton = { TextButton(enabled = !isImporting, onClick = {
            val json = importContent ?: return@TextButton
            isImporting = true
            scope.launch {
                try {
                    val result = store.importJsonDetailed(json)
                    check(AccountData.epoch.value == store.ownerEpoch)
                    importSummary = context.getString(R.string.nm_todo_import_summary,
                        result.importedCount, result.keptLocalCount, result.missingEntryCount)
                    isImportReview = false
                    importContent = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { snackbars.showSnackbar(context.getString(R.string.nm_todo_backup_failed)) }
                finally { isImporting = false }
            }
        }) { Text(stringResource(R.string.nm_todo_import)) } },
        dismissButton = { TextButton(enabled = !isImporting, onClick = { isImportReview = false; importContent = null }) {
            Text(stringResource(R.string.nm_todo_cancel))
        } })
}
