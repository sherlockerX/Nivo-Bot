package io.github.nanomuse.hands.vscreen

import com.openminis.app.sandbox.NativeOffloadRequest
import io.github.nanomuse.routines.ScheduledProcessIdentity
import java.security.SecureRandom

/** 宿主登记的命令级屏幕调用权限。 */
class ScreenCallScope(val environment: Map<String, String>, private val revoke: () -> Unit) : AutoCloseable {
    /** 命令结束后立即使所有继承令牌失效。 */
    override fun close() = revoke()
}

/** 屏幕调用的可信来源验证，身份读取可替换以验证进程边界。 */
internal class ScreenCallAuthorizer(private val belongsTo: (Int, Set<Int>) -> Boolean) {
    private data class Binding(val sessionId: String, val shellPid: Int?)
    private val active = mutableMapOf<String, Binding>()
    private val random = SecureRandom()

    /** 令牌每条命令更新，用户自定义环境不能覆盖宿主会话。 */
    @Synchronized
    fun register(sessionId: String, shellPid: Int?): ScreenCallScope {
        require(sessionId.isNotBlank()) { "SCREEN_CALL_UNTRUSTED" }
        revokeSession(sessionId)
        val token = ByteArray(32).also(random::nextBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        active[token] = Binding(sessionId, shellPid?.takeIf { it > 0 })
        val environment = mapOf(
            "MINIS_CHAT_SESSION_ID" to sessionId,
            "MINIS_SCREEN_SESSION_ID" to sessionId,
            "MINIS_SCREEN_TOKEN" to token,
        )
        return ScreenCallScope(environment) { synchronized(this) { active.remove(token) }; Unit }
    }

    /** 同时检查宿主记录、随机能力令牌、会话与内核对端进程树。 */
    @Synchronized
    fun requireSession(sessionId: String?, environment: Map<String, String>, peerPid: Int?): String {
        val binding = active[environment["MINIS_SCREEN_TOKEN"]]
        check(binding != null && peerPid != null && binding.shellPid != null &&
            binding.sessionId == sessionId && environment["MINIS_SCREEN_SESSION_ID"] == sessionId &&
            environment["MINIS_CHAT_SESSION_ID"] == sessionId &&
            belongsTo(peerPid, setOf(binding.shellPid))) { "SCREEN_CALL_UNTRUSTED" }
        return binding.sessionId
    }

    /** 停止Shell或关闭会话时撤销该会话的全部命令能力。 */
    @Synchronized
    fun revokeSession(sessionId: String) { active.entries.removeAll { it.value.sessionId == sessionId } }

    /** 宿主关闭所有执行进程时撤销全部能力。 */
    @Synchronized
    fun revokeAll() = active.clear()
}

/** 唯一可信的AI屏幕调用入口，不把来宾sessionId直接视作授权。 */
object ScreenCallRegistry {
    private val authorizer = ScreenCallAuthorizer(ScheduledProcessIdentity::belongsTo)

    /** 命令执行前由宿主登记真实Shell进程。 */
    fun register(sessionId: String, shellPid: Int?): ScreenCallScope = authorizer.register(sessionId, shellPid)

    /** 屏幕工具使用内核socket凭据验证调用所属会话。 */
    fun requireSession(request: NativeOffloadRequest): String =
        authorizer.requireSession(request.sessionId, request.env, request.peerPid)

    /** 会话生命周期结束或停止命令时撤销权限。 */
    fun revokeSession(sessionId: String) = authorizer.revokeSession(sessionId)

    /** 全部Shell关闭时撤销权限。 */
    fun revokeAll() = authorizer.revokeAll()
}

/** 旧特权CLI允许的执行目的地。 */
internal enum class ScreenLegacyRoute { VIRTUAL_SCREEN, UTILITY, REJECT }

/** 无副作用的旧CLI分类，默认拒绝未审核命令。 */
internal object ScreenLegacyAccess {
    /** 先判定语法是否有等价实现，避免未支持命令创建显示或被就绪错误掩盖。 */
    fun accessibility(group: String?, action: String?): Boolean = action in when (group) {
        "ui" -> setOf("screenshot", "dump", "find", "info", "node")
        "tap" -> setOf("xy", "node", "text", "id")
        "input" -> setOf("text", "clear", "key")
        "scroll" -> setOf("xy", "node")
        "gesture" -> setOf("swipe")
        "wait" -> setOf("appear", "disappear", "stable", "activity")
        else -> emptySet()
    }

    private val screenActions = mapOf(
        "input" to setOf("tap", "swipe", "key", "keyevent", "text"),
        "activity" to setOf("start", "top"),
    )
    private val utilities = mapOf(
        "package" to setOf("list", "info", "path"),
        "device" to setOf("info", "battery", "usage"),
    )
    private val safeKeys = mapOf(
        "BACK" to 4, "DPAD_UP" to 19, "DPAD_DOWN" to 20, "DPAD_LEFT" to 21,
        "DPAD_RIGHT" to 22, "DPAD_CENTER" to 23, "TAB" to 61, "ENTER" to 66,
        "DEL" to 67, "FORWARD_DEL" to 112,
    )

    /** 只有清单内的无UI只读工具继续使用既有特权实现。 */
    fun shizuku(group: String, action: String?): ScreenLegacyRoute = when {
        action in screenActions[group].orEmpty() -> ScreenLegacyRoute.VIRTUAL_SCREEN
        action in utilities[group].orEmpty() -> ScreenLegacyRoute.UTILITY
        else -> ScreenLegacyRoute.REJECT
    }

    /** 数值按键也受同一个白名单约束，避免名称别名绕过。 */
    fun keyCode(value: String): Int? {
        val code = value.toIntOrNull() ?: safeKeys[value.uppercase().removePrefix("KEYCODE_")]
        return code?.takeIf { it in safeKeys.values }
    }
}

/** 节点只能在当前所有者的本次观察中使用。 */
internal class ScreenNodeOwnership {
    private data class Observation(val snapshotId: String, val nodeIds: Set<String>)
    private val observations = linkedMapOf<String, Observation>()

    /** 新观察替换整个节点集合，旧标识不可复用。 */
    @Synchronized
    fun replace(sessionId: String, snapshotId: String, nodeIds: Set<String>) {
        observations.remove(sessionId)
        observations[sessionId] = Observation(snapshotId, nodeIds.toSet())
        while (observations.size > 8) observations.remove(observations.keys.first())
    }

    /** 同时验证会话、观察与节点三个维度。 */
    @Synchronized
    fun owns(sessionId: String, snapshotId: String, nodeId: String): Boolean =
        observations[sessionId]?.let { it.snapshotId == snapshotId && nodeId in it.nodeIds } == true

    /** 动作或停止后立即撤销节点。 */
    @Synchronized
    fun remove(sessionId: String) { observations.remove(sessionId) }
}
