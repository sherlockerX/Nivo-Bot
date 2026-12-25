package io.github.nanomuse.ui.bots

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.R
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.data.repository.SkillRepository
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.bots.*
import io.github.nanomuse.coach.CoachLessonPrep
import io.github.nanomuse.library.LibraryEntry
import io.github.nanomuse.library.LibraryIndex
import com.openminis.app.MinisApp
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 工作区内的页面层级，系统返回键始终回到来源。 */
internal enum class BotPage { LIBRARY, DETAIL, EDIT, CHAT, DOCS, PROJECTS, PROJECT, MEMORY, HISTORY, HANDOFF, TEAM, TRIAL }

/** 同一导航条目持有一个工作区；不会把草稿和个人材料写进系统状态。 */
internal class BotWorkspace(context: Context, private val providers: ProviderRepository,
    private val skills: SkillRepository?, create: Boolean, initialDraft: String? = null, shortcut: String = "") : ViewModel() {
    private val app = context.applicationContext
    private val store = BotStore(app)
    private val engine = BotEngine(app, providers, skills, store)
    private val account = AccountData.captureOperation()
    private var job: Job? = null
    private val invalidation = account.onInvalidated { job?.cancel() }
    private val stack = mutableStateListOf(BotPage.LIBRARY)
    val page get() = stack.last()
    var library by mutableStateOf(BotLibrary())
    var busy by mutableStateOf(false)
    var issue by mutableIntStateOf(0)
    var selected by mutableStateOf("")
    val bot get() = library.bots.firstOrNull { it.id == selected }
    var draft by mutableStateOf(BotSpec("", ""))
    var editing by mutableStateOf<BotVersion?>(null)
    var project by mutableStateOf(BotProject("", "", emptySet(), emptySet()))
    var projectId by mutableStateOf("")
    var thread by mutableStateOf("")
    var versions by mutableStateOf<List<BotVersion>>(emptyList())
    var turns by mutableStateOf<List<BotTurn>>(emptyList())
    var hasEarlier by mutableStateOf(false)
    var input by mutableStateOf("")
    var streaming by mutableStateOf("")
    var handoff by mutableStateOf(initialDraft.orEmpty())
    var models by mutableStateOf<List<Pair<String, String>>>(emptyList())
    var methods by mutableStateOf<List<Pair<String, String>>>(emptyList())
    var source by mutableStateOf<BotSource?>(null)
    var previewParts by mutableStateOf<List<BotSource>>(emptyList())
    var files by mutableStateOf<List<LibraryEntry>?>(null)

    /** 展开本地原文，无需模型。 */
    fun preview(doc: BotDoc) = run {
        previewParts = withContext(Dispatchers.IO) { store.preview(doc) }
    }
    var pending by mutableStateOf<Pair<String, () -> Unit>?>(null)

    var notes by mutableStateOf<List<BotNote>>(emptyList())
    var note by mutableStateOf<BotNote?>(null)
    var receipts by mutableStateOf<Map<String, String>>(emptyMap())
    var indexDoc by mutableStateOf<BotDoc?>(null)
    var vectorOptions by mutableStateOf<List<Pair<VectorSpace, String>>>(emptyList())
    var indexed by mutableStateOf<Map<String, VectorSpace>>(emptyMap())
    var progress by mutableStateOf("")
    private val embeddings = BotEmbeddings(providers, store)

    init {
        if (create) stack.add(BotPage.EDIT)
        if (initialDraft != null && !create) stack.add(BotPage.HANDOFF)
        run {
            refresh()
            val role = library.bots.find { it.id == shortcut.removePrefix("manage-") }
            if (role != null) {
                selected = role.id
                stack.add(BotPage.DETAIL)
                if (!role.archived && shortcut == role.id) {
                    loadChat(library.threads.firstOrNull { it.bot == role.id }, "", "", false)
                }
            }
            providers.awaitConfigLoaded()
            vectorOptions = withContext(Dispatchers.IO) { embeddings.options() }
            models = withContext(Dispatchers.IO) { CoachLessonPrep.modelChoices(providers).map {
                it.id to (it.model.displayName + " · " + providers.instance(it.providerInstanceId)?.label.orEmpty())
            } }
            methods = skills?.skills?.value.orEmpty().filter { it.isEnabled }.map { it.id to it.name }
        }
    }

    private fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        issue = 0
        job = viewModelScope.launch {
            try {
                account.requireCurrent()
                action()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (problem: BotProblem) { issue = problem.label }
            catch (_: Exception) { issue = R.string.nm_bot_failed }
            finally { streaming = ""; busy = false; progress = "" }
        }
    }

    private suspend fun refresh() {
        library = withContext(Dispatchers.IO) { store.library() }
        indexed = withContext(Dispatchers.IO) { store.spaces() }
    }

    /** 页面操作只在后台读写持久层。 */
    fun mutate(close: Boolean = false, action: BotStore.() -> Unit) = run {
        withContext(Dispatchers.IO) { store.action() }
        refresh()
        if (close) pop()
    }

    /** 停止流式请求，输入框保留原问题。 */
    fun stop() { job?.cancel() }

    /** 选择资料、查看版本等附属页返回后保留编辑内容。 */
    fun open(target: BotPage) { if (!busy) stack.add(target) }
    private fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    /** 回退时优先停止执行，不把在途结果交给另一角色。 */
    fun back(exit: () -> Unit) {
        when {
            busy -> stop()
            page == BotPage.MEMORY && note != null -> note = null
            stack.size == 1 -> exit()
            else -> pop()
        }
    }

    /** 当前角色详情。 */
    fun select(id: String) {
        if (busy) return
        selected = id
        open(BotPage.DETAIL)
    }

    /** 编辑时保留旧版本；复制和历史恢复不自动复制授权。 */
    fun edit(original: BotVersion? = null, spec: BotSpec = original?.spec ?: BotSpec("", "")) {
        if (busy) return
        draft = spec
        editing = original
        open(BotPage.EDIT)
    }

    /** 模板只接受纯角色字段。 */
    fun loadTemplate(text: String) {
        val spec = runCatching { Json.decodeFromString<BotSpec>(text).portable() }.getOrNull()
        if (spec?.valid() == true) draft = spec else issue = R.string.nm_bot_failed
    }

    /** 模板不包括资料、授权与记忆。 */
    fun template(): String = Json.encodeToString(draft.portable())

    /** 保存新角色或追加修订。 */
    fun save() = run {
        val id = withContext(Dispatchers.IO) { store.save(draft.copy(name = draft.name.trim()), editing) }
        refresh()
        if (BotPage.HANDOFF in stack) {
            pop()
            return@run
        }
        selected = id
        stack.clear()
        stack.addAll(listOf(BotPage.LIBRARY, BotPage.DETAIL))
    }

    /** 查看历史与回退。 */
    fun revisions() = run {
        versions = withContext(Dispatchers.IO) { store.versions(selected) }
        stack.add(BotPage.HISTORY)
    }

    /** 重建索引前必须在对话框确认文档与目标服务。 */
    fun buildIndex(doc: BotDoc, space: VectorSpace) = run {
        indexDoc = null
        try {
            withContext(Dispatchers.IO) {
                embeddings.build(doc.id, space) { count, total -> progress = "$count / $total" }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { throw BotProblem(R.string.nm_bot_index_error) }
        refresh()
    }

    /** 已完成回答只能作为待编辑草稿，项目中的回答默认限于该项目。 */
    fun reviewMemory(suggestion: String = "") = run {
        notes = withContext(Dispatchers.IO) { store.notes(selected) }
        note = if (suggestion.isBlank()) null else BotNote(body = suggestion, project = projectId, source = thread)
        stack.add(BotPage.MEMORY)
    }

    /** 连续点击可能在同一次重绘前发生；从实时草稿合并，避免后一个字段覆盖前一个。 */
    fun changeNote(id: String, change: BotNote.() -> BotNote) {
        if (busy) return
        val current = note?.takeIf { it.id == id } ?: return
        note = current.change()
    }

    /** 逐条保存、停用或删除，刷新时重新计算有效范围。 */
    fun updateNote(value: BotNote, remove: Boolean = false) = run {
        notes = withContext(Dispatchers.IO) {
            if (remove) store.forget(selected, value) else store.saveNote(selected, value.copy(body = value.body.trim()))
            store.notes(selected)
        }
        note = null
    }

    /** 用户点击允许才执行，拒绝也会单独留存。 */
    fun decide(action: BotProposal, approve: Boolean) = run {
        check(page == BotPage.CHAT)
        try {
            withContext(Dispatchers.IO) {
                if (approve) BotActions.execute(app, store, selected, thread, projectId, action)
                else store.decide(selected, thread, projectId, action, approve = false)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { issue = R.string.nm_bot_fail_action }
        receipts = withContext(Dispatchers.IO) { store.receipts(thread) }
    }

    var participants by mutableStateOf<Set<String>>(emptySet())
    var opinions by mutableStateOf<List<BotOpinion>>(emptyList())
    var accepted by mutableStateOf<Set<String>>(emptySet())
    var brief by mutableStateOf("")
    var consulted by mutableStateOf<List<String>>(emptyList())
    private var sourceQuestion = ""

    /** 会商默认只带输入框草稿，项目内只能邀请其他已授权成员。 */
    fun consult() {
        if (busy) return
        participants = emptySet()
        opinions = emptyList()
        accepted = emptySet()
        brief = input
        open(BotPage.TEAM)
    }

    /** 并发请求互相隔离；个别失败不会丢失其他成员的回答。 */
    fun askPeers() = run {
        check(page == BotPage.TEAM && participants.size in 1..3 && selected !in participants)
        accepted = emptySet()
        opinions = emptyList()
        val request = brief.trim()
        val members = library.bots.filter { it.id in participants && !it.archived }
        opinions = withContext(Dispatchers.IO) {
            BotCouncil.ask(store, engine, selected, members, request, projectId)
        }
    }

    /** 只有勾选的答案转回主笔草稿，不提交也不保存为长期记忆。 */
    fun combine() {
        if (busy || page != BotPage.TEAM) return
        val choices = opinions.filter { it.role.id in accepted && it.turn != null }
        if (choices.isEmpty()) return
        consulted = choices.map { it.role.spec.name }
        sourceQuestion = brief.trim()
        input = BotCouncil.compose(sourceQuestion, choices)
        pop()
    }

    /** 会话只在保存首轮成功时创建。 */
    fun chat(row: BotThread? = null, projectKey: String = "", initial: String = "", trial: Boolean = false) = run {
        loadChat(row, projectKey, initial, trial)
    }

    private suspend fun loadChat(row: BotThread?, projectKey: String, initial: String, trial: Boolean) {
        val loaded = withContext(Dispatchers.IO) { row?.let { store.history(it.id, 41) }.orEmpty() }
        thread = row?.id.orEmpty()
        projectId = row?.project ?: projectKey
        hasEarlier = loaded.size > 40
        turns = loaded.takeLast(40)
        consulted = emptyList()
        receipts = if (row == null) emptyMap() else withContext(Dispatchers.IO) { store.receipts(row.id) }
        input = initial
        stack.add(if (trial) BotPage.TRIAL else BotPage.CHAT)
    }

    /** 旧消息按页读取，不改变发送时的上下文限制。 */
    fun earlier() = run {
        val older = withContext(Dispatchers.IO) { store.history(thread, 41, turns.size) }
        hasEarlier = older.size > 40
        turns = older.takeLast(40) + turns
    }

    /** 交接只带经用户预览的文本，切换角色后仍须主动发送。 */
    fun transfer(id: String) {
        if (busy) return
        val text = handoff
        stack.clear()
        stack.add(BotPage.LIBRARY)
        select(id)
        chat(initial = text)
        handoff = ""
    }

    /** 用户选择文件后才复制到本地库。 */
    fun importDocument(uri: Uri) = loadMaterial { BotImport.read(app, uri) }

    /** 系统资源库扫描仅在主动选择时发生。 */
    fun browse() = run {
        files = LibraryIndex.scan(app, (app as MinisApp).chatRepository).filter {
            it.item.file.extension.lowercase() in setOf("txt", "md", "markdown", "pdf", "csv", "tsv", "json")
        }
    }

    /** 二次确认所选资料仍对当前账号可见，导入独立副本。 */
    fun importFile(file: LibraryEntry) = loadMaterial {
        val matches = LibraryIndex.scan(app, (app as MinisApp).chatRepository)
        check(matches.any { it.sessionId == file.sessionId && it.item.file == file.item.file })
        BotImport.fromLibrary(app, file)
    }

    private fun loadMaterial(read: suspend () -> Pair<String, List<String>>) = run {
        val id = withContext(Dispatchers.IO) {
            try {
                val (name, pages) = read()
                ensureActive()
                store.importDoc(name, pages)
            } catch (error: BotProblem) { throw error }
            catch (_: Exception) { throw BotProblem(R.string.nm_bot_import_error) }
        }
        refresh()
        if (page == BotPage.EDIT) draft = draft.copy(docs = draft.docs + id)
        if (page == BotPage.PROJECT) project = project.copy(docs = project.docs + id)
    }

    /** 新建或编辑共享项目。 */
    fun editProject(id: String = "") = run {
        projectId = id
        project = withContext(Dispatchers.IO) { store.project(id) } ?: BotProject("", "", emptySet(), emptySet())
        stack.add(BotPage.PROJECT)
    }

    /** 保存项目授权，不修改其他会话的角色。 */
    fun saveProject() = mutate(true) { saveProject(projectId.ifBlank { UUID.randomUUID().toString() }, project) }

    /** 根据用户描述拟定职责，不给草稿自行附加权限。 */
    fun design() = run {
        val designer = BotSpec("Shiqi", "Write a concise reusable instruction in the request language. Include method, evidence, boundaries and stopping criteria. Return only the instruction. Do not claim tools.", draft.model)
        val answer = withContext(Dispatchers.IO) { engine.generate(designer, draft.name + "\n" + draft.instructions) }
        draft = draft.copy(instructions = answer.answer.take(8000))
    }

    /** 试聊只使用指令；普通对话以数据库中的有效授权为准。 */
    fun send() = run {
        val question = input.trim()
        if (question.isBlank()) return@run
        val trial = page == BotPage.TRIAL
        val active = bot
        val previous = turns
        val result = withContext(Dispatchers.IO) {
            val spec = if (trial) draft.portable().copy(model = draft.model)
                else store.resolve(checkNotNull(active).id, thread, projectId)
            val original = if (trial || projectId.isBlank()) null else checkNotNull(store.project(projectId))
            val project = original?.forRole(selected)
            val effective = original?.restrictDefaults(selected, spec) ?: spec
            val memory = if (trial) "" else store.memory(selected, projectId)
            val query = if (consulted.isEmpty()) question else sourceQuestion.takeIf { question.startsWith(it) }.orEmpty()
            // 另一窗口可能已处理操作卡，沿用界面缓存会把已执行误报成未确认。
            val decisions = if (thread.isBlank()) emptyMap() else store.receipts(thread)
            receipts = decisions
            val turn = engine.generate(effective, question, previous, project, memory, interactive = !trial,
                query = query, synthesis = consulted.isNotEmpty(), receipts = decisions) { streaming = it }.copy(peers = consulted)
            ensureActive()
            if (original != null) check(store.project(projectId) == original)
            val id = if (trial) "" else store.append(checkNotNull(active), thread, projectId, spec, turn)
            id to turn
        }
        consulted = emptyList()
        thread = result.first
        turns = previous + result.second
        input = ""
        if (!trial) refresh()
    }

    /** 释放页面资源，禁止在用户切换后继续写入。 */
    override fun onCleared() {
        invalidation.close()
        job?.cancel()
        store.close()
    }
}
