package io.github.nanomuse.bots

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.nanomuse.account.AccountData
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 每位本地用户独立的角色库，避免将私有角色线程误作主聊天或定时任务的默认目标。 */
internal class BotStore(context: Context, suffix: String = "") : SQLiteOpenHelper(
    context.applicationContext, "bots-" + UUID.nameUUIDFromBytes(AccountData.key(context).toByteArray()) + suffix + ".db", null, 3,
) {
    private val operation = AccountData.captureOperation()
    private val json = Json { ignoreUnknownKeys = true }

    /** 初始结构与现有聊天数据库分开升级。 */
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE bots(id TEXT PRIMARY KEY, rev INTEGER, pinned INTEGER DEFAULT 0, archived INTEGER DEFAULT 0, memory TEXT DEFAULT '')")
        db.execSQL("CREATE TABLE versions(bot TEXT, rev INTEGER, spec TEXT NOT NULL, PRIMARY KEY(bot,rev))")
        db.execSQL("CREATE TABLE threads(id TEXT PRIMARY KEY, bot TEXT, rev INTEGER, title TEXT, project TEXT, effective TEXT, stamp INTEGER)")
        db.execSQL("CREATE TABLE turns(id INTEGER PRIMARY KEY, thread TEXT, value TEXT)")
        db.execSQL("CREATE INDEX by_thread ON turns(thread,id)")
        db.execSQL("CREATE TABLE projects(id TEXT PRIMARY KEY, name TEXT, value TEXT)")
        db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY, name TEXT)")
        db.execSQL("CREATE TABLE parts(id INTEGER PRIMARY KEY, doc TEXT, pos INTEGER, body TEXT)")
        db.execSQL("CREATE INDEX by_doc ON parts(doc,id)")
        db.execSQL("CREATE VIRTUAL TABLE lookup USING fts4(terms)")
        BotNotes.migrate(db)
        db.execSQL(CREATE_CHAT_CREATIONS)
    }

    /** 新表只保存主聊创建回执，不改已有角色或历史。 */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..2 && newVersion == 3)
        if (oldVersion == 1) BotNotes.migrate(db)
        db.execSQL(CREATE_CHAT_CREATIONS)
    }

    private fun <T> read(block: SQLiteDatabase.() -> T): T = operation.files { readableDatabase.block() }
    private fun <T> write(beforeCommit: () -> Unit = {}, block: SQLiteDatabase.() -> T): T = operation.files {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.block().also {
                beforeCommit()
                operation.requireCurrent()
                db.setTransactionSuccessful()
            }
        } finally { db.endTransaction() }
    }

    private fun <T> SQLiteDatabase.rows(sql: String, vararg params: String, map: Cursor.() -> T) =
        rawQuery(sql, params).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.map()) } }

    private fun Cursor.version() = BotVersion(getString(0), getInt(1), json.decodeFromString(getString(2)),
        getInt(3) != 0, getInt(4) != 0)

    private fun SQLiteDatabase.current(id: String) = rows("$LATEST WHERE b.id=?", id) { version() }.single()

    /** 只在侧栏可见时取前三个置顶角色，不查询会话和资料。 */
    fun pinned() = read {
        rows("SELECT b.id,v.spec FROM bots b JOIN versions v ON v.bot=b.id AND v.rev=b.rev " +
            "WHERE b.pinned=1 AND b.archived=0 ORDER BY b.rowid DESC LIMIT 3") {
            BotDoc(getString(0), json.decodeFromString<BotSpec>(getString(1)).name)
        }
    }

    /** 在同一读取范围内生成摘要，不读取消息与资料正文。 */
    fun library() = read {
        BotLibrary(rows("$LATEST ORDER BY b.archived,b.pinned DESC,b.rowid DESC") { version() },
            rows("SELECT id,bot,rev,title,project FROM threads ORDER BY stamp DESC") {
                BotThread(getString(0), getString(1), getInt(2), getString(3), getString(4))
            }, rows("SELECT id,name FROM docs ORDER BY rowid DESC") { BotDoc(getString(0), getString(1)) },
            rows("SELECT id,name,value FROM projects ORDER BY rowid DESC") {
                BotDoc(getString(0), getString(1), json.decodeFromString<BotProject>(getString(2)).roles)
            })
    }

    /** 预览已导入的文字，保留各段位置。 */
    fun preview(doc: BotDoc) = read {
        rows("SELECT pos,body FROM parts WHERE doc=? ORDER BY id", doc.id) {
            BotSource(doc.id, doc.name, getInt(0), getString(1))
        }
    }

    /** 每次更新仅追加一版，已有线程的授权只能缩小。 */
    fun save(spec: BotSpec, previous: BotVersion?): String = write {
        saveVersion(spec, previous)
    }

    fun chatCreation(session: String, message: String, name: String) = read {
        existingCreation(session, message, name)
    }

    // Deletion leaves only opaque ids. Replaying a turn cannot recreate a deleted bot.
    private fun SQLiteDatabase.existingCreation(session: String, message: String, name: String): BotCreation? {
        require(session.isNotBlank() && message.isNotBlank())
        val id = rows("SELECT bot FROM chat_creations WHERE session=? AND message=?", session, message) {
            getString(0)
        }.singleOrNull()
        if (id != null) {
            val saved = rows("$LATEST WHERE b.id=?", id) { version() }.singleOrNull()
            return BotCreation(if (saved == null) "deleted" else "already_saved", saved)
        }
        if (name.isBlank()) return null
        val match = rows("$LATEST ORDER BY b.archived,b.rowid DESC") { version() }
            .firstOrNull { it.spec.name.trim().equals(name.trim(), ignoreCase = true) } ?: return null
        return BotCreation("name_taken", match)
    }

    fun createFromChat(session: String, message: String, spec: BotSpec, beforeCommit: () -> Unit): BotCreation =
        write(beforeCommit) {
            require(spec.valid() && spec == spec.portable())
            existingCreation(session, message, spec.name)?.let { return@write it }
            val id = saveVersion(spec, null)
            execSQL("INSERT INTO chat_creations(session,message,bot) VALUES(?,?,?)", arrayOf<Any>(session, message, id))
            BotCreation("created", current(id))
        }

    private fun SQLiteDatabase.saveVersion(spec: BotSpec, previous: BotVersion?): String {
        require(spec.valid())
        val id = previous?.id ?: UUID.randomUUID().toString()
        val revision = (previous?.revision ?: 0) + 1
        if (previous == null) execSQL("INSERT INTO bots(id,rev) VALUES(?,1)", arrayOf<Any>(id))
        else {
            check(current(id).revision == previous.revision)
            execSQL("UPDATE bots SET rev=? WHERE id=?", arrayOf<Any>(revision, id))
            rows("SELECT id,effective FROM threads WHERE bot=?", id) {
                getString(0) to json.decodeFromString<BotSpec>(getString(1))
            }.forEach { (thread, old) ->
                execSQL("UPDATE threads SET effective=? WHERE id=?", arrayOf<Any>(json.encodeToString(old.restrict(spec)), thread))
            }
        }
        execSQL("INSERT INTO versions VALUES(?,?,?)", arrayOf<Any>(id, revision, json.encodeToString(spec)))
        return id
    }

    /** 版本历史只做预览；恢复时需重新确认权限。 */
    fun versions(id: String) = read {
        rows("SELECT bot,rev,spec,0,0 FROM versions WHERE bot=? ORDER BY rev DESC", id) { version() }
    }

    /** 收藏和归档不改变角色的指令版本。 */
    fun mark(id: String, pinned: Boolean, archived: Boolean) = write {
        execSQL("UPDATE bots SET pinned=?,archived=? WHERE id=?", arrayOf<Any>(if (pinned) 1 else 0, if (archived) 1 else 0, id))
    }

    /** 永久清除角色的私有记忆与聊天，保留独立资料。 */
    fun deleteBot(id: String) = write {
        delete("notes", "bot=?", arrayOf(id))
        delete("receipts", "thread IN (SELECT id FROM threads WHERE bot=?)", arrayOf(id))
        execSQL("DELETE FROM turns WHERE thread IN (SELECT id FROM threads WHERE bot=?)", arrayOf<Any>(id))
        execSQL("DELETE FROM threads WHERE bot=?", arrayOf<Any>(id))
        execSQL("DELETE FROM versions WHERE bot=?", arrayOf<Any>(id))
        execSQL("DELETE FROM bots WHERE id=?", arrayOf<Any>(id))
    }

    /** 读取角色的全部条目；停用和过期内容只在管理界面显示。 */
    fun notes(id: String) = read {
        rows("SELECT value FROM notes WHERE bot=? ORDER BY rowid DESC", id) { json.decodeFromString<BotNote>(getString(0)) }
    }

    /** 保存时复核归属、修订及项目成员；不能覆盖来自其他窗口的修改。 */
    fun saveNote(id: String, note: BotNote) = write {
        current(id)
        require(note.body.isNotBlank() && note.body.length <= 4000)
        if (note.project.isNotEmpty()) check(project(note.project)?.roles?.contains(id) == true)
        val saved = json.encodeToString(note.copy(revision = note.revision + 1))
        if (note.revision == 0) {
            execSQL("INSERT INTO notes VALUES(?,?,?,1,?)", arrayOf<Any>(note.id, id, note.project, saved))
        } else {
            execSQL("UPDATE notes SET value=?, project=?, rev=rev+1 WHERE bot=? AND id=? AND rev=?",
                arrayOf<Any>(saved, note.project, id, note.id, note.revision))
            check(rows("SELECT changes()") { getInt(0) }.single() == 1)
        }
    }

    /** 删除指定版本的单条记忆。 */
    fun forget(id: String, note: BotNote) = write {
        check(delete("notes", "bot=? AND id=? AND rev=?", arrayOf(id, note.id, note.revision.toString())) == 1)
    }

    /** 只取当前项目获准使用的有效记忆。 */
    fun memory(id: String, project: String = "") = BotNotes.context(notes(id), project, System.currentTimeMillis())

    /** 项目有独立角色名单，缺少授权不能读取或追加。 */
    fun project(id: String) = read {
        rows("SELECT value FROM projects WHERE id=?", id) { json.decodeFromString<BotProject>(getString(0)) }.singleOrNull()
    }

    /** 共享项目仅共享说明和资料，不共享对话。 */
    fun saveProject(id: String, project: BotProject) = write {
        require(project.name.isNotBlank() && project.roles.isNotEmpty())
        execSQL("INSERT OR REPLACE INTO projects VALUES(?,?,?)", arrayOf<Any>(id, project.name, json.encodeToString(project.cleaned())))
    }

    /** 删除项目只移除授权，不会顺带删除原文或聊天。 */
    fun deleteProject(id: String) = write {
        delete("projects", "id=?", arrayOf(id))
        delete("notes", "project=?", arrayOf(id))
    }

    /** 发送与保存前均核对身份。被删除的项目不能回退为普通聊天。 */
    fun resolve(bot: String, thread: String, projectId: String): BotSpec = read {
        val active = current(bot)
        check(!active.archived)
        if (projectId.isNotBlank()) check(project(projectId)?.roles?.contains(bot) == true)
        if (thread.isBlank()) active.spec else rows(
            "SELECT effective FROM threads WHERE id=? AND bot=? AND project=?", thread, bot, projectId,
        ) { json.decodeFromString<BotSpec>(getString(0)) }.single().restrict(active.spec)
    }

    /** 一次事务写入首轮与绑定，失败或取消不会创建空会话。 */
    fun append(bot: BotVersion, thread: String, project: String, spec: BotSpec, turn: BotTurn): String = write {
        check(resolve(bot.id, thread, project) == spec)
        val id = thread.ifBlank { UUID.randomUUID().toString() }
        if (thread.isBlank()) {
            check(current(bot.id).revision == bot.revision)
            execSQL("INSERT INTO threads VALUES(?,?,?,?,?,?,0)", arrayOf<Any>(id, bot.id, bot.revision,
                turn.question.take(64), project, json.encodeToString(spec)))
        }
        execSQL("INSERT INTO turns(thread,value) VALUES(?,?)", arrayOf<Any>(id, json.encodeToString(turn)))
        execSQL("UPDATE threads SET stamp=? WHERE id=?", arrayOf<Any>(System.currentTimeMillis(), id))
        id
    }

    /** 按页取最近的问答，旧页不必参与模型上下文。 */
    fun history(thread: String, limit: Int = 40, offset: Int = 0) = read {
        rows("SELECT value FROM turns WHERE thread=? ORDER BY id DESC LIMIT ? OFFSET ?", thread, limit.toString(), offset.toString()) {
            json.decodeFromString<BotTurn>(getString(0))
        }.reversed()
    }

    /** 同一事务核对授权并占用操作号；不同窗口的允许与拒绝只有第一个生效。 */
    fun decide(bot: String, thread: String, project: String, action: BotProposal, approve: Boolean) = write {
        check(thread.isNotBlank() && action.valid() && System.currentTimeMillis() - action.created in 0L..900_000L)
        check(action.kind in resolve(bot, thread, project).permissions)
        val last = history(thread, 1).single()
        check(last.schedule.isBlank() && action in last.actions && action.id !in receipts(thread))
        // 跨库写入若被中断，保留待核对状态，既不自动重试也不报告成功。
        val decision = if (approve) BotActions.UNVERIFIED else BotActions.DECLINED
        execSQL("INSERT INTO receipts VALUES(?,?,?)", arrayOf<Any>(action.id, thread, decision))
    }

    /** 只有已确认、尚无结果的提议能登记业务回执。 */
    fun recordResult(thread: String, id: String, result: String) = write {
        require(result.isNotBlank())
        execSQL("UPDATE receipts SET result=? WHERE id=? AND thread=? AND result=?",
            arrayOf<Any>(result, id, thread, BotActions.UNVERIFIED))
        check(rows("SELECT changes()") { getInt(0) }.single() == 1)
    }

    /** 删除聊天时一并清除操作回执。 */
    fun receipts(thread: String) = read {
        rows("SELECT id,result FROM receipts WHERE thread=?", thread) { getString(0) to getString(1) }.toMap()
    }

    /** 清除选定会话。 */
    fun deleteThread(id: String) = write {
        delete("receipts", "thread=?", arrayOf(id))
        execSQL("DELETE FROM turns WHERE thread=?", arrayOf<Any>(id))
        execSQL("DELETE FROM threads WHERE id=?", arrayOf<Any>(id))
    }

    /** 预先分词，避免索引计算占用全局账号文件锁。 */
    fun importDoc(name: String, pages: List<String>): String {
        require(name.isNotBlank() && pages.sumOf { it.length } <= 500_000)
        val pieces = pages.flatMapIndexed { index, page ->
            page.chunked(1000).filter { it.isNotBlank() }.map { body ->
                Triple(index + 1, body, BotSearch.tokens(body).joinToString(" "))
            }
        }
        require(pieces.isNotEmpty())
        return write {
            val id = UUID.randomUUID().toString()
            execSQL("INSERT INTO docs VALUES(?,?)", arrayOf<Any>(id, name))
            pieces.forEach { (position, body, terms) ->
                execSQL("INSERT INTO parts(doc,pos,body) VALUES(?,?,?)", arrayOf<Any>(id, position, body))
                execSQL("INSERT INTO lookup(rowid,terms) VALUES(last_insert_rowid(),?)", arrayOf<Any>(terms))
            }
            id
        }
    }

    /** 删除原文与索引；已完成回答中的引用快照属于该聊天。 */
    fun deleteDoc(id: String) = write {
        delete("vectors", "part IN (SELECT id FROM parts WHERE doc=?)", arrayOf(id))
        execSQL("DELETE FROM lookup WHERE rowid IN (SELECT id FROM parts WHERE doc=?)", arrayOf<Any>(id))
        execSQL("DELETE FROM parts WHERE doc=?", arrayOf<Any>(id))
        execSQL("DELETE FROM docs WHERE id=?", arrayOf<Any>(id))
    }

    /** 已移除的资料即使仍被旧版本引用，也不得继续用于模型上下文。 */
    fun available(allowed: Set<String>): Set<String> = if (allowed.isEmpty()) emptySet() else read {
        rows("SELECT id FROM docs") { getString(0) }.intersect(allowed)
    }

    /** 只检索获准的文档；命中多个不同词的段落靠前。 */
    fun retrieve(allowed: Set<String>, query: String): List<BotSource> {
        val terms = BotSearch.tokens(query).take(32)
        if (allowed.isEmpty() || terms.isEmpty()) return emptyList()
        val placeholders = allowed.joinToString(",") { "?" }
        val sql = """SELECT d.id,d.name,p.pos,p.body,lookup.terms FROM lookup JOIN parts p ON p.id=lookup.rowid
            JOIN docs d ON d.id=p.doc WHERE d.id IN ($placeholders) AND lookup MATCH ?"""
        return read {
            val matches = terms.joinToString(" OR ") { "\"$it\"" }
            val result = mutableListOf<Pair<Int, BotSource>>()
            rawQuery(sql, (allowed.toList() + matches).toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val words = cursor.getString(4).split(' ').toSet()
                    val score = terms.sumOf { if (it in words) it.length.coerceAtMost(8) else 0 }
                    if (score == 0 || result.size >= 5 && score <= result.last().first) continue
                    result += score to BotSource(cursor.getString(0), cursor.getString(1), cursor.getInt(2), cursor.getString(3))
                    result.sortByDescending { it.first }
                    if (result.size > 5) result.removeAt(5)
                }
            }
            result.map { it.second }
        }
    }

    /** 一份文档一次只维持一个模型空间，重建时原子替换。 */
    fun vectorParts(id: String) = read {
        rows("SELECT p.id,d.name,p.pos,p.body FROM parts p JOIN docs d ON d.id=p.doc WHERE d.id=? ORDER BY p.id", id) {
            BotPart(getLong(0), BotSource(id, getString(1), getInt(2), getString(3)))
        }
    }

    /** 只接收完整结果，不在等待提供商期间占用数据库。 */
    fun replaceIndex(id: String, space: VectorSpace, parts: List<BotPart>, vectors: List<FloatArray>) = write {
        require(parts.isNotEmpty() && vectors.size == parts.size && vectors.all { it.size == vectors.first().size })
        check(vectorParts(id) == parts)
        val label = json.encodeToString(space)
        parts.forEachIndexed { index, part ->
            execSQL("INSERT OR REPLACE INTO vectors VALUES(?,?,?)", arrayOf<Any>(part.key, label, BotVectors.pack(vectors[index])))
        }
    }

    /** 删除语义索引不删除文档。 */
    fun clearIndex(id: String) = write {
        delete("vectors", "part IN (SELECT id FROM parts WHERE doc=?)", arrayOf(id))
    }

    /** 只读取模型引用，不加载向量内容。 */
    fun spaces() = read {
        rows("SELECT DISTINCT p.doc,v.space FROM vectors v JOIN parts p ON p.id=v.part") {
            getString(0) to json.decodeFromString<VectorSpace>(getString(1))
        }.toMap()
    }

    /** 先限定获准文件，再逐段比较向量，只保留前五段。 */
    fun nearest(space: VectorSpace, allowed: Set<String>, query: FloatArray): List<BotSource> {
        operation.requireCurrent()
        val best = mutableListOf<Pair<Float, BotSource>>()
        val sql = "SELECT p.doc,d.name,p.pos,p.body,v.value FROM vectors v JOIN parts p ON p.id=v.part " +
            "JOIN docs d ON d.id=p.doc WHERE v.space=? AND p.doc IN ("
        for (group in allowed.chunked(400)) {
            val statement = sql + group.joinToString(",") { "?" } + ")"
            readableDatabase.rawQuery(statement, (listOf(json.encodeToString(space)) + group).toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val score = BotVectors.cosine(query, BotVectors.unpack(cursor.getBlob(4)))
                    if (score < 0.25f || best.size >= 5 && score <= best.last().first) continue
                    best.add(score to BotSource(cursor.getString(0), cursor.getString(1), cursor.getInt(2), cursor.getString(3)))
                    best.sortByDescending { it.first }
                    if (best.size > 5) best.removeAt(5)
                }
            }
        }
        operation.requireCurrent()
        return best.map { it.second }
    }

    private companion object {
        const val CREATE_CHAT_CREATIONS = "CREATE TABLE chat_creations(session TEXT NOT NULL, message TEXT NOT NULL, " +
            "bot TEXT NOT NULL, PRIMARY KEY(session,message))"
        const val LATEST = "SELECT b.id,b.rev,v.spec,b.pinned,b.archived FROM bots b JOIN versions v ON b.id=v.bot AND b.rev=v.rev"
    }
}
