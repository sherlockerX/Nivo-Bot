package io.github.nanomuse.bots

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.MinisApp
import com.openminis.app.data.model.*
import io.github.nanomuse.routines.ScheduledLoopbackProvider
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.focus.FocusStore
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在独立测试应用验证真实数据库升级和模型适配器，所有网络只走回环。 */
@RunWith(AndroidJUnit4::class)
class BotUpgradeInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<MinisApp>()

    /** 旧版的记忆不丢失；过期、停用和项目限制确实影响请求。 */
    @Test fun should_preserveOldNotes_when_upgradingDatabase() {
        check(app.packageName.endsWith(".uitest"))
        val store = BotStore(app, "-upgrade-" + UUID.randomUUID())
        try {
            app.openOrCreateDatabase(store.databaseName, 0, null).use { db ->
                db.execSQL("CREATE TABLE bots(id TEXT PRIMARY KEY,rev INTEGER,pinned INTEGER DEFAULT 0,archived INTEGER DEFAULT 0,memory TEXT DEFAULT '')")
                db.execSQL("CREATE TABLE versions(bot TEXT, rev INTEGER,spec TEXT NOT NULL,PRIMARY KEY(bot,rev))")
                db.execSQL("CREATE TABLE projects(id TEXT PRIMARY KEY,name TEXT,value TEXT)")
                db.execSQL("INSERT INTO bots(id,rev,memory) VALUES('old',1,'原始记忆')")
                db.execSQL("""INSERT INTO versions VALUES('old',1,'{"name":"旧角色","instructions":"旧指令"}')""")
                db.version = 1
            }
            assertEquals("原始记忆", store.memory("old"))
            assertEquals("旧角色", store.resolve("old", "", "").name)
            val old = store.notes("old").single()
            store.saveNote("old", old.copy(enabled = false))
            assertTrue(store.memory("old").isEmpty())
            assertTrue(runCatching { store.saveNote("old", old) }.isFailure)
            store.saveProject("p", BotProject("P", "", emptySet(), setOf("old")))
            store.saveNote("old", BotNote(body = "仅在项目", project = "p"))
            assertEquals("仅在项目", store.memory("old", "p"))
            assertTrue(store.memory("old").isEmpty())
            store.deleteProject("p")
            assertTrue(store.memory("old", "p").isEmpty())
            store.forget("old", store.notes("old").single())
            assertTrue(store.notes("old").isEmpty())
        } finally { store.close(); app.deleteDatabase(store.databaseName) }
    }

    private fun fixture(action: suspend BotStore.(BotEngine, BotSpec, ScheduledLoopbackProvider) -> Unit) {
        check(app.packageName.endsWith(".uitest"))
        runBlocking { withTimeout(30_000) { while (!app.subsystemsReady()) delay(100) } }
        val store = BotStore(app, "-upgrade-" + UUID.randomUUID())
        val providers = app.providerRepository
        val id = "fixture-" + UUID.randomUUID()
        runBlocking { providers.awaitConfigLoaded() }
        ScheduledLoopbackProvider(true).use { server ->
            try {
                providers.addInstance(ProviderInstance(id, "夹具", ProviderType.openAI, ProviderCredential.apiKey,
                    customBaseURL = server.baseUrl("upgrade"), appendV1Suffix = false))
                providers.addEntry(ModelEntry(id, LLMModel("fixture-chat", "测试", "本地夹具", contextWindow = 8192, maxOutputTokens = 256)))
                val entry = providers.config.value.modelEntries.single { it.providerInstanceId == id }
                val spec = BotSpec("甲", "REVIEWER", entry.id, permissions = setOf("create_todo", "start_focus"))
                runBlocking { withTimeout(60_000) { store.action(BotEngine(app, providers, null, store), spec, server) } }
            } finally { providers.removeInstance(id); store.close(); app.deleteDatabase(store.databaseName) }
        }
    }

    /** 两个连接同时决定同一提议；中断后不能重放或伪报成功。 */
    @Test fun should_acceptFirstDecisionOnly_when_twoWindowsRace() {
        check(app.packageName.endsWith(".uitest"))
        val suffix = "-race-" + UUID.randomUUID()
        val primary = BotStore(app, suffix)
        val other = BotStore(app, suffix)
        try {
            val spec = BotSpec("审阅", "整理资料", permissions = setOf(BotActions.TODO))
            val bot = primary.save(spec, null)
            val proposal = BotProposal(kind = BotActions.TODO, title = "整理")
            val interrupted = proposal.copy(id = UUID.randomUUID().toString())
            val turn = BotTurn("问题", "提议", emptyList(), "fixture", actions = listOf(proposal, interrupted))
            val thread = primary.append(primary.versions(bot).first(), "", "", spec, turn)
            other.receipts(thread)
            val outcomes = runBlocking {
                listOf(primary, other).mapIndexed { index, store -> async(Dispatchers.IO) {
                    runCatching { store.decide(bot, thread, "", proposal, approve = index == 0) }.isSuccess
                } }.awaitAll()
            }
            assertEquals(1, outcomes.count { it })
            val expected = if (outcomes.first()) BotActions.UNVERIFIED else BotActions.DECLINED
            assertEquals(expected, primary.receipts(thread)[proposal.id])
            primary.decide(bot, thread, "", interrupted, approve = true)
            primary.close()
            val receipts = other.receipts(thread)
            assertEquals(BotActions.UNVERIFIED, receipts[interrupted.id])
            assertFalse(BotActions.report(turn, receipts).contains("executed"))
            assertTrue(runCatching { other.decide(bot, thread, "", interrupted, approve = true) }.isFailure)
            other.recordResult(thread, interrupted.id, "fixture-task")
            assertTrue(runCatching { other.recordResult(thread, interrupted.id, "duplicate") }.isFailure)
            assertEquals("fixture-task", other.receipts(thread)[interrupted.id])
        } finally { primary.close(); other.close(); app.deleteDatabase(primary.databaseName) }
    }

    /** 中途取消请求时关闭真实连接，不替换原有索引。 */
    @Test fun should_keepPriorIndex_when_cancellingJob() = fixture { _, _, server ->
        val vector = BotEmbeddings(app.providerRepository, this)
        val space = vector.options().first { it.first.endpoint == server.baseUrl("upgrade") + "/embeddings" }.first.copy(model = "fixture-embedding")
        val doc = importDoc("B", listOf("火车"))
        vector.build(doc, space) { _, _ -> }
        coroutineScope {
            val job = launch(Dispatchers.IO) { vector.build(doc, space.copy(model = "hold-response")) { _, _ -> } }
            assertTrue(server.started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            withTimeout(3_000) { job.cancelAndJoin() }
            val reason = server.disconnected.poll(3, java.util.concurrent.TimeUnit.SECONDS)
            assertNotNull("服务器未在3秒内观测到连接关闭", reason)
            android.util.Log.i("BotIndexFixture", "关闭方式：$reason")
        }
        assertEquals(space, spaces()[doc])
        assertEquals("火车", vector.retrieve(space, setOf(doc), "交通").first.single().body)
    }

    /** 验证倒序返回、同义异词、越权资料、失效端点与清除。 */
    @Test fun should_rankAuthorizedVectors_when_keywordsDiffer() = fixture { _, _, server ->
        val vector = BotEmbeddings(app.providerRepository, this)
        val space = vector.options().first { it.first.endpoint == server.baseUrl("upgrade") + "/embeddings" }.first.copy(model = "fixture-embedding")
        val doc = importDoc("A", listOf("花草树木", "火车"))
        val other = importDoc("B", listOf("火车隐私"))
        vector.build(doc, space) { _, _ -> }
        vector.build(other, space) { _, _ -> }
        assertTrue(retrieve(setOf(doc), "交通").isEmpty())
        val hits = vector.retrieve(space, setOf(doc), "交通")
        assertEquals("火车", hits.first.single().body)
        assertEquals(space.model, hits.second)
        val bad = space.copy(endpoint = "https://invalid.test/embeddings")
        assertTrue(runCatching { vector.build(doc, bad) { _, _ -> } }.isFailure)
        assertEquals(space, spaces()[doc])
        assertEquals("fallback", vector.retrieve(bad, setOf(doc), "火车").second)
        clearIndex(doc)
        assertEquals("火车", vector.retrieve(space, setOf(doc), "火车").first.single().body)
        deleteDoc(other)
        assertTrue(spaces().isEmpty())
    }

    /** 两位会商者角色和记忆不互相串入，不创建私聊，也不注册写入工具。 */
    @Test fun should_splitContexts_when_consultingPeers() = fixture { engine, spec, server ->
        val author = save(spec, null)
        val left = save(spec.copy(name = "乙", instructions = "LEFT"), null)
        val right = save(spec.copy(name = "丙", instructions = "RIGHT"), null)
        saveNote(author, BotNote(body = "HIDDEN"))
        saveNote(left, BotNote(body = "PRIVATE_L"))
        val members = listOf(versions(left).first(), versions(right).first())
        val opinions = BotCouncil.ask(this, engine, author, members, "BRIEF", "")
        assertTrue(opinions.all { it.turn?.answer == "fixture-ok" && it.turn.actions.isEmpty() })
        val messages = listOf(server.take().messages, server.take().messages)
        assertTrue(messages.all { it.contains("BRIEF") && !it.contains("HIDDEN") })
        assertTrue(messages.single { it.contains("LEFT") }.contains("PRIVATE_L"))
        assertFalse(messages.single { it.contains("RIGHT") }.contains("PRIVATE_L"))
        assertTrue(library().threads.isEmpty())
        assertTrue(runCatching { BotCouncil.ask(this, engine, left, members, "BRIEF", "") }.isFailure)
    }

    /** 真正的模型工具事件只创建提议，写入需要明确确认，再次点击及撤权不能重放。 */
    @Test fun should_applyOnce_when_confirmingModelTool() = fixture { engine, spec, _ ->
        val bot = save(spec, null)
        val role = versions(bot).first()
        val tasks = TodoStore.get(app)
        val before = tasks.tasks().map { it.id }.toSet()
        val turn = engine.generate(spec, "CREATE", interactive = true)
        val action = turn.actions.single()
        val thread = append(role, "", "", spec, turn)
        assertEquals(before, tasks.tasks().map { it.id }.toSet())
        BotActions.execute(app, this, bot, thread, "", action)
        val task = tasks.tasks().single { it.id !in before }
        assertEquals("BOT_FIXTURE", task.title)
        assertEquals(task.id, receipts(thread)[action.id])
        assertTrue(runCatching { BotActions.execute(app, this, bot, thread, "", action) }.isFailure)
        tasks.deleteTask(task.id, task.revision, UUID.randomUUID().toString())
        val timer = BotProposal(kind = "start_focus", title = "Fixture focus", minutes = 5)
        append(role, thread, "", spec, turn.copy(actions = listOf(timer)))
        BotActions.execute(app, this, bot, thread, "", timer)
        val focus = FocusStore.get(app)
        val session = focus.sessions().single { it.id == receipts(thread)[timer.id] }
        assertEquals("running", session.status)
        focus.command("finish", UUID.randomUUID().toString(), session.id, session.revision)
        val next = action.copy(id = UUID.randomUUID().toString())
        append(role, thread, "", spec, turn.copy(actions = listOf(next)))
        save(spec.copy(permissions = emptySet()), role)
        assertTrue(runCatching { BotActions.execute(app, this, bot, thread, "", next) }.isFailure)
        assertTrue(receipts(thread)[next.id] == null)
    }
}
