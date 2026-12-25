package io.github.nanomuse.bots

import android.database.sqlite.SQLiteDatabase
import java.util.UUID
import kotlinx.serialization.Serializable

/** 来源仅标注会话，不重复保存问题或原回答。 */
@Serializable
internal data class BotNote(val id: String = UUID.randomUUID().toString(), val body: String = "",
    val project: String = "", val source: String = "", val enabled: Boolean = true,
    val pinned: Boolean = false, val expiry: Long = 0L, val revision: Int = 0) {
    /** 到期即停止参与请求，原条目保留给用户复核。 */
    fun active(now: Long) = enabled && (expiry == 0L || expiry > now)
}

/** 将旧库单段记忆无损转换为一条独立记录。 */
internal object BotNotes {
    /** 升级由SQLiteOpenHelper外层事务保护。 */
    fun migrate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY, bot TEXT NOT NULL, project TEXT NOT NULL, rev INTEGER NOT NULL, value TEXT NOT NULL)")
        db.execSQL("CREATE INDEX notes_by_role ON notes(bot,project)")
        db.execSQL("CREATE TABLE vectors(part INTEGER PRIMARY KEY, space TEXT NOT NULL, value BLOB NOT NULL)")
        db.execSQL("CREATE TABLE receipts(id TEXT PRIMARY KEY, thread TEXT NOT NULL, result TEXT NOT NULL)")
        db.rawQuery("SELECT id,memory FROM bots WHERE length(memory)>0", null).use { rows ->
            while (rows.moveToNext()) {
                val note = BotNote(body = rows.getString(1), revision = 1)
                db.execSQL("INSERT INTO notes VALUES(?,?,?,1,?)", arrayOf<Any>(note.id, rows.getString(0), "",
                    kotlinx.serialization.json.Json.encodeToString(BotNote.serializer(), note)))
            }
        }
        db.execSQL("UPDATE bots SET memory='' WHERE length(memory)>0")
    }

    /** 置顶优先；预算不足时跳过整条，不截断用户的限制条件。 */
    fun context(notes: List<BotNote>, project: String, now: Long): String = buildString {
        for (note in notes.sortedByDescending { it.pinned }) {
            if (!note.active(now) || note.project.isNotEmpty() && note.project != project) continue
            if (length + note.body.length + (if (isEmpty()) 0 else 1) > 4000) continue
            if (isNotEmpty()) append('\n')
            append(note.body)
        }
    }
}
