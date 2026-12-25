package io.github.nanomuse.ui.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.openminis.app.R
import com.openminis.app.agent.SoulStore
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.MCPRepository
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.data.repository.SkillRepository
import com.openminis.app.scheduled.ScheduledRepeatMode
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import com.openminis.app.ui.chat.ChatScreen
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.chat.ChatViewModelStore
import com.openminis.app.ui.navigation.FilePreviewHolder
import com.openminis.app.ui.navigation.Routes
import com.openminis.app.ui.navigation.safeNavigate
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.ui.chat.NmHomeChrome
import io.github.nanomuse.goals.GoalCategory
import io.github.nanomuse.goals.GoalFlow
import io.github.nanomuse.home.MainChat
import io.github.nanomuse.ideas.Idea
import io.github.nanomuse.ui.feed.FeedTab
import io.github.nanomuse.ui.goals.GoalsTab
import io.github.nanomuse.ui.header.openSoulSettings
import io.github.nanomuse.ui.ideas.IdeasTab
import io.github.nanomuse.ui.library.LibraryTab
import io.github.nanomuse.ui.onboarding.FirstRunSetup
import io.github.nanomuse.ui.onboarding.FirstRunSetupScreen
import kotlinx.coroutines.launch
import java.util.UUID

/** 进程内已经检查过沉浸专注恢复的账号代次；进程被系统回收后归零，才会再恢复一次。 */
private var restoredImmersiveEpoch: Long? = null

/**
 * nanoMuse's home, in Muse's shape: the app opens on a conversation, not a list. A bottom bar
 * switches between the chat and the Ideas / Goals / Library pages, a drawer holds the main chat
 * and the side chats, and everything that used to be the OpenMinis session list is one tap
 * further in (the archive glyph in the drawer). Rendered by `Routes.SESSION_LIST` in compact
 * windows; wide windows keep the upstream list/detail split.
 *
 * The chat tab stays composed while another tab is showing (hidden under it), so switching
 * tabs never rebuilds the conversation, drops the composer text or loses the scroll position.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun NanoMuseHome(
    navController: NavHostController,
    chatRepository: ChatRepository,
    providerRepository: ProviderRepository,
    memoryRepository: MemoryRepository?,
    skillRepository: SkillRepository?,
    mcpRepository: MCPRepository?,
    initialTab: HomeTab = HomeTab.CHAT,
    onLeaveStandalone: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    // Goals, Library and Ideas open over a tab and go back to it (docs/design.md).
    var returnTab by rememberSaveable { mutableStateOf(HomeTab.CHAT) }
    fun openPage(page: HomeTab) {
        if (page.isSecondary && !tab.isSecondary) returnTab = tab
        tab = page
    }
    /** Back from a secondary page: the tab it was opened from, or out of a standalone window. */
    fun leavePage() {
        if (onLeaveStandalone != null && tab == initialTab) onLeaveStandalone() else tab = returnTab
    }
    val collapses = rememberPageCollapses()
    val focusOwnerEpoch by io.github.nanomuse.account.AccountData.epoch.collectAsState()
    LaunchedEffect(focusOwnerEpoch) {
        // 用户主动收起不会再弹出，系统回收后才从同一会话恢复沉浸窗口。
        // 每个进程、每个账号代次只恢复一次：首页从碎片编辑等子页面返回时会重新组合，
        // 而主界面是 singleTask，从桌面或通知回来会直接销毁沉浸窗口、留下未清除的标记，
        // 不加这道限制，保存一条碎片后就会被拉回专注页。
        if (restoredImmersiveEpoch == focusOwnerEpoch) return@LaunchedEffect
        restoredImmersiveEpoch = focusOwnerEpoch
        // 明确的心得点击优先，不能在主导航打开编辑器前重新弹出计时窗口。
        if (HomeBus.focusReflection.value != null || io.github.nanomuse.widget.WidgetLinks.pending.value != null ||
            io.github.nanomuse.todo.widget.TodoWidgetActions.destination.value != null) return@LaunchedEffect
        try {
            val focusStore=io.github.nanomuse.focus.FocusStore.get(context)
            val backgrounds=io.github.nanomuse.focus.FocusBackdropStore(context,focusStore.ownerKey,focusStore.ownerEpoch)
            val pending=backgrounds.immersiveSession()
            if(pending!=null) {
                if(focusStore.sessions().any { it.id==pending && it.status in setOf("running","paused") }) {
                    tab=HomeTab.FOCUS
                    io.github.nanomuse.ui.focus.FocusImmersiveActivity.open(context,focusStore.ownerKey,pending)
                } else backgrounds.rememberImmersive(null)
            }
        } catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
        catch(_:Exception) { /* 暂时不可用时仍允许用户进入其他页面。 */ }
    }
    var chatSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var coachReturnSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var coachEntry by remember { mutableStateOf<io.github.nanomuse.ui.chat.CoachConversationEntry?>(null) }
    var isOpeningPractice by remember { mutableStateOf(false) }
    val mainSessionId by MainChat.sessionId.collectAsState()

    LaunchedEffect(Unit) {
        val main = MainChat.resolve(context, chatRepository)
        val shown = chatSessionId
        // A draft key restored after the process was killed has no chat behind it any more:
        // the conversation it became is found through the main chat, not through the dead key.
        val isDeadDraft = shown != null && shown != main && MainChat.isDraftId(shown) &&
            com.openminis.app.ui.chat.ChatViewModelStore.existingViewModel(shown) == null
        if (shown == null || isDeadDraft) chatSessionId = main
    }

    // contract C10: a sign-in made the open chat another account's — the home is this account's now
    val hiddenSessions by io.github.nanomuse.sync.ConversationSync.hidden.collectAsState()
    LaunchedEffect(hiddenSessions, mainSessionId) {
        val shown = chatSessionId ?: return@LaunchedEffect
        if (shown in hiddenSessions) chatSessionId = mainSessionId ?: MainChat.resolve(context, chatRepository)
    }

    val isMainChat = chatSessionId?.let { MainChat.isMain(context, it) } ?: true

    // Mosaic: no star-ask day counter and no daily fetch of the relay's nudges on start.

    fun showSession(id: String) {
        coachEntry = null
        coachReturnSessionId = null
        focusManager.clearFocus(force = true)
        chatSessionId = id
        tab = HomeTab.CHAT
    }

    fun showMain() {
        val id = mainSessionId ?: return
        showSession(id)
    }

    /** 从教练进入后记录返回位置，原文定位不改变输入框草稿。 */
    fun showCoachConversation(id: String, messageId: String?, shouldStartLesson: Boolean = false) {
        showSession(id)
        coachReturnSessionId = id
        coachEntry = io.github.nanomuse.ui.chat.CoachConversationEntry(id, messageId, shouldStartLesson)
    }

    /** 共享绑定服务先完成落盘，当前点击再交给前台聊天消费。 */
    fun openPractice(courseId: String) {
        if (isOpeningPractice) return
        isOpeningPractice = true
        val fromTab = tab
        val fromSession = chatSessionId
        val request = io.github.nanomuse.ui.coach.CoachUi.takeStart(courseId)
        io.github.nanomuse.ui.coach.CoachUi.prepJob = scope.launch {
            try {
                // 要开新课节时先由备课角色准备今天的教案；续上已有课节直接进入。
                if (io.github.nanomuse.coach.CoachLessonPrep.startsNewLesson(context, courseId, request.choice)) {
                    io.github.nanomuse.coach.CoachConversationCoordinator.checkBeforePrep(
                        context, chatRepository, providerRepository, courseId, request.expectedStart)
                    io.github.nanomuse.ui.coach.CoachUi.preparing.value = courseId
                    io.github.nanomuse.coach.CoachLessonPrep.ensureToday(context, providerRepository, courseId,
                        request.minutes, request.need, request.expectedStart)
                }
                io.github.nanomuse.ui.coach.CoachUi.preparing.value = null
                val id = io.github.nanomuse.coach.CoachConversationCoordinator.open(
                    context, chatRepository, providerRepository, courseId, request.choice, request.expectedStart)
                // 等待落盘期间已经离开教练页、换了技能或换了对话，就不再把人拉过去；练习留在抽屉里。
                if (tab != fromTab || chatSessionId != fromSession ||
                    io.github.nanomuse.ui.coach.CoachUi.selectedCourseId.value != courseId) {
                    Toast.makeText(context, R.string.nm_home_ready_in_drawer, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                showCoachConversation(id, null, shouldStartLesson = true)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                Toast.makeText(context, failure.message ?: context.getString(R.string.nm_coach_failed), Toast.LENGTH_LONG).show()
            } finally {
                io.github.nanomuse.ui.coach.CoachUi.preparing.value = null
                isOpeningPractice = false
            }
        }
    }

    /** 从档案进入的会话返回档案，其他旁聊继续保持原有返回主聊天行为。 */
    fun leaveConversation() {
        if (coachReturnSessionId != null && coachReturnSessionId == chatSessionId) {
            com.openminis.app.speech.VoiceOutputState.activePlayer?.stop()
            focusManager.clearFocus(force = true) // 回到档案页时收起聊天输入框的键盘。
            coachReturnSessionId = null
            tab = HomeTab.FEED
        } else if (!isMainChat) showMain()
    }

    // Requests from cards inside messages, idea sheets, etc.
    var pendingPrefill by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        HomeBus.requests.collect { req ->
            when (req) {
                is HomeBus.Request.ShowTab -> {
                    // 从聊天里的卡片或通知切到别的页面时先收起键盘，免得盖住新页面。
                    if (req.tab != HomeTab.CHAT) focusManager.clearFocus(force = true)
                    openPage(req.tab)
                }
                is HomeBus.Request.ShowSession -> if (req.returnToCoach || req.messageId != null) {
                    showCoachConversation(req.sessionId, req.messageId)
                } else showSession(req.sessionId)
                is HomeBus.Request.PrefillComposer -> {
                    showMain()
                    pendingPrefill = req.text
                }
            }
            HomeBus.handled()
        }
    }

    // First run. Until the app has a model to talk to, the home is Muse's welcome screen with
    // the three steps (provider → its models → the first conversation), not a chat that cannot
    // answer. Gated on the provider config and the session list having loaded, so a returning
    // user never sees the setup flash past before their providers are read.
    val providerConfig by providerRepository.config.collectAsState()
    val configLoaded by providerRepository.configLoaded.collectAsState()
    // Mosaic: one subscription for the life of the home, not a new query on every recomposition.
    val sessions by remember(chatRepository) { chatRepository.observeSessions() }.collectAsState(initial = null)
    // contract C12: the account left and took the open chat with it (or the chat was deleted
    // under the home) — the home shows this account's main chat, resolved afresh if need be
    LaunchedEffect(sessions, mainSessionId) {
        val shown = chatSessionId ?: return@LaunchedEffect
        val list = sessions ?: return@LaunchedEffect
        if (MainChat.isDraftId(shown) || list.any { it.id == shown }) return@LaunchedEffect
        val main = mainSessionId
        chatSessionId = if (main != null && main != shown && (MainChat.isDraftId(main) || list.any { it.id == main })) {
            main
        } else {
            MainChat.reset()
            MainChat.resolve(context, chatRepository)
        }
    }
    var setupDone by remember { mutableStateOf(FirstRunSetup.isDone(context)) }
    // Mosaic: a debug build may open the home with no account or key, to try the Mosaic tab.
    var setupSkipped by remember { mutableStateOf(io.github.nanomuse.ui.mosaic.MosaicDebug.setupSkipped(context)) }
    // A provider of the person's own that could answer: enabled and holding a credential. The
    // Cloud instance is the account, counted through `signedIn` below.
    val cloudId = io.github.nanomuse.cloud.NanoMuseCloud.instance(context)?.id
    val hasProviders = remember(providerConfig) {
        providerConfig.instances.any { it.id != cloudId && it.isEnabled && providerRepository.hasAnyCredential(it) }
    }
    val hasGroups = providerConfig.modelGroups.isNotEmpty()
    // The flow flips when the sign-in lands (or the key is revoked); signed out with a key of
    // one's own the chat stays, the sign-in is an invitation under Settings.
    // 本地版进入应用不等待或验证原云账号。
    val signedIn = false
    val phase = when {
        !configLoaded || sessions == null -> HomePhase.LOADING
        FirstRunSetup.needed(signedIn == true, hasProviders, sessions!!.isNotEmpty(), setupDone) && !setupSkipped -> HomePhase.SETUP
        else -> HomePhase.HOME
    }
    // Once the chat has been shown the setup is over for good: an empty main chat is a draft
    // with no session row, so without this a trip to the profile page and back could bring
    // the welcome screen up again.
    LaunchedEffect(phase) {
        if (phase == HomePhase.HOME && !setupDone) {
            FirstRunSetup.markDone(context)
            setupDone = true
        }
    }

    // The main chat's ViewModel: the same instance ChatScreen uses (process-level store), so the
    // tab headers can show its mood/status and the tabs can send into it. Not created before the
    // setup is over: a ViewModel resolves its model when it is built, and one built while the
    // default group did not exist yet would keep talking to whatever entry it found first.
    val mainVm: ChatViewModel? = if (phase != HomePhase.HOME) null else mainSessionId?.let { id ->
        viewModel(
            viewModelStoreOwner = ChatViewModelStore.ownerFor(id),
            factory = ChatViewModel.factory(
                sessionId = id,
                chatRepository = chatRepository,
                providerRepository = providerRepository,
                appContext = context.applicationContext,
                memoryRepository = memoryRepository,
                skillRepository = skillRepository,
                mcpRepository = mcpRepository,
            ),
        )
    }
    // The profile page's "Change avatar": the request pre-typed, keyboard up, once the main
    // chat's ViewModel is there to take it.
    LaunchedEffect(pendingPrefill, mainVm) {
        val text = pendingPrefill ?: return@LaunchedEffect
        val vm = mainVm ?: return@LaunchedEffect
        pendingPrefill = null
        vm.nmPrefillComposer(text)
    }
    val streaming by (mainVm?.isStreaming ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
    // The pages no longer carry the pet header, so the home reads no mood or status line of its own.
    val soul by SoulStore.cachedMetadata.collectAsState()
    val agentName = io.github.nanomuse.identity.AssistantIdentity.displayName(soul.name, stringResource(R.string.nm_pet_dragon))

    fun sendToMainChat(text: String) {
        val vm = mainVm ?: run {
            Toast.makeText(context, R.string.nm_home_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        showMain()
        // nanoMuse: 卡片不能接管未提交的编辑或附件，先回到聊天让用户处理原输入。
        if (io.github.nanomuse.chat.ExternalPromptPolicy.shouldProtect(
                inputText = vm.inputText.value,
                editingMessageId = vm.editingMessageId.value,
                hasAttachments = vm.attachments.value.isNotEmpty(),
                hasPastedTexts = vm.pastedTexts.value.isNotEmpty(),
            )) {
            Toast.makeText(context, R.string.nm_external_prompt_review_draft, Toast.LENGTH_SHORT).show()
            return
        }
        vm.nmMarkPersonTurn() // an idea or goal card the person tapped: a task for StarPrompt's count
        vm.sendMessage(text)
    }

    fun startGoal(category: GoalCategory, seed: String? = null) {
        val id = mainSessionId ?: return
        val opener = GoalFlow.startCreation(context, id, category)
        sendToMainChat(if (seed.isNullOrBlank()) opener else "$opener $seed")
    }

    fun createRoutine(idea: Idea) {
        val (h, m) = idea.time?.split(":")?.takeIf { it.size == 2 }
            ?.let { (a, b) -> a.toIntOrNull()?.coerceIn(0, 23) to b.toIntOrNull()?.coerceIn(0, 59) }
            ?.takeIf { it.first != null && it.second != null }
            ?.let { it.first!! to it.second!! }
            ?: (9 to 0)
        val task = ScheduledTaskManager(context).create(
            ScheduledTask(
                origin = "user_idea", // nanoMuse: 只有用户主动点击创建才标记为用户例程。
                label = idea.title.take(40),
                timeOfDayHour = h,
                timeOfDayMinute = m,
                repeatMode = ScheduledRepeatMode.DAILY,
                prompt = idea.prompt,
            ),
        )
        Toast.makeText(context, R.string.nm_idea_routine_created, Toast.LENGTH_SHORT).show()
        navController.safeNavigate(Routes.scheduledTaskEdit(task.id))
    }

    /** A side chat titled [title] that opens with [opener] as the first message. */
    fun startSideChat(title: String, opener: String) {
        val fromTab = tab
        val fromSession = chatSessionId
        scope.launch {
            val app = context.applicationContext as? com.openminis.app.MinisApp ?: return@launch
            val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.nanomuse.goals.GoalSessions.create(app, title.take(40))
            } ?: run {
                Toast.makeText(context, R.string.nm_growth_routine_needs_model, Toast.LENGTH_SHORT).show()
                return@launch
            }
            // 创建期间已经离开原页面，就只在后台开始这段旁聊，不打断当前页面。
            if (tab == fromTab && chatSessionId == fromSession) showSession(id)
            else Toast.makeText(context, R.string.nm_home_ready_in_drawer, Toast.LENGTH_SHORT).show()
            com.openminis.app.debug.HeadlessChatRunner.prompt(
                context = app, sessionId = id, text = opener, wait = false, timeoutMs = 10 * 60 * 1000L,
            )
        }
    }

    /** "Discuss" on a Coach card: a side chat that opens on the weekly report; on a training card, with the answer and its review. */
    fun discussPost(post: io.github.nanomuse.feed.FeedPost) = startSideChat(
        post.title,
        if (post.track != null) io.github.nanomuse.growth.GrowthFlow.discussOpener(context, post) // Mosaic
        else context.getString(R.string.nm_growth_discuss_post, post.title, post.body.take(1200)),
    )

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val drawerShowing = drawerState.currentValue != DrawerValue.Closed || drawerState.targetValue != DrawerValue.Closed
    LaunchedEffect(drawerShowing) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
    }
    fun openDrawer() {
        focusManager.clearFocus(force = true)
        scope.launch { drawerState.open() }
    }
    fun closeDrawer() = scope.launch {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        drawerState.close()
    }

    // Back: close the drawer → leave a non-chat tab → leave a side chat → (system) leave the app.
    val homeShown = phase == HomePhase.HOME
    BackHandler(enabled = homeShown && drawerState.isOpen) { closeDrawer() }
    BackHandler(enabled = homeShown && !drawerState.isOpen && tab != HomeTab.CHAT) {
        if (tab.isSecondary) {
            leavePage()
        } else if (tab == HomeTab.FEED && io.github.nanomuse.ui.coach.CoachUi.view.value != "city") {
            io.github.nanomuse.ui.coach.CoachUi.open("city")
        } else if (tab == HomeTab.TODO && io.github.nanomuse.ui.todo.TodoUi.view.value != io.github.nanomuse.ui.todo.TodoView.LIST) {
            io.github.nanomuse.ui.todo.TodoUi.back()
        } else if (tab == HomeTab.FOCUS && io.github.nanomuse.ui.focus.FocusUi.view.value != "timer") {
            io.github.nanomuse.ui.focus.FocusUi.view.value = "timer"
        } else if (onLeaveStandalone != null) onLeaveStandalone() else tab = HomeTab.CHAT
    }
    BackHandler(enabled = homeShown && !drawerState.isOpen && tab == HomeTab.CHAT && (!isMainChat || coachReturnSessionId == chatSessionId) && mainSessionId != null) { leaveConversation() }

    // The drawer + tab shell, as a local composable so it can share every piece of state above
    // and still be one branch of the phase switch below.
    // nanoMuse: the frosted pill bar blurs this shell's content; the shell is the haze source.
    val hazeState = rememberHazeState()
    val focusRing = rememberFocusRing()
    /** A tab tapped again goes back to its start: the sub-view's parent, else the top of its list. */
    fun reselect(current: HomeTab) {
        when (current) {
            HomeTab.CHAT -> if (!isMainChat) showMain()
            HomeTab.FEED -> if (io.github.nanomuse.ui.coach.CoachUi.view.value != "city") {
                io.github.nanomuse.ui.coach.CoachUi.open("city")
            } else collapses.getValue(current).requestTop()
            HomeTab.TODO -> if (io.github.nanomuse.ui.todo.TodoUi.view.value != io.github.nanomuse.ui.todo.TodoView.LIST) {
                io.github.nanomuse.ui.todo.TodoUi.back()
            } else collapses.getValue(current).requestTop()
            HomeTab.FOCUS -> if (io.github.nanomuse.ui.focus.FocusUi.view.value != "timer") {
                io.github.nanomuse.ui.focus.FocusUi.view.value = "timer"
            } else collapses.getValue(current).requestTop()
            else -> collapses.getValue(current).requestTop()
        }
    }
    /** A glyph of the bar or the rail tapped: the same tab goes back to its start, another opens. */
    fun pickTab(picked: HomeTab) {
        if (picked == tab) {
            reselect(picked)
        } else {
            focusManager.clearFocus(force = true)
            tab = picked
        }
    }
    // A wide window (the split chat's breakpoint: 840 dp wide and not a short letterbox) keeps the
    // five glyphs in a rail down the left edge instead of the pill (docs/design.md).
    val isWide = com.openminis.app.ui.navigation.shouldUseTwoPane()
    if (!io.github.nanomuse.ui.focus.lock.LockHomeGuard()) return
    val homeShell: @Composable () -> Unit = {
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen || tab == HomeTab.CHAT,
        drawerContent = {
            ModalDrawerSheet(
                // nanoMuse: pure canvas like Muse's drawer, not the grey sheet.
                drawerContainerColor = com.openminis.app.ui.theme.ChatColors.background,
                drawerShape = androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
            ) {
                SideChatDrawer(
                    agentName = agentName,
                    chatRepository = chatRepository,
                    providerRepository = providerRepository,
                    mainSessionId = mainSessionId,
                    // The main chat's first message turns its draft key into a real id; the drawer marks
                    // it by the same rule as the home (MainChat.isMain), not by comparing the two keys.
                    currentSessionId = if (isMainChat) mainSessionId else chatSessionId,
                    onOpenMain = { closeDrawer(); showMain() },
                    onOpenSession = { id -> closeDrawer(); showSession(id) },
                    onNewChat = { closeDrawer(); showSession("__new__${UUID.randomUUID()}") },
                    onAllChats = { closeDrawer(); navController.safeNavigate(ROUTE_ALL_CHATS) },
                    onBots = { create -> closeDrawer(); navController.safeNavigate(io.github.nanomuse.ui.bots.BOT_ROUTE + "/" + create) },
                    onPinnedBot = { id -> closeDrawer(); navController.safeNavigate(io.github.nanomuse.ui.bots.BOT_ROUTE + "/pin-" + id) },
                    onSettings = { closeDrawer(); navController.safeNavigate(Routes.SETTINGS) },
                    onScheduledTasks = { closeDrawer(); navController.safeNavigate(Routes.SCHEDULED_TASKS) },
                    onNewSchedule = { closeDrawer(); navController.safeNavigate(Routes.scheduledTaskEdit()) },
                    onSetMain = { id -> MainChat.set(context, id); closeDrawer(); showSession(id) },
                    onSystemFiles = { closeDrawer(); navController.safeNavigate(io.github.nanomuse.ui.sysfiles.ROUTE_SYSTEM_FILES) },
                    // Mosaic: no Devices or Coding agents rows; both need the relay's hub.
                    // Mosaic took Ideas' place in the bar; the Ideas page itself is unchanged and opens from here.
                    // Goals, Library and Ideas are not in the bar: the drawer opens them as secondary pages.
                    onGoals = { closeDrawer(); focusManager.clearFocus(force = true); openPage(HomeTab.GOALS) },
                    onLibrary = { closeDrawer(); focusManager.clearFocus(force = true); openPage(HomeTab.LIBRARY) },
                    onIdeas = { closeDrawer(); focusManager.clearFocus(force = true); openPage(HomeTab.IDEAS) },
                    currentTab = tab,
                    isShowing = drawerShowing,
                )
            }
        },
    ) {
        Row(Modifier.fillMaxSize().background(ChatColors.background)) {
        if (isWide) MuseNavRail(selected = tab, focusRing = focusRing, onSelect = { pickTab(it) })
        Scaffold(
            modifier = Modifier.weight(1f),
            containerColor = ChatColors.background,
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                val coachView by io.github.nanomuse.ui.coach.CoachUi.view.collectAsState()
                val focusView by io.github.nanomuse.ui.focus.FocusUi.view.collectAsState()
                val isImeUp = WindowInsets.isImeVisible
                // The bar steps aside on a wide window (the rail stands in), on secondary pages, on
                // the coach's and focus's sub-pages, and while a page other than the chat has the
                // keyboard up (docs/design.md).
                val isBarHidden = isWide || tab.isSecondary || (tab == HomeTab.FEED && coachView != "city") ||
                    (tab == HomeTab.FOCUS && focusView != "timer") || (isImeUp && tab != HomeTab.CHAT)
                AnimatedVisibility(
                    visible = !isBarHidden,
                    enter = androidx.compose.animation.slideInVertically { it } + fadeIn(tween(160)),
                    exit = androidx.compose.animation.slideOutVertically { it } + fadeOut(tween(120)),
                ) {
                    MuseBottomBar(selected = tab, hazeState = hazeState, focusRing = focusRing, onSelect = { pickTab(it) })
                }
            },
        ) { padding ->
            val bottom = padding.calculateBottomPadding()
            // With the bar hidden a page still ends above the navigation bar (not above the keyboard,
            // which the page's own ime padding already clears).
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val pageBottom = if (WindowInsets.isImeVisible) bottom else maxOf(bottom, navBottom)
            // Scaffold measures the entire bar, including its floating gap and
            // navigation inset, before laying out this content. Use that same
            // inset for placement and IME consumption, without a frame-late callback.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    // No bottom inset: the pill bar is an overlay and the content
                    // slides behind it for the frosted blur. The chat and each tab
                    // keep their own scrollable content above the pill.
                    .consumeWindowInsets(PaddingValues(bottom = bottom)),
            ) {
                TurnAnnouncer(streaming = streaming, name = agentName)
                // Chat tab — always composed, hidden while another tab is on top.
                val chatVisible = tab == HomeTab.CHAT
                // Fades a touch slower than the page above it fades in, so the switch reads as
                // one cross-fade rather than a cut to the canvas.
                val chatAlpha by animateFloatAsState(
                    targetValue = if (chatVisible) 1f else 0f,
                    animationSpec = tween(if (chatVisible) 120 else 220),
                    label = "chatAlpha",
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(0f)
                        // 侧栏搜索的键盘不再推动底下的聊天输入区。
                        .then(if (drawerShowing) Modifier.consumeWindowInsets(WindowInsets.ime) else Modifier)
                        // 隐藏但保留状态的聊天不再向读屏服务暴露旧控件。
                        .then(if (!chatVisible || drawerShowing) Modifier.clearAndSetSemantics {} else Modifier)
                        .graphicsLayer { alpha = chatAlpha },
                ) {
                    val sid = chatSessionId
                    if (sid != null) {
                        ChatScreen(
                            sessionId = sid,
                            chatRepository = chatRepository,
                            providerRepository = providerRepository,
                            memoryRepository = memoryRepository,
                            skillRepository = skillRepository,
                            mcpRepository = mcpRepository,
                            onBack = { leaveConversation() },
                            onNewChat = { showSession("__new__${UUID.randomUUID()}") },
                            onOpenTerminal = { navController.safeNavigate(Routes.terminal(sessionId = sid)) },
                            onOpenTerminalWithCommand = { command ->
                                navController.safeNavigate(Routes.terminal(initCommand = command, sessionId = sid))
                            },
                            onMoveToSession = { targetId -> showSession(targetId) },
                            onBrowseChatFiles = { navController.safeNavigate(Routes.chatFiles(sid)) },
                            onPreviewAttachment = { item ->
                                FilePreviewHolder.currentItem = item
                                navController.safeNavigate(Routes.FILE_PREVIEW)
                            },
                            onModelGroupsClick = { navController.safeNavigate(Routes.MODEL_GROUPS) },
                            nmHome = NmHomeChrome(
                                isMainChat = isMainChat,
                                onOpenDrawer = { openDrawer() },
                                isVisible = chatVisible && !drawerShowing,
                                onStartCall = { navController.safeNavigate(io.github.nanomuse.call.callRoute(sid)) },
                                // 离开聊天先收起键盘，免得输入框的键盘盖住教练页或点子页。
                                onOpenCoach = { focusManager.clearFocus(force = true); tab = HomeTab.FEED },
                                onOpenLibrary = { focusManager.clearFocus(force = true); openPage(HomeTab.LIBRARY) },
                                onBotDraft = { text ->
                                    focusManager.clearFocus(force = true)
                                    navController.safeNavigate(io.github.nanomuse.ui.bots.BotDrafts.route(text))
                                },
                                onBotDestination = { target ->
                                    focusManager.clearFocus(force = true)
                                    navController.safeNavigate(io.github.nanomuse.ui.bots.BOT_ROUTE + "/" + target)
                                },
                                coachEntry = coachEntry?.takeIf { it.chatSessionId == sid },
                                onCoachEntryConsumed = { requestId ->
                                    if (coachEntry?.requestId == requestId) coachEntry = null
                                },
                            ),
                            // nanoMuse: preserve the full-size blur source, but keep
                            // the chat footer above the bar measured by Scaffold.
                            nmBottomOverlay = bottom,
                        )
                    }
                }

                val holder = rememberSaveableStateHolder()
                // The page that is (or was last) on top of the chat. Keeping it while the
                // sheet fades back to the chat means the content does not blink to empty.
                var pageTab by remember { mutableStateOf(if (tab == HomeTab.CHAT) HomeTab.FEED else tab) }
                if (tab != HomeTab.CHAT) pageTab = tab
                // Qualified so the Row round the rail does not lend its RowScope overload here.
                androidx.compose.animation.AnimatedVisibility(
                    visible = !chatVisible,
                    enter = fadeIn(tween(160)),
                    exit = fadeOut(tween(120)),
                    modifier = Modifier.fillMaxSize().zIndex(1f),
                ) {
                    Surface(
                        color = ChatColors.background,
                        // No bottom padding: tab content flows behind the pill
                        // overlay like the chat does. Each tab ends its list
                        // above the pill through bottomInset.
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        // Pages cross-fade; the header sits at the same spot on every page,
                        // so only the content below it appears to change.
                        AnimatedContent(
                            targetState = pageTab,
                            transitionSpec = {
                                (fadeIn(tween(160)) togetherWith fadeOut(tween(120)))
                                    .using(SizeTransform(clip = false))
                            },
                            label = "nmTab",
                        ) { page ->
                        holder.SaveableStateProvider(page.name) {
                            // Each page's header shrinks as its list scrolls (nested scroll), and a
                            // second tap on its tab scrolls the list back to the top.
                            val collapse = collapses.getValue(page)
                            androidx.compose.runtime.CompositionLocalProvider(LocalPageCollapse provides collapse) {
                            Box(Modifier.fillMaxSize().nestedScroll(collapse.connection)) {
                            val header: @Composable () -> Unit = {
                                TabHeader(
                                    tab = page,
                                    onOpenDrawer = { openDrawer() },
                                    onBack = { leavePage() },
                                    navController = navController,
                                    mainSessionId = mainSessionId,
                                )
                            }
                            when (page) {
                                HomeTab.FEED -> FeedTab(
                                    coachViewModel = mainVm,
                                    onOpenChat = { showMain() },
                                    onOpenPractice = { openPractice(it) },
                                    isOpeningPractice = isOpeningPractice,
                                    onOpenConversation = { id, messageId -> showCoachConversation(id, messageId) },
                                    providerRepository = providerRepository,
                                    header = header,
                                    onDiscuss = { discussPost(it) },
                                    onEditRoutine = { navController.safeNavigate(Routes.scheduledTaskEdit(it)) },
                                    bottomInset = pageBottom,
                                    onOpenSkill = { navController.safeNavigate(Routes.skillDetail(it)) }, // Mosaic
                                    onOpenSkills = { navController.safeNavigate(Routes.SKILLS) },
                                    onOpenFolders = { navController.safeNavigate(Routes.MOUNTED_FOLDERS) },
                                    onChat = { _, opener ->
                                        val vm = mainVm
                                        // 程序发送共用聊天发送逻辑：主聊天里有草稿、附件或粘贴内容时只切过去，不把它们一起发出；
                                        // 请求没有开始（忙碌或被拒绝）时留在本页，错误提示显示在这里。
                                        if (vm == null || vm.inputText.value.isNotBlank() || vm.attachments.value.isNotEmpty() ||
                                            vm.pastedTexts.value.isNotEmpty()) {
                                            showMain()
                                        } else {
                                            vm.nmSendCoachRequest(opener)
                                            if (vm.nmCoachRequest.value?.isRunning == true) showMain()
                                        }
                                    },
                                )
                                HomeTab.MOSAIC -> io.github.nanomuse.ui.mosaic.MosaicTab(
                                    onOpenDrawer = { openDrawer() },
                                    onOpenEditor = { navController.safeNavigate(it) },
                                    onAwaitNavigation = { HomeShell.awaitResumed(navController) },
                                    bottomInset = pageBottom,
                                )
                                HomeTab.FOCUS -> io.github.nanomuse.ui.focus.FocusTab(header = header, bottomInset = pageBottom)
                                HomeTab.TODO -> io.github.nanomuse.ui.todo.TodoTab(
                                    header = header, bottomInset = pageBottom,
                                    onOpenFocus = { id -> io.github.nanomuse.ui.focus.FocusUi.openTask(id); tab = HomeTab.FOCUS },
                                    onOpenEditor = { navController.safeNavigate(it) },
                                )
                                HomeTab.IDEAS -> IdeasTab(
                                    header = header,
                                    onSendToChat = { sendToMainChat(it) },
                                    onCreateRoutine = { createRoutine(it) },
                                    onStartGoal = { category, seed -> startGoal(category, seed) },
                                    bottomInset = pageBottom,
                                )
                                HomeTab.GOALS -> GoalsTab(
                                    header = header,
                                    onStartGoal = { startGoal(it) },
                                    onOpenSession = { showSession(it) },
                                    onEditRoutine = { navController.safeNavigate(Routes.scheduledTaskEdit(it)) },
                                    onRoutineRuns = { navController.safeNavigate(Routes.scheduledTaskRuns(it)) },
                                    onAllRoutines = { navController.safeNavigate(Routes.SCHEDULED_TASKS) },
                                    bottomInset = pageBottom,
                                )
                                HomeTab.LIBRARY -> LibraryTab(
                                    header = header,
                                    chatRepository = chatRepository,
                                    onPreview = { item ->
                                        FilePreviewHolder.currentItem = item
                                        navController.safeNavigate(Routes.FILE_PREVIEW)
                                    },
                                    onOpenSession = { showSession(it) },
                                    bottomInset = pageBottom,
                                )
                                HomeTab.CHAT -> Unit
                            }
                            }
                            }
                        }
                        }
                    }
                }
            }
        }
        } // Row: rail and page
    }
    } // homeShell

    AnimatedContent(
        targetState = phase,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
        label = "nmHomePhase",
    ) { current ->
        when (current) {
            HomePhase.LOADING -> Surface(color = MuseTones.surface, modifier = Modifier.fillMaxSize()) {}
            HomePhase.SETUP -> FirstRunSetupScreen(
                agentName = agentName,
                signedIn = signedIn == true,
                hasGroups = hasGroups,
                hasProviders = hasProviders,
                onSignIn = {}, // Mosaic: no relay sign-in; the welcome page leads to the owner's own provider
                onAddProvider = { navController.safeNavigate(Routes.ADD_PROVIDER) },
                onSelectModels = { navController.safeNavigate(Routes.ONBOARDING_MODELS) },
                onStart = { FirstRunSetup.markDone(context); setupDone = true },
                onSettings = { navController.safeNavigate(Routes.SETTINGS) },
                // 首次引导在所有构建中均可跳过，持久保存完成状态，重启后直接进入本地首页。
                onSkipSetup = {
                    FirstRunSetup.markDone(context)
                    setupDone = true
                },
            )
            HomePhase.HOME -> homeShell()
        }
    }
}

private enum class HomePhase { LOADING, SETUP, HOME }

/**
 * Tells TalkBack when a turn starts and when it ends, and nothing in between: the status line
 * changes with every step, so it is not a live region itself. Empty until the first turn, so
 * opening the app announces nothing.
 */
@Composable
private fun TurnAnnouncer(streaming: Boolean, name: String) {
    var hadTurn by remember { mutableStateOf(false) }
    if (streaming) hadTurn = true
    val text = when {
        streaming -> stringResource(R.string.nm_a11y_turn_started, name)
        hadTurn -> stringResource(R.string.nm_a11y_turn_finished, name)
        else -> ""
    }
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = text
        },
    )
}

/**
 * The header of each page (docs/design.md): the large-title header on the four tabs other than
 * the chat, and the secondary top bar (back, title, at most two actions) on Goals, Library and Ideas.
 */
@Composable
private fun TabHeader(
    tab: HomeTab,
    onOpenDrawer: () -> Unit,
    onBack: () -> Unit,
    navController: NavHostController,
    mainSessionId: String?,
) {
    when (tab) {
        // nanoMuse: 教练保留一个页面，内部入口在日历和设置左侧。
        HomeTab.FEED -> io.github.nanomuse.ui.coach.CoachHeader(onOpenDrawer)
        HomeTab.FOCUS -> io.github.nanomuse.ui.focus.FocusHeader(onOpenDrawer)
        HomeTab.TODO -> io.github.nanomuse.ui.todo.TodoHeader(onOpenDrawer)
        HomeTab.MOSAIC -> Unit // 碎片头部和局部弹层由MosaicTab共同持有。
        HomeTab.GOALS -> MuseSecondaryTopBar(stringResource(R.string.nm_tab_goals), onBack) {
            PageMoreMenu { close ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.nm_routine_all)) },
                    onClick = { close(); navController.safeNavigate(Routes.SCHEDULED_TASKS) },
                )
            }
        }
        HomeTab.LIBRARY -> MuseSecondaryTopBar(stringResource(R.string.nm_tab_library), onBack) {
            PageMoreMenu { close ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.nm_library_menu_shared_folders)) },
                    onClick = { close(); navController.safeNavigate(Routes.SHARED_FOLDERS) },
                )
                if (mainSessionId != null && !MainChat.isDraftId(mainSessionId)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_menu_browse_chat_files)) },
                        onClick = { close(); navController.safeNavigate(Routes.chatFiles(mainSessionId)) },
                    )
                }
            }
        }
        HomeTab.IDEAS -> MuseSecondaryTopBar(stringResource(R.string.nm_tab_ideas), onBack)
        HomeTab.CHAT -> Unit
    }
}

/** A "…" in a secondary top bar; [items] gets a function that closes the menu. */
@Composable
private fun PageMoreMenu(items: @Composable androidx.compose.foundation.layout.ColumnScope.(close: () -> Unit) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        MuseHeaderAction(Icons.Outlined.MoreHoriz, stringResource(R.string.nm_more)) { isOpen = true }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) { items { isOpen = false } }
    }
}
