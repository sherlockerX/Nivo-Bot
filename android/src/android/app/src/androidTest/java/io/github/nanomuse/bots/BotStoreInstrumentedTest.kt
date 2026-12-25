package io.github.nanomuse.bots

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.MinisApp
import com.openminis.app.data.model.*
import com.openminis.app.scheduled.*
import io.github.nanomuse.routines.ScheduledResult
import io.github.nanomuse.routines.ScheduledLoopbackProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.github.nanomuse.library.LibraryIndex
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 所有写入都限定在隔离应用的随机临时数据库。 */
@RunWith(AndroidJUnit4::class)
class BotStoreInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<MinisApp>()

    /** 文件消失、来源不明和二进制内容都不能冒充已授权材料。 */
    @Test fun should_importOnlyReadableFiles_when_selectingLibrary() = isolated {
        val root = File(app.filesDir, "minis-global/shared").apply { mkdirs() }
        val file = File.createTempFile("bots-example-", ".md", root)
        try {
            file.writeText("# 组会材料\nA12的测量结果")
            val entry = runBlocking { LibraryIndex.scan(app, app.chatRepository) }.single { it.item.file == file }
            val material = BotImport.fromLibrary(app, entry)
            assertEquals(file.name, material.first)
            assertTrue(material.second.single().contains("A12"))
            assertTrue(runCatching { BotImport.fromLibrary(app, entry.copy(sessionId = "missing")) }.isFailure)
            file.writeBytes(byteArrayOf(0, 1, 2))
            assertTrue(runCatching { BotImport.fromLibrary(app, entry) }.isFailure)
            file.delete()
            assertTrue(runCatching { BotImport.fromLibrary(app, entry) }.isFailure)
        } finally { file.delete() }
    }

    /** 通过真正的流式提供商适配器校验请求，只向本机夹具发送合成材料。 */
    @Test fun should_excludeWithdrawnSources_when_sendingToLoopback() = isolated {
        val providers = app.providerRepository
        val id = "bots-test-" + UUID.randomUUID()
        runBlocking { withTimeout(30_000) { providers.awaitConfigLoaded() } }
        ScheduledLoopbackProvider(captureSyntheticMessages = true).use { server ->
            try {
                providers.addInstance(ProviderInstance(id, "本机", ProviderType.openAI,
                    ProviderCredential.apiKey, customBaseURL = server.baseUrl("bot"), appendV1Suffix = false))
                providers.addEntry(ModelEntry(id, LLMModel("fixture-bot", "模型", "本地夹具",
                    contextWindow = 8192, maxOutputTokens = 256)))
                val entry = providers.config.value.modelEntries.single { it.providerInstanceId == id }
                val doc = importDoc("测试", listOf("退火温度：SOURCE_ONLY"))
                val spec = BotSpec("审稿人", "仅据原文", entry.id, setOf(doc))
                val engine = BotEngine(app, providers, null, this)
                val turn = runBlocking { engine.generate(spec, "退火温度？FIRST_ONLY") }
                assertEquals("fixture-ok", turn.answer)
                assertEquals(doc, turn.sources.single().id)
                assertTrue(server.take().messages.contains("SOURCE_ONLY"))
                deleteDoc(doc)
                runBlocking { engine.generate(spec, "继续", listOf(turn)) }
                val after = server.take().messages
                assertFalse(after.contains("SOURCE_ONLY"))
                assertFalse(after.contains("FIRST_ONLY"))
                checkSchedule(spec.copy(docs = emptySet()), server)
            } finally { providers.removeInstance(id) }
        }
    }

    private fun checkSchedule(spec: BotSpec, server: ScheduledLoopbackProvider) {
        val tasks = ScheduledTaskStore(app)
        BotStore(app).use { store ->
            val bot = store.save(spec, null)
            val role = store.versions(bot).first()
            val task = ScheduledTask(label = "Bot fixture", timeOfDayHour = 8, timeOfDayMinute = 0,
                repeatMode = ScheduledRepeatMode.DAILY, prompt = "SYNTHETIC_ONLY", origin = "user_ui",
                botBinding = BotSchedule.binding(role))
            try {
                tasks.upsert(task)
                val restored = checkNotNull(tasks.get(task.id))
                assertEquals(task.botBinding, restored.botBinding)
                assertFalse(BotSchedule.valid(app, task.copy(scriptId = "test.py")))
                val session = runBlocking { ScheduledAgentRunner.run(app, restored, dryNotify = true) }
                assertTrue(ScheduledResult.isSessionless(checkNotNull(session)))
                assertTrue(server.take().messages.contains("SYNTHETIC_ONLY"))
                val thread = store.library().threads.single { it.bot == role.id }
                val turn = store.history(thread.id).single()
                assertEquals(task.id, turn.schedule)
                assertEquals("fixture-ok", turn.answer)
                val settled = checkNotNull(tasks.get(task.id))
                assertNull(settled.lastResultSessionId)
                assertFalse(settled.lastResultPreview.orEmpty().contains("fixture-ok"))
                store.save(spec.copy(instructions = "已修改"), role)
                assertFalse(BotSchedule.valid(app, restored))
                assertNull(runBlocking { ScheduledAgentRunner.run(app, restored, dryNotify = true) })
                assertEquals(1, store.library().threads.count { it.bot == role.id })
            } finally {
                tasks.delete(task.id)
                store.deleteBot(bot)
            }
        }
    }

    private fun isolated(test: BotStore.() -> Unit) {
        check(app.packageName.endsWith(".uitest"))
        val store = BotStore(app, "-test-" + UUID.randomUUID())
        try { store.test() } finally { store.close(); app.deleteDatabase(store.databaseName) }
    }

    /** 两份结论相反的文档只能返回获准的一份。 */
    @Test fun should_filterSources_when_searchingChinese() = isolated {
        val first = importDoc("材料甲", listOf("实验方案一", "退火条件A12，SnF₂样品提升"))
        val second = importDoc("材料乙", listOf("退火条件A12，SnF₂样品下降"))
        val result = retrieve(setOf(first), "退火条件a12 对SnF2影响？").single()
        assertEquals(2, result.position)
        assertTrue(result.body.endsWith("提升"))
        assertEquals(2, preview(BotDoc(first, "材料甲")).size)
        deleteDoc(first)
        assertTrue(retrieve(setOf(first), "退火").isEmpty())
        assertEquals(second, retrieve(setOf(second), "退火").single().id)
    }

    /** 旧会话不能因重新授权而扩权，角色和项目删除后不能继续执行。 */
    @Test fun should_isolateMemoryAndRevoke_when_editingRole() = isolated {
        val spec = BotSpec("审稿人", "只看原文", permissions = setOf("profile"))
        val first = save(spec, null)
        val second = save(BotSpec("编辑", "核对标题"), null)
        val role = versions(first).first()
        saveNote(first, BotNote(body = "只给审稿人"))
        assertEquals("", memory(second))
        saveProject("a", BotProject("项目", "原文", emptySet(), setOf(first)))
        assertTrue(runCatching { resolve(second, "", "a") }.isFailure)
        val turn = BotTurn("问题", "回答", emptyList(), "test")
        val thread = append(role, "", "a", spec, turn)
        assertEquals(listOf(turn), history(thread))
        assertTrue(runCatching { resolve(second, thread, "") }.isFailure)
        val changed = spec.copy(instructions = "修改", permissions = emptySet())
        save(changed, role)
        assertTrue(runCatching { save(spec, role) }.isFailure)
        assertTrue(runCatching { append(role, thread, "a", spec, turn) }.isFailure)
        save(spec, versions(first).first())
        assertEquals(spec.copy(permissions = emptySet()), resolve(first, thread, "a"))
        assertEquals(1, library().threads.single().revision)
        mark(first, pinned = true, archived = false)
        assertEquals(first, pinned().single().id)
        deleteProject("a")
        assertTrue(runCatching { resolve(first, thread, "a") }.isFailure)
        assertTrue(runCatching { resolve(first, thread, "") }.isFailure)
        mark(first, pinned = false, archived = true)
        assertTrue(pinned().isEmpty())
        assertTrue(runCatching { resolve(first, "", "") }.isFailure)
        deleteBot(first)
        assertTrue(history(thread).isEmpty())
        assertEquals(second, library().bots.single().id)
    }
}
