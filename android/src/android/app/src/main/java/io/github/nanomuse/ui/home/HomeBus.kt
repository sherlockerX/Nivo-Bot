package io.github.nanomuse.ui.home

import androidx.navigation.NavController
import androidx.lifecycle.Lifecycle
import com.openminis.app.ui.navigation.Routes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import io.github.nanomuse.ui.focus.FocusReflectionRequest

/** Route of the full OpenMinis session list when opened from the drawer's archive glyph. */
const val ROUTE_ALL_CHATS = "nanomuse/all_chats"

/** 宽屏记录页面独立入栈，日常聊天仍由原有双栏承载。 */
const val ROUTE_HOME_TAB = "nanomuse/views/{tab}"

/** 仅从枚举生成站内路由，不接受外部传入任意导航地址。 */
fun homeTabRoute(tab: HomeTab): String = "nanomuse/views/${tab.name}"

/**
 * Requests to the home shell from places that cannot see it (a card inside a chat message, an
 * idea sheet, the all-chats screen that sits above the shell on the back stack). The last
 * request is replayed so a shell that is only recomposed after the sender pops still gets it;
 * the shell clears the replay once handled.
 */
object HomeBus {
    sealed class Request {
        data class ShowTab(val tab: HomeTab) : Request()
        /** 指定原文定位时沿用同一聊天并保存返回教练的来源。 */
        data class ShowSession(val sessionId: String, val messageId: String? = null,
            val returnToCoach: Boolean = false) : Request()
        /** Show the main chat with [text] typed into the composer and the keyboard up. */
        data class PrefillComposer(val text: String) : Request()
    }

    private val _requests = MutableSharedFlow<Request>(replay = 1, extraBufferCapacity = 8)
    val requests: SharedFlow<Request> = _requests
    private val _focusReflection = MutableStateFlow<FocusReflectionRequest?>(null)
    val focusReflection: StateFlow<FocusReflectionRequest?> = _focusReflection

    /** 心得请求独立保留，普通切换标签不会覆盖尚未消费的跨窗口点击。 */
    fun showFocusReflection(request: FocusReflectionRequest) {
        _focusReflection.compareAndSet(null, request)
    }

    /** 导航成功或拒绝后只消费本次请求，页面返回时不会再次弹出。 */
    fun handledFocusReflection(request: FocusReflectionRequest) {
        _focusReflection.compareAndSet(request, null)
    }

    fun showTab(tab: HomeTab) { _requests.tryEmit(Request.ShowTab(tab)) }

    /** 发送会话导航及可选原文定位，不复制历史消息。 */
    fun showSession(sessionId: String, messageId: String? = null, returnToCoach: Boolean = false) {
        _requests.tryEmit(Request.ShowSession(sessionId, messageId, returnToCoach))
    }

    fun prefillComposer(text: String) { _requests.tryEmit(Request.PrefillComposer(text)) }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun handled() { _requests.resetReplayCache() }
}

/**
 * Whether the home shell is what `Routes.SESSION_LIST` renders right now (compact windows), and
 * the one way to open a chat while it is.
 *
 * Every "open this session" entry point — a notification, the tool capsule, Hands bringing the
 * app back after a run — lands in upstream code that pushes `chat/{sessionId}` on the back
 * stack. On a phone that is the OpenMinis chat screen sitting on top of the shell: no Muse
 * header, no tabs, the old look. [openSession] takes those requests to the shell instead.
 */
object HomeShell {
    /** Set by AppNavigation from the window size class; read from MainActivity's warm-start path. */
    @Volatile var active: Boolean = false

    /** 等返回动画结束，让上层页面的快捷跳转不会被Navigation静默丢弃。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitResumed(nav: NavController) {
        nav.currentBackStackEntryFlow.flatMapLatest { it.lifecycle.currentStateFlow }
            .first { it.isAtLeast(Lifecycle.State.RESUMED) }
    }

    /**
     * Shows [sessionId] inside the shell — pops back to it if something sits on top, or mounts
     * it when the graph started elsewhere — and returns true. Returns false in wide windows,
     * where the caller keeps the upstream list/detail route.
     */
    fun openSession(nav: NavController, sessionId: String, messageId: String? = null,
        returnToCoach: Boolean = false): Boolean {
        if (!active) return false
        val shellRoute = Routes.SESSION_LIST
        val onStack = try {
            nav.getBackStackEntry(shellRoute); true
        } catch (_: IllegalArgumentException) {
            false
        }
        if (onStack) {
            nav.popBackStack(shellRoute, inclusive = false) // no-op when the shell is already on top
        } else {
            nav.navigate(shellRoute) { popUpTo(nav.graph.startDestinationId) { inclusive = true } }
        }
        HomeBus.showSession(sessionId, messageId, returnToCoach)
        return true
    }

    /** 窄屏回到主页标签，宽屏挂载独立记录页，均提供实际可消费的导航目标。 */
    fun openTab(nav: NavController, tab: HomeTab): Boolean {
        HomeBus.showTab(tab)
        if (!active) {
            val hasStandalonePage = runCatching { nav.getBackStackEntry(ROUTE_HOME_TAB) }.isSuccess
            nav.navigate(homeTabRoute(tab)) {
                if (hasStandalonePage) popUpTo(ROUTE_HOME_TAB) { inclusive = false }
                launchSingleTop = true
            }
            return true
        }
        val shellRoute = Routes.SESSION_LIST
        val onStack = try {
            nav.getBackStackEntry(shellRoute); true
        } catch (_: IllegalArgumentException) {
            false
        }
        if (onStack) {
            nav.popBackStack(shellRoute, inclusive = false)
        } else {
            nav.navigate(shellRoute) { popUpTo(nav.graph.startDestinationId) { inclusive = true } }
        }
        return true
    }

    /**
     * Back to the main chat with [text] in the composer — Devices' "Ask this device" puts
     * "@Mac " there so the next message runs on that device (contract C7, rule 8). Returns
     * false in wide windows, where there is no shell to come back to.
     */
    fun prefill(nav: NavController, text: String): Boolean {
        if (!active) return false
        val shellRoute = Routes.SESSION_LIST
        val onStack = try {
            nav.getBackStackEntry(shellRoute); true
        } catch (_: IllegalArgumentException) {
            false
        }
        if (onStack) {
            nav.popBackStack(shellRoute, inclusive = false)
        } else {
            nav.navigate(shellRoute) { popUpTo(nav.graph.startDestinationId) { inclusive = true } }
        }
        HomeBus.prefillComposer(text)
        return true
    }
}
