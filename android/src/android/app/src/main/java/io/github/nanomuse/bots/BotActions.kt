package io.github.nanomuse.bots

import android.content.Context
import com.openminis.app.R
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.focus.FocusStore
import io.github.nanomuse.todo.TodoStore
import io.github.nanomuse.todo.TodoTask
import java.util.UUID
import kotlinx.serialization.Serializable
import org.json.JSONObject

/** 调用ID由本机生成。模型只能提议操作，不能授权或指定执行身份。 */
@Serializable
internal data class BotProposal(val id: String = UUID.randomUUID().toString(), val kind: String,
    val title: String, val minutes: Int = 0, val created: Long = System.currentTimeMillis()) {
    /** 白名单以外的类型和无效时长一律拒绝。 */
    fun valid() = title.isNotBlank() && title.length <= 180 && title.none { it.isISOControl() } && when (kind) {
        BotActions.TODO -> minutes == 0
        BotActions.FOCUS -> minutes in 1..180
        else -> false
    }
}

/** 前台受限操作，沿用待办和专注的事务、锁机校验与幂等操作ID。 */
internal object BotActions {
    const val TODO = "create_todo"
    const val FOCUS = "start_focus"
    const val DECLINED = "declined"
    const val UNVERIFIED = "unverified"
    val labels = mapOf(TODO to R.string.nm_bot_add_task, FOCUS to R.string.nm_bot_timer)
    private val title = AgentToolParam("string", "Short action title in the user language, up to 180 characters")
    private val actions = listOf(
        AgentToolDefinition(TODO, "Propose one new task for user approval. Never imply completion.",
            mapOf("title" to title), listOf("title")),
        AgentToolDefinition(FOCUS, "Propose a normal focus timer for user approval. No phone lock.",
            mapOf("title" to title, "minutes" to AgentToolParam("integer", "1 to 180 minutes")), listOf("title", "minutes")),
    )

    /** 仅显式授权的交互式请求附带工具。 */
    fun definitions(spec: BotSpec, interactive: Boolean) = actions.filter { interactive && it.name in spec.permissions }

    /** 不信任模型回传的名字、类型和多余字段，禁止从普通回答解析动作。 */
    fun proposal(name: String, args: JSONObject, allowed: List<AgentToolDefinition>): BotProposal? {
        val action = allowed.singleOrNull { it.name == name } ?: return null
        if (args.keys().asSequence().toSet() != action.required.toSet()) return null
        val title = args.opt("title") as? String ?: return null
        val duration = if (name == FOCUS) args.opt("minutes") as? Int ?: return null else 0
        return BotProposal(kind = name, title = title.trim(), minutes = duration).takeIf { it.valid() }
    }

    /** 不发送业务记录标识；旧提议没有回执时不能假设执行成功。 */
    fun report(turn: BotTurn, receipts: Map<String, String>): String = buildString {
        for (action in turn.actions) {
            val status = when (receipts[action.id]) {
                null -> "unconfirmed"
                DECLINED -> DECLINED
                UNVERIFIED -> "outcome unknown; ask user to check, do not repeat"
                else -> "executed"
            }
            val title = JSONObject.quote(action.title)
            val duration = if (action.kind == FOCUS) " (" + action.minutes + " min)" else ""
            append("\nLocal decision: " + action.kind + " " + title + duration + " = " + status)
        }
    }

    /** 先在本机确认并登记操作号，再把操作交给对应业务层。 */
    suspend fun execute(context: Context, store: BotStore, bot: String, thread: String, project: String, action: BotProposal) {
        val account = AccountData.captureOperation()
        store.decide(bot, thread, project, action, approve = true)
        val key = "bot:" + action.id
        val result = when (action.kind) {
            TODO -> {
                val tasks = TodoStore.get(context)
                account.requireCurrent()
                tasks.saveTask(TodoTask(title = action.title), key).id
            }
            FOCUS -> {
                val focus = FocusStore.get(context)
                account.requireCurrent()
                focus.command("start", key, title = action.title, minutes = action.minutes,
                    authorize = { account.requireCurrent() }).id
            }
            else -> error("unavailable")
        }
        store.recordResult(thread, action.id, result)
    }
}
