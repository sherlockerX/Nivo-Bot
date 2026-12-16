package io.github.nanomuse.coach

import android.content.Context
import androidx.room.withTransaction
import com.openminis.app.R
import com.openminis.app.data.MemoryGlobalPrefs
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.FolderEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.ProviderRepository
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.chat.GroupNamePolicy
import io.github.nanomuse.chat.SessionDeleteGuard
import io.github.nanomuse.sync.ConversationSync
import io.github.nanomuse.sync.SyncDatabase
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 打开训练时对昨天未完课节的处理；默认接着原课节。 */
enum class CoachOpenChoice { CONTINUE, START_TODAY }

/** 只将真实的消息补录故障交给档案重试入口。 */
internal class CoachArchiveFailure(message: String) : IllegalStateException(message)

/** 专题、会话和课次的可恢复入口；导航与首次教学发送由界面宿主负责。 */
object CoachConversationCoordinator {
    const val GROUP_ID = "daily-practice"
    const val SESSION_SOURCE = "coach_practice"
    private val opening = Mutex()

    /** 只为新课检查模型。已经写入聊天库、但还没来得及绑定的专题仍可恢复。 */
    internal suspend fun checkBeforePrep(context: Context, repo: ChatRepository, providers: ProviderRepository,
        courseId: String, expected: CoachStartExpectation?) = withContext(Dispatchers.IO) {
        val state = CoachRuntime.service(context.applicationContext).state.value
        CoachLessonPrep.requireCurrentTarget(context, state, courseId, expected)
        modelForNewChat(context, repo, providers, CoachSkillProfile.topic(state, courseId))
        Unit
    }

    private suspend fun modelForNewChat(context: Context, repo: ChatRepository, providers: ProviderRepository,
        topic: CoachTopic?): CoachLessonPrep.ConversationModel? {
        if (topic != null && (topic.chatSessionId.isNotBlank() || repo.getSession(conversationId(topic.id)) != null)) return null
        providers.awaitConfigLoaded()
        return CoachLessonPrep.conversationModel(providers)
            ?: error(context.getString(R.string.nm_growth_routine_needs_model))
    }

    /** 主动打开课程时建立或复用专题聊天，并开始或恢复课次。 */
    suspend fun open(context: Context, repo: ChatRepository, providers: ProviderRepository,
        courseId: String, choice: CoachOpenChoice = CoachOpenChoice.CONTINUE,
        expectedStart: CoachStartExpectation? = null): String = withContext(Dispatchers.IO) {
        opening.withLock {
            ConversationSync.exclusive {
                openInAccount(context.applicationContext, repo, providers, courseId, choice, expectedStart)
            }
        }
    }

    private suspend fun openInAccount(context: Context, repo: ChatRepository,
        providers: ProviderRepository, courseId: String, choice: CoachOpenChoice,
        expectedStart: CoachStartExpectation?): String {
        val owner = AccountData.key(context)
        val epoch = CoachRuntime.epoch.value
        requireAccount(context, owner, epoch)
        repo.attachCoachContext(context)
        repo.recoverCoachDeletionsLocked()
        requireAccount(context, owner, epoch)
        val service = CoachRuntime.service(context)
        requireExpectedStart(context, service, courseId, expectedStart, owner, epoch)
        val newConversationModel = modelForNewChat(context, repo, providers, CoachSkillProfile.topic(service.state.value, courseId))
        requireExpectedStart(context, service, courseId, expectedStart, owner, epoch)
        val topic = selectTopic(service, courseId)
        val chatId = topic.chatSessionId.ifBlank { conversationId(topic.id) }
        requireVisible(chatId)
        val existing = repo.getSession(chatId)
        if (topic.chatSessionId.isNotBlank() && existing == null) {
            checked(service.invalidateConversation(chatId, "conversation_deleted"))
            error("This topic conversation was deleted. Open the course again to start a new topic.")
        }
        requireOwner(context, chatId, owner)
        if (existing == null) createConversation(context, repo, topic, chatId, owner, epoch,
            checkNotNull(newConversationModel) { context.getString(R.string.nm_growth_routine_needs_model) })
        else if (topic.chatSessionId.isBlank()) {
            require(existing.source == SESSION_SOURCE && existing.id == conversationId(topic.id)) {
                "The conversation identity is already in use"
            }
        }
        if (existing != null) ensurePracticeFolder(context, repo, chatId, owner, epoch)
        requireAccount(context, owner, epoch)
        requireVisible(chatId)
        checked(service.bindTopicConversation(topic.id, chatId))
        requireExpectedStart(context, service, courseId, expectedStart, owner, epoch)
        openBoundLesson(service, chatId, choice) {
            val problem = CoachConversationArchive.retryLocked(context, repo, chatId)
            if (problem == null) requireExpectedStart(context, service, courseId, expectedStart, owner, epoch)
            problem
        }
        return chatId
    }

    /** 当前练习聊天续课；返回新课ID。恢复或并发重复打开时不重复发送开场白。 */
    internal suspend fun startInChat(context: Context, repo: ChatRepository, providers: ProviderRepository,
        chatId: String, epoch: Long): String? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val owner = AccountData.key(app)
        requireAccount(app, owner, epoch)
        requireVisible(chatId)
        val service = CoachRuntime.service(app)
        val topic = service.activeBinding(chatId)
        val state = service.state.value
        val previous = state.sessions.lastOrNull { it.topicId == topic.id }
        val track = state.track(topic.courseId)
        // 模型备课不占用账户或开课互斥锁；备课结束后重新核对绑定和课次。
        if (state.openLesson(topic) == null && !track.paused && !track.course.needsCriteriaReview &&
            track.course.units.none { it.needsCriteriaReview }) {
            requireOwner(app, chatId, owner)
            requireAccount(app, owner, epoch)
            val zone = ZoneId.systemDefault()
            val today = CoachDay.key(System.currentTimeMillis(), zone)
            val plan = state.plans.lastOrNull { it.courseId == topic.courseId && it.localDate == today &&
                it.unitId == track.currentUnitId && it.courseVersion == track.course.version && it.status == "adopted" }
            CoachLessonPrep.ensureToday(app, providers, topic.courseId,
                plan?.minutes ?: CoachPrepSettings.read(app).defaultMinutes, plan?.need.orEmpty())
        }
        opening.withLock {
            ConversationSync.exclusive {
                requireAccount(app, owner, epoch)
                requireVisible(chatId)
                requireOwner(app, chatId, owner)
                check(repo.getSession(chatId) != null && service.activeBinding(chatId).id == topic.id) {
                    app.getString(R.string.nm_coach_chat_reopen)
                }
                val currentState = service.state.value
                val latest = currentState.sessions.lastOrNull { it.topicId == topic.id }
                // 另一入口抢先开课时只复用结果；备课期间有了追问或更换单元则让用户重新选择。
                if (latest?.id != previous?.id) return@exclusive null
                val currentTrack = currentState.track(topic.courseId)
                check(latest?.revision == previous?.revision && currentTrack.currentUnitId == track.currentUnitId &&
                    currentTrack.course.version == track.course.version) { app.getString(R.string.nm_coach_chat_reopen) }
                openBoundLesson(service, chatId, CoachOpenChoice.CONTINUE) {
                    CoachConversationArchive.retryLocked(app, repo, chatId)
                }
            }
        }
    }

    private fun CoachCommandService.activeBinding(chatId: String): CoachTopic =
        topicForConversation(chatId)?.takeIf { it.status == "active" } ?: error("Reopen this practice conversation")

    /** 结课前先补录消息；若刚恢复了待评答卷，保留当前课节并交给聊天展示恢复入口。 */
    internal suspend fun endInChat(context: Context, repo: ChatRepository, chatId: String,
        lessonId: String, epoch: Long) = withContext(Dispatchers.IO) {
        ConversationSync.exclusive {
            check(CoachRuntime.epoch.value == epoch) { context.getString(R.string.nm_coach_chat_reopen) }
            requireVisible(chatId)
            CoachConversationArchive.retryLocked(context, repo, chatId)?.let { throw CoachArchiveFailure(it) }
            val service = CoachRuntime.service(context)
            val topic = service.activeBinding(chatId)
            val state = service.state.value
            val session = state.session(lessonId)
            if (session.status == "complete") return@exclusive
            check(topic.activeSessionId == lessonId && session.topicId == topic.id) {
                context.getString(R.string.nm_coach_chat_reopen)
            }
            if (session.pendingFeedbackId() != null) return@exclusive
            checked(service.execute(CoachCommand("end_lesson", "host-end:${UUID.randomUUID()}", state.revision,
                lessonId), scope = CoachConversationScope(chatId)))
            Unit
        }
    }

    /** 按钮只发给仍在前台的原课次；迟到的重试不能变成下一次答卷的点评。 */
    internal fun acceptsShortcut(state: CoachState, chatId: String, lessonId: String, feedbackId: String?): Boolean {
        val topic = state.topics.singleOrNull { it.chatSessionId == chatId && chatId.isNotBlank() && it.status == "active" }
            ?: return false
        if (topic.activeSessionId != lessonId || state.track(topic.courseId).paused) return false
        val current = state.openLesson(topic) ?: return false
        return current.status == "active" && current.pendingFeedbackId() == feedbackId
    }

    private fun CoachState.openLesson(topic: CoachTopic): CoachSession? = topic.activeSessionId?.let { id ->
        sessions.singleOrNull { it.id == id && it.topicId == topic.id }?.takeIf { it.canContinue(track(topic.courseId)) }
    }

    /** 教练页和聊天共用此入口。先恢复未完成课节再补录，只有新课跟随当前单元。调用方持有账户锁。 */
    internal suspend fun openBoundLesson(service: CoachCommandService, chatId: String, choice: CoachOpenChoice,
        retryArchive: suspend () -> String?): String? {
        val topic = service.activeBinding(chatId)
        val current = service.state.value.openLesson(topic)
        if (current?.status == "paused") execute(service, "resume_session", current.id)
        retryArchive()?.let { throw CoachArchiveFailure(it) }
        val zone = ZoneId.systemDefault()
        val today = CoachDay.key(System.currentTimeMillis(), zone)
        val bound = service.activeBinding(chatId)
        check(bound.id == topic.id) { "The topic changed; reopen this practice conversation" }
        val open = service.state.value.openLesson(bound)
        // 「开始今天」只封存更早日期的课节；同一天的课节始终续上，重复点击不产生第二节。
        if (open != null) {
            val date = CoachDay.of(open, zone)
            if (choice != CoachOpenChoice.START_TODAY || date.isBlank() || date == today) return null
            execute(service, "seal_lesson", open.id)
        }
        if (bound.unitId != service.state.value.track(bound.courseId).currentUnitId) {
            execute(service, "retarget_topic", bound.id)
        }
        return execute(service, "start_lesson", bound.id)
    }

    private suspend fun ensurePracticeFolder(context: Context, repo: ChatRepository,
        chatId: String, owner: String, epoch: Long) {
        AppDatabase.getInstance(context).withTransaction {
            requireAccount(context, owner, epoch)
            requireVisible(chatId)
            val folder = practiceFolder(context, repo, System.currentTimeMillis())
            if (repo.getFolder(folder.id) == null) repo.dao.insertFolder(folder)
            // 用户手动移动仍保持专题身份；只修复未分组或已失效的系统分组。
            val session = repo.getSession(chatId) ?: error("The topic conversation was deleted")
            if (session.folderId == null && session.groupAssignedBy != "user") {
                repo.dao.setSessionFolder(chatId, folder.id)
            }
        }
    }

    private fun selectTopic(service: CoachCommandService, courseId: String): CoachTopic {
        val state = service.state.value
        val track = state.tracks.singleOrNull { it.course.id == courseId } ?: error("Course not found")
        require(!track.paused) { "Resume this course before opening its topic" }
        require(!track.course.needsCriteriaReview && track.course.units.none { it.needsCriteriaReview }) {
            "Review the course criteria before opening its topic"
        }
        // 一项技能只有一个长期专题和一条旁聊；单元和案例是课节的属性。
        CoachSkillProfile.topic(state, courseId)?.let { return it }
        val id = checked(service.execute(CoachCommand("start_topic", "host-open:${UUID.randomUUID()}",
            service.state.value.revision, courseId,
            payload = JSONObject().put("title", track.course.title).toString())))
        return service.state.value.topics.single { it.id == id }
    }

    private suspend fun createConversation(context: Context, repo: ChatRepository,
        topic: CoachTopic, chatId: String, owner: String, epoch: Long, model: CoachLessonPrep.ConversationModel) {
        val defaultGroupId = model.groupId
        val now = System.currentTimeMillis()
        val session = ChatSessionEntity(id = chatId, title = topic.title, modelId = model.entry.model.id,
            createdAt = now, updatedAt = now, source = SESSION_SOURCE, folderId = GROUP_ID,
            groupAssignedBy = "system", memoryEnabled = if (MemoryGlobalPrefs.isGlobalEnabled(context)) 1 else 0,
            modelBinding = defaultGroupId?.let { JSONObject().put("type", "group").put("groupId", it).toString() })
        // 所有权先写入，账号互斥期间不会被另一账户认领；崩溃后可按专题确定性重试。
        AccountData.claimNow(context, chatId, owner)
        requireAccount(context, owner, epoch)
        AppDatabase.getInstance(context).withTransaction {
            requireVisible(chatId)
            requireAccount(context, owner, epoch)
            if (repo.dao.getSession(chatId) == null) {
                val folder = practiceFolder(context, repo, now)
                repo.dao.insertSessionWithFolder(session, folder)
            }
        }
    }

    /** 在建课前及模型备课后核对账号代次、课程版本、单元和原未完课节。 */
    private fun requireExpectedStart(context: Context, service: CoachCommandService, courseId: String,
        expected: CoachStartExpectation?, owner: String, epoch: Long) {
        requireAccount(context, owner, epoch)
        CoachLessonPrep.requireCurrentTarget(context, service.state.value, courseId, expected)
    }

    private suspend fun practiceFolder(context: Context, repo: ChatRepository, now: Long): FolderEntity {
        repo.getFolder(GROUP_ID)?.let { existing ->
            require(existing.origin == SESSION_SOURCE) { "The Daily practice group identity is already in use" }
            return existing
        }
        val base = context.getString(R.string.nm_coach_conversation_group)
        var name = base
        var number = 2
        // 同名用户组保留原身份，新系统组只使用未占用的显示名。
        while (repo.findFolderByName(name) != null) name = GroupNamePolicy.numbered(base, number++)
        return FolderEntity(id = GROUP_ID, name = name, origin = SESSION_SOURCE,
            createdAt = now, updatedAt = now)
    }

    private suspend fun requireOwner(context: Context, chatId: String, owner: String) {
        val stored = SyncDatabase.get(context).dao().owners().firstOrNull { it.sessionId == chatId }
        require(stored == null || stored.owner == owner) { "This conversation belongs to another account" }
    }

    private fun requireVisible(chatId: String) {
        require(chatId !in ConversationSync.hidden.value && !SessionDeleteGuard.isDeleting(chatId)) {
            "This conversation is unavailable or being deleted"
        }
    }

    private fun requireAccount(context: Context, owner: String, epoch: Long) {
        check(AccountData.key(context) == owner && CoachRuntime.epoch.value == epoch) {
            "The account changed; reopen the current course"
        }
    }

    private fun execute(service: CoachCommandService, action: String, targetId: String): String =
        checked(service.execute(CoachCommand(action, "host-open:${UUID.randomUUID()}",
            service.state.value.revision, targetId)))

    private fun checked(result: CoachResult): String {
        check(result.success) { result.message }
        return result.targetId
    }

    /** 稳定会话身份只由可信专题ID派生，崩溃重试不会生成第二条会话。 */
    fun conversationId(topicId: String): String =
        UUID.nameUUIDFromBytes("coach-topic:$topicId".toByteArray(Charsets.UTF_8)).toString()
}
