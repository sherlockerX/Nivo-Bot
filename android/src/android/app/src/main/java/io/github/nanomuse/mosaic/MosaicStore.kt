package io.github.nanomuse.mosaic

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import io.github.nanomuse.todo.TodoSelection
import io.github.nanomuse.todo.TodoStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** One ordered photo in an editor snapshot; staged files are private copies in draftsDir. */
data class MosaicEditPhoto(val mediaId: String?, val file: File?, val tagIds: Set<String> = emptySet()) {
    val stagedPath: String? get() = if (mediaId == null) file?.absolutePath else null
}

/** Why a save did not happen; the editor keeps everything and says which one. */
class MosaicSaveException(val reason: Reason, cause: Throwable? = null, val photoIndex: Int? = null) : Exception(reason.name, cause) {
    enum class Reason { EMPTY, FUTURE, PHOTO_MISSING, STORAGE, DATABASE, TASK_CONFLICT }
}

/**
 * The one way in and out of Mosaic's records. A save is: copy the draft's photo into the archive,
 * then one transaction for the media row, the entry, the habit's done mark and the day's mood, and
 * only then is the draft gone. A failure on the way leaves the draft as it was.
 */
class MosaicStore internal constructor(context: Context, private val db: MosaicDatabase = MosaicDatabase.get(context)) {
    private val dao = db.dao()
    private val mediaDir = File(context.filesDir, "mosaic/media")

    /** Imported photos waiting in drafts; private to the app like the archive. */
    val draftsDir = File(context.filesDir, "mosaic/drafts")

    fun mediaFile(path: String): File = File(mediaDir, path)

    /** 提供日期选择器的轻量记录计数，不读取图片和正文。 */
    fun recordCounts(range: MosaicRange): Flow<List<MosaicRecordCount>> = dao.observeRecordCounts(range.startDay, range.endDay)

    fun period(range: MosaicRange): Flow<MosaicPeriod> = combine(
        dao.observeEntries(range.startDay, range.endDay),
        dao.observeHabitDays(range.startDay, range.endDay),
        dao.observeDays(range.startDay, range.endDay),
        dao.observeHabits(),
        dao.observeSchedules(),
    ) { entries, habitDays, days, habits, schedules ->
        MosaicPeriod(range, entries, habitDays, days, habits, schedules)
    }

    fun drafts(day: Long): Flow<List<MosaicDraft>> = dao.observeDrafts(day)

    suspend fun entryRow(id: String): MosaicEntryRow? = dao.entryRow(id)

    fun photoTags(): Flow<List<MosaicPhotoTag>> = dao.observePhotoTags()

    suspend fun createPhotoTag(name: String): MosaicPhotoTag = db.withTransaction {
        val clean = name.trim()
        require(clean.isNotEmpty() && dao.photoTags().none { it.name == clean })
        MosaicPhotoTag(UUID.randomUUID().toString(), clean, System.currentTimeMillis(), dao.maxPhotoTagOrder() + 1)
            .also { dao.upsertPhotoTag(it) }
    }

    suspend fun renamePhotoTag(id: String, name: String): MosaicPhotoTag = db.withTransaction {
        val clean = name.trim()
        require(clean.isNotEmpty() && dao.photoTags().none { it.id != id && it.name == clean })
        requireNotNull(dao.photoTag(id)).copy(name = clean).also { dao.upsertPhotoTag(it) }
    }

    fun galleryPhotos(tagId: String?, untagged: Boolean): Flow<List<MosaicGalleryPhoto>> =
        dao.observeGalleryPhotos(tagId, untagged)

    suspend fun photosForEdit(draft: MosaicDraft?, entryId: String?): List<MosaicEditPhoto> {
        val rows = when {
            draft != null -> dao.draftPhotos(draft.id)
            entryId != null -> dao.entryPhotos(entryId)
            else -> emptyList()
        }
        return rows.groupBy { it.position }.values.map { group ->
            val photo = group.first()
            val file = photo.stagedPath?.let(::File) ?: photo.path?.let(::mediaFile)
            MosaicEditPhoto(photo.mediaId, file, group.mapNotNull { it.tagId }.toSet())
        }
    }

    // 单图调用方提供的暂存路径表示换图，优先于旧封面。已持久化的草稿以完整快照为准。
    private fun MosaicDraft.singlePhoto(): List<MosaicEditPhoto> = when {
        stagedPath != null -> listOf(MosaicEditPhoto(null, File(stagedPath)))
        mediaId != null -> listOf(MosaicEditPhoto(mediaId, null))
        else -> emptyList()
    }

    suspend fun habit(id: String): MosaicHabit? = dao.habit(id)

    suspend fun dayInfo(day: Long): MosaicDayInfo? = dao.dayInfo(day)

    suspend fun habitDone(habitId: String, day: Long): Boolean = dao.habitDay(habitId, day)?.state == HabitState.DONE

    // ── Drafts ───────────────────────────────────────────────────────

    suspend fun draft(id: String): MosaicDraft? = dao.draft(id)

    suspend fun putDraft(draft: MosaicDraft, photos: List<MosaicEditPhoto> = draft.singlePhoto()) {
        persistDraft(draft, photos, null, null) {}
    }

    /** 改期也提交防抖期间的选择，但不消费任务状态意图。 */
    suspend fun putDraftWithTasks(
        draft: MosaicDraft,
        selections: List<TodoSelection>,
        todoStore: TodoStore,
        focusIds: List<String> = emptyList(),
        focusStore: io.github.nanomuse.focus.FocusStore? = null,
        photos: List<MosaicEditPhoto> = draft.singlePhoto(),
        newDay: Long? = null,
    ): MosaicDraft {
        check(todoStore.database === db) { "Tasks and diary must use the same database" }
        return persistDraft(draft, photos, newDay, todoStore) { id ->
            todoStore.putDraftLinksInTransaction(id, selections)
            focusStore?.let {
                check(it.database === db && it.ownerKey == todoStore.ownerKey && it.ownerEpoch == todoStore.ownerEpoch)
                it.putDraftInTransaction(id, focusIds)
            }
        }
    }

    private suspend fun persistDraft(
        draft: MosaicDraft,
        photos: List<MosaicEditPhoto>,
        newDay: Long?,
        todoStore: TodoStore?,
        writeLinks: suspend (String) -> Unit,
    ): MosaicDraft {
        val write = suspend {
            val paths = dao.draftPaths(draft.id)
            val moved = if (newDay == null) draft else moveDraft(draft, newDay)
            dao.clearDraftTags(draft.id)
            dao.clearDraftPhotos(draft.id)
            writePhotoDraft(moved, photos)
            writeLinks(moved.id)
            moved to paths
        }
        val (saved, paths) = if (todoStore != null) todoStore.transaction(write) else db.withTransaction(write)
        if (paths.isNotEmpty()) withContext(Dispatchers.IO) {
            val kept = photos.mapNotNull { it.stagedPath }.toSet()
            paths.filterNot { it in kept }.forEach { File(it).delete() }
        }
        return saved
    }

    private suspend fun writePhotoDraft(draft: MosaicDraft, photos: List<MosaicEditPhoto>) {
        val first = photos.firstOrNull()
        dao.upsertDraft(draft.copy(mediaId = first?.mediaId, stagedPath = first?.stagedPath))
        if (photos.isNotEmpty()) dao.insertDraftPhotos(photos.mapIndexed { index, photo ->
            MosaicDraftPhoto(draft.id, index, photo.mediaId, photo.stagedPath)
        })
        val tags = photos.flatMapIndexed { index, photo ->
            photo.tagIds.map { tagId -> MosaicDraftPhotoTag(draft.id, index, tagId) }
        }
        if (tags.isNotEmpty()) dao.insertDraftTags(tags)
    }

    /** 调用方在事务提交后才能删除这些暂存文件。 */
    private suspend fun removeDraft(id: String): List<String> {
        val paths = dao.draftPaths(id)
        dao.clearDraftTags(id)
        dao.clearDraftPhotos(id)
        db.todoDao().discardDraftLinks(id)
        db.focusDao().discardDraft(id)
        dao.deleteDraft(id)
        return paths
    }

    suspend fun discardDraft(draft: MosaicDraft, photos: List<MosaicEditPhoto> = draft.singlePhoto()) = withContext(Dispatchers.IO) {
        val paths = db.withTransaction { removeDraft(draft.id) }
        (paths + photos.mapNotNull { it.stagedPath }).distinct().forEach { File(it).delete() }
    }

    // ── Records ──────────────────────────────────────────────────────

    /**
     * Saves [draft] as a record and returns it, or null when the draft only marked its habit done.
     * Saving the same draft twice returns the first save's entry instead of a second one.
     */
    suspend fun save(draft: MosaicDraft, today: LocalDate, photos: List<MosaicEditPhoto> = draft.singlePhoto()): MosaicEntry? =
        saveInternal(draft, today, photos = photos)

    /** 账号边界内保存日记和任务；复制照片在事务外，所有数据库状态在一个事务内。 */
    suspend fun saveWithTasks(
        draft: MosaicDraft,
        today: LocalDate,
        selections: List<TodoSelection>,
        todoStore: TodoStore,
        focusIds: List<String> = emptyList(),
        focusStore: io.github.nanomuse.focus.FocusStore? = null,
        photos: List<MosaicEditPhoto> = draft.singlePhoto(),
    ): MosaicEntry? {
        check(todoStore.database === db) { "Tasks and diary must use the same database" }
        return todoStore.withOwner {
            saveInternal(draft, today, selections.isNotEmpty() || focusIds.isNotEmpty(), photos) { entry ->
                if (entry != null) {
                    todoStore.saveEntryLinksInTransaction(entry.id, draft.id, draft.mutationId, selections)
                    focusStore?.let { check(it.database === db && it.ownerKey == todoStore.ownerKey && it.ownerEpoch == todoStore.ownerEpoch); it.saveEntryInTransaction(entry.id, draft.id, focusIds) }
                } else {
                    db.todoDao().clearDraftLinks(todoStore.ownerKey, draft.id)
                    db.focusDao().clearDraftLinks(todoStore.ownerKey, draft.id)
                }
            }
        }
    }

    private suspend fun saveInternal(
        draft: MosaicDraft,
        today: LocalDate,
        hasTaskSelection: Boolean = false,
        photos: List<MosaicEditPhoto>,
        saveTasks: suspend (MosaicEntry?) -> Unit = {},
    ): MosaicEntry? = withContext(Dispatchers.IO) {
        val text = draft.text.trim()
        val hasPhoto = photos.isNotEmpty()
        val marksHabit = draft.markDone && draft.habitId != null
        val existing = draft.entryId?.let { dao.entry(it) }
        if (draft.entryId != null && (existing == null || existing.deletedAt != null)) {
            throw MosaicSaveException(MosaicSaveException.Reason.DATABASE)
        }
        // A record kept on its own day stays editable after a trip west puts that day ahead of the clock.
        if (draft.day > today.toEpochDay() && existing?.day != draft.day) throw MosaicSaveException(MosaicSaveException.Reason.FUTURE)
        if (text.isEmpty() && !hasPhoto && !hasTaskSelection && draft.entryId == null) {
            if (!marksHabit) throw MosaicSaveException(MosaicSaveException.Reason.EMPTY)
            val now = System.currentTimeMillis()
            val paths = db.withTransaction {
                dao.upsertHabitDay(MosaicHabitDay(draft.habitId!!, draft.day, HabitState.DONE, now))
                writeMood(draft, now)
                saveTasks(null)
                removeDraft(draft.id)
            }
            paths.forEach { File(it).delete() }
            return@withContext null
        }
        if (text.isEmpty() && !hasPhoto && !hasTaskSelection) throw MosaicSaveException(MosaicSaveException.Reason.EMPTY)
        if (draft.entryId == null) {
            dao.entryByMutation(draft.mutationId)?.let { saved ->
                val paths = db.withTransaction {
                    // 同日的新草稿可能已复用原 ID，重放只清理同一次保存的草稿。
                    if (dao.draft(draft.id)?.mutationId == draft.mutationId) removeDraft(draft.id) else emptyList()
                }
                paths.forEach { File(it).delete() }
                return@withContext saved
            }
        }

        val now = System.currentTimeMillis()
        val habit = draft.habitId?.let { dao.habit(it) }
        val date = LocalDate.ofEpochDay(draft.day)
        val archivedFiles = mutableListOf<File>()
        val newMedia = mutableListOf<MosaicMediaAsset>()
        val mediaIds = try {
            photos.mapIndexed { index, photo ->
                if (photo.mediaId != null) return@mapIndexed photo.mediaId
                val source = photo.file
                if (source == null || !source.isFile || source.length() <= 0L) {
                    throw MosaicSaveException(MosaicSaveException.Reason.PHOTO_MISSING, photoIndex = index)
                }
                val id = UUID.randomUUID().toString()
                val relative = String.format(Locale.ROOT, "%04d/%02d/%s.jpg", date.year, date.monthValue, id)
                val target = File(mediaDir, relative)
                archivedFiles += target
                copyDurably(source, target)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(target.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    throw MosaicSaveException(MosaicSaveException.Reason.PHOTO_MISSING, photoIndex = index)
                }
                newMedia += MosaicMediaAsset(id, relative, "image/jpeg", bounds.outWidth, bounds.outHeight, target.length(), sha256(target), now)
                id
            }
        } catch (e: Exception) {
            archivedFiles.forEach { it.delete() }
            if (e is CancellationException || e is MosaicSaveException) throw e
            throw MosaicSaveException(MosaicSaveException.Reason.STORAGE, e)
        }

        val entry = MosaicEntry(
            id = existing?.id ?: UUID.randomUUID().toString(),
            day = draft.day,
            zoneId = existing?.zoneId ?: ZoneId.systemDefault().id,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            habitId = draft.habitId,
            habitTitle = habit?.title ?: existing?.habitTitle,
            text = text,
            mediaId = mediaIds.firstOrNull(),
            shape = draft.shape,
            focusX = draft.focusX,
            focusY = draft.focusY,
            zoom = draft.zoom,
            deletedAt = null,
            mutationId = existing?.mutationId ?: draft.mutationId,
            mood = when (draft.mood) {
                null -> existing?.mood
                MOOD_CLEARED -> null
                else -> draft.mood
            },
        )
        val paths = try {
            db.withTransaction {
                // 复制多张照片期间，原记录可能已被另一页面删除。
                if (existing != null) check(dao.entry(entry.id)?.let { it.deletedAt == null } == true)
                newMedia.forEach { dao.insertMedia(it) }
                dao.upsertEntry(entry)
                dao.clearEntryPhotoTags(entry.id)
                dao.clearEntryPhotos(entry.id)
                mediaIds.forEachIndexed { position, mediaId ->
                    dao.upsertEntryPhoto(MosaicEntryPhoto(entry.id, mediaId, position))
                    photos[position].tagIds.forEach { tagId ->
                        dao.upsertEntryPhotoTag(MosaicEntryPhotoTag(entry.id, position, tagId))
                    }
                }
                if (marksHabit) {
                    dao.upsertHabitDay(MosaicHabitDay(draft.habitId!!, draft.day, HabitState.DONE, now))
                } else if (existing != null && draft.habitId != null && dao.habitDay(draft.habitId, draft.day)?.state == HabitState.DONE) {
                    // Unticked while editing: the habit is no longer done that day.
                    dao.clearHabitDay(draft.habitId, draft.day)
                }
                writeMood(draft, now)
                // A record moved to another day stops being the old day's cover, and takes its habit's mark
                // along unless another record for that habit is still there.
                if (existing != null && existing.day != draft.day) {
                    val old = dao.dayInfo(existing.day)
                    if (old != null && old.coverEntryId == existing.id) dao.upsertDay(old.copy(coverEntryId = null, updatedAt = now))
                    val oldHabit = existing.habitId
                    if (oldHabit != null && dao.habitEntriesOn(oldHabit, existing.day, existing.id) == 0) {
                        dao.clearHabitDay(oldHabit, existing.day)
                    }
                }
                saveTasks(entry)
                removeDraft(draft.id)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            archivedFiles.forEach { it.delete() }
            if (e is io.github.nanomuse.todo.TodoConflictException) {
                throw MosaicSaveException(MosaicSaveException.Reason.TASK_CONFLICT, e)
            }
            throw MosaicSaveException(MosaicSaveException.Reason.DATABASE, e)
        }
        (paths + photos.mapNotNull { it.stagedPath }).distinct().forEach { File(it).delete() }
        entry
    }

    /**
     * The day's mood, written only when the person chose one in the editor ([MOOD_CLEARED] clears it):
     * the last mood given that day. Each record keeps its own in [MosaicEntry.mood].
     */
    private suspend fun writeMood(draft: MosaicDraft, now: Long) {
        val chosen = draft.mood ?: return
        val mood = chosen.takeIf { it != MOOD_CLEARED }
        val info = dao.dayInfo(draft.day)
        if (mood != info?.mood) dao.upsertDay((info ?: MosaicDayInfo(day = draft.day, updatedAt = now)).copy(mood = mood, updatedAt = now))
    }

    /**
     * A new record's draft follows its date: it takes the id of the new day's target, or one beside
     * it when that target already holds a draft of its own, so neither is overwritten.
     */
    suspend fun redate(draft: MosaicDraft, day: Long, photos: List<MosaicEditPhoto> = draft.singlePhoto()): MosaicDraft =
        persistDraft(draft, photos, day, null) {}

    private suspend fun moveDraft(draft: MosaicDraft, day: Long): MosaicDraft {
        val target = draftId(day, draft.habitId, null)
        val id = when {
            draft.entryId != null || io.github.nanomuse.focus.FocusReflectionDrafts.isReflectionDraft(draft.id) -> draft.id
            target == draft.id || dao.draft(target) == null -> target
            else -> "$target:${UUID.randomUUID()}"
        }
        if (draft.id != id) {
            db.todoDao().redateDraftLinks(draft.id, id)
            db.focusDao().redateDraft(draft.id, id)
            dao.deleteDraft(draft.id)
        }
        return draft.copy(id = id, day = day, updatedAt = System.currentTimeMillis())
    }

    /** Moves an entry to the bin; [restore] brings it back, and [sweep] empties the bin after a week. */
    suspend fun delete(entryId: String, photos: List<MosaicEditPhoto> = emptyList()) = withContext(Dispatchers.IO) {
        val paths = db.withTransaction {
            dao.softDelete(entryId, System.currentTimeMillis())
            removeDraft(draftId(0, null, entryId))
        }
        (paths + photos.mapNotNull { it.stagedPath }).distinct().forEach { File(it).delete() }
    }

    suspend fun restore(entryId: String) = dao.restore(entryId, System.currentTimeMillis())

    suspend fun setCover(day: Long, entryId: String?) = db.withTransaction {
        val now = System.currentTimeMillis()
        val info = dao.dayInfo(day) ?: MosaicDayInfo(day = day, updatedAt = now)
        dao.upsertDay(info.copy(coverEntryId = entryId, updatedAt = now))
    }

    /** The shape the person picked for [day]; null goes back to the automatic one. */
    suspend fun setForm(day: Long, form: MosaicForm?) = db.withTransaction {
        val now = System.currentTimeMillis()
        val info = dao.dayInfo(day) ?: MosaicDayInfo(day = day, updatedAt = now)
        dao.upsertDay(info.copy(form = form?.id, updatedAt = now))
    }

    /** Marks a habit done or skipped on [day], or clears the mark ([state] null). Days ahead are refused. */
    suspend fun setHabitState(habitId: String, day: Long, state: String?, today: LocalDate): Boolean {
        if (day > today.toEpochDay()) return false
        if (state == null) dao.clearHabitDay(habitId, day)
        else dao.upsertHabitDay(MosaicHabitDay(habitId, day, state, System.currentTimeMillis()))
        return true
    }

    // ── Habits ───────────────────────────────────────────────────────

    suspend fun addHabit(title: String, shape: MosaicShape, weekdays: Int, today: LocalDate) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            val habit = MosaicHabit(UUID.randomUUID().toString(), title.trim(), shape.id, dao.maxHabitOrder() + 1, now, now)
            dao.upsertHabit(habit)
            dao.upsertSchedule(MosaicHabitSchedule(habit.id, today.toEpochDay(), weekdays))
        }
    }

    /**
     * Renames or reshapes a habit; new [weekdays] take effect from today, earlier days keep their plan.
     * Null leaves the plan alone, so a rename does not end a pause.
     */
    suspend fun updateHabit(habit: MosaicHabit, title: String, shape: MosaicShape, weekdays: Int?, today: LocalDate) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            dao.upsertHabit(habit.copy(title = title.trim(), shape = shape.id, updatedAt = now))
            if (weekdays == null) return@withTransaction
            val current = dao.schedulesOf(habit.id).lastOrNull { it.fromDay <= today.toEpochDay() }
            if (current?.weekdays != weekdays) dao.upsertSchedule(MosaicHabitSchedule(habit.id, today.toEpochDay(), weekdays))
        }
    }

    /** A pause is a plan with no days from today on; resuming brings back the last plan that had some. */
    suspend fun setPaused(habit: MosaicHabit, paused: Boolean, today: LocalDate) {
        val days = if (paused) 0 else {
            dao.schedulesOf(habit.id).lastOrNull { it.weekdays != 0 }?.weekdays ?: MosaicPeriod.EVERY_DAY
        }
        dao.upsertSchedule(MosaicHabitSchedule(habit.id, today.toEpochDay(), days))
    }

    /** From today on the habit has no slot; its records and marks stay where they are. */
    suspend fun archive(habit: MosaicHabit, today: LocalDate) {
        dao.upsertHabit(habit.copy(archivedDay = today.toEpochDay(), updatedAt = System.currentTimeMillis()))
    }

    // ── Housekeeping ─────────────────────────────────────────────────

    /**
     * Empties the bin of entries deleted more than a week ago, and removes files nothing points at:
     * archive copies of a save that died before its commit, photos only a purged entry used, staged
     * photos of discarded drafts. Each waits out a day's grace first, so a save in flight is never
     * cut under.
     */
    suspend fun sweep() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val orphans = db.withTransaction {
            dao.purgeDeleted(now - BIN_MS)
            dao.purgeEntryPhotos()
            dao.purgeOrphanEntryPhotoTags()
            db.todoDao().purgeOrphanLinks()
            db.focusDao().purgeOrphans()
            val unused = dao.orphanMedia(now - GRACE_MS)
            unused.chunked(900).forEach { batch -> dao.deleteMedia(batch.map { it.id }) }
            unused
        }
        orphans.forEach { mediaFile(it.path).delete() }
        val known = dao.mediaPaths().toSet()
        mediaDir.walkTopDown()
            .filter { it.isFile && now - it.lastModified() > GRACE_MS }
            .filter { it.relativeTo(mediaDir).invariantSeparatorsPath !in known }
            .forEach { it.delete() }
        val staged = dao.stagedPaths().toSet()
        draftsDir.listFiles()
            ?.filter { it.isFile && it.absolutePath !in staged && now - it.lastModified() > GRACE_MS }
            ?.forEach { it.delete() }
        Unit
    }

    private fun copyDurably(source: File, target: File) {
        val dir = target.parentFile ?: throw IOException("no parent for $target")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
        val tmp = File(dir, target.name + ".tmp")
        try {
            source.inputStream().use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) throw IOException("rename to $target failed")
        } finally {
            tmp.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        @Volatile private var instance: MosaicStore? = null

        fun get(context: Context): MosaicStore = instance ?: synchronized(this) {
            instance ?: MosaicStore(context.applicationContext).also { instance = it }
        }

        /** The draft that belongs to one target: an existing entry, or a habit's slot (or a free record) on a day. */
        fun draftId(day: Long, habitId: String?, entryId: String?): String =
            if (entryId != null) "entry:$entryId" else "day:$day:${habitId ?: "free"}"

        /** A draft's [MosaicDraft.mood] when the person chose "no mood" for a day that had one. */
        const val MOOD_CLEARED = 0

        private const val BIN_MS = 7L * 24 * 60 * 60 * 1000
        private const val GRACE_MS = 24L * 60 * 60 * 1000
    }
}
