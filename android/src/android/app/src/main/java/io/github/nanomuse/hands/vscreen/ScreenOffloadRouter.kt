package io.github.nanomuse.hands.vscreen

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import com.openminis.app.sandbox.offload.OffloadArgs
import com.openminis.app.sandbox.offload.OffloadOutput
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.account.AccountOperation
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** 将旧屏幕CLI适配到唯一副屏，未支持的动作只能明确失败。 */
object ScreenOffloadRouter {
    private const val UNSUPPORTED = "ACTION_UNSUPPORTED_ON_VIRTUAL_DISPLAY"
    private val routeLock = Any()
    private val nodeOwnership = ScreenNodeOwnership()
    private val observations = linkedMapOf<String, NodeFrame>()
    private val flags = setOf("long", "double", "clear", "append", "inline", "b", "contains",
        "clickable", "editable", "scrollable", "checked", "enabled", "visible-only", "children", "ancestors")

    private data class NodeRecord(val id: String, val bounds: Rect, val fields: JSONObject) {
        fun text(): String = fields.optString("text")
        fun isEditable(): Boolean = fields.optBoolean("editable")
    }

    private data class NodeFrame(
        val snapshotId: String, val width: Int, val height: Int, val packageName: String?,
        val nodes: List<NodeRecord>,
    )

    /** 原a11y命令只允许经过本路由访问副屏。 */
    fun accessibility(context: Context, request: NativeOffloadRequest): NativeOffloadResult {
        val account = AccountData.captureOperation()
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = flags)
        return execute(args) {
            account.requireCurrent()
            check(ScreenLegacyAccess.accessibility(args.positional.firstOrNull(), args.positional.getOrNull(1))) { UNSUPPORTED }
            val owner = ScreenCallRegistry.requireSession(request)
            val controller = ScreenRuntime.forTool(context, request)
            when (args.positional.firstOrNull()) {
                "ui" -> ui(context, request, controller, owner, args, account)
                "tap" -> tap(request, controller, owner, args)
                "input" -> input(request, controller, owner, args)
                "scroll" -> scroll(request, controller, owner, args)
                "gesture" -> gesture(request, controller, owner, args)
                "wait" -> waitFor(request, controller, owner, args)
                else -> error(UNSUPPORTED)
            }
        }
    }

    /** Shizuku的输入与启动语法也必须经过同一控制器。 */
    fun shizuku(context: Context, request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = flags)
        return execute(args) {
            val owner = ScreenCallRegistry.requireSession(request)
            val controller = ScreenRuntime.forTool(context, request)
            when (args.positional.take(2)) {
                listOf("activity", "start") -> startActivity(controller, owner, args)
                listOf("activity", "top") -> frameJson(observe(request, controller, owner))
                listOf("input", "tap") -> tapAt(request, controller, owner, number(args, 2), number(args, 3), args)
                listOf("input", "swipe") -> swipe(request, controller, owner, args)
                listOf("input", "key"), listOf("input", "keyevent") -> key(request, controller, owner, required(args, 2))
                listOf("input", "text") -> {
                    validate(request, controller, owner)
                    controller.typeText(required(args, 2))
                    invalidate(owner)
                    JSONObject().put("action", "setText")
                }
                else -> error(UNSUPPORTED)
            }
        }
    }

    /** 外链和应用界面打开继承副屏策略，失败不会调用主屏startActivity。 */
    fun open(context: Context, request: NativeOffloadRequest, intent: Intent): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        return execute(args) {
            val owner = ScreenCallRegistry.requireSession(request)
            ScreenRuntime.forTool(context, request).openIntent(intent)
            invalidate(owner)
            JSONObject().put("opened", true).put("target", "virtual_display")
        }
    }

    /** 对拒绝或未实现命令使用与旧工具兼容的结构化回执。 */
    fun unsupported(request: NativeOffloadRequest): NativeOffloadResult = failure(
        OffloadArgs(request.argv.drop(1)), UNSUPPORTED,
        "Use the virtual-screen commands, or ask the user to perform this action manually. Privileged exec is unavailable.",
    )

    private fun execute(args: OffloadArgs, operation: () -> JSONObject): NativeOffloadResult =
        synchronized(routeLock) {
            try {
                val body = JSONObject().put("ok", true).put("data", operation())
                NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(), args) + "\n")
            } catch (problem: Exception) {
                val message = problem.message ?: "VIRTUAL_SCREEN_FAILED"
                val code = message.substringBefore(':').takeIf { it.matches(Regex("[A-Z][A-Z_0-9]+")) }
                    ?: if (problem is io.github.nanomuse.focus.lock.FocusLockedException) "focus_locked" else "VIRTUAL_SCREEN_FAILED"
                failure(args, code, message)
            }
        }

    private fun failure(args: OffloadArgs, code: String, message: String): NativeOffloadResult {
        val body = JSONObject().put("ok", false)
            .put("error", JSONObject().put("code", code).put("message", message))
        return NativeOffloadResult(1, OffloadOutput.formatBody(body.toString(), args) + "\n")
    }

    private fun ui(context: Context, request: NativeOffloadRequest, controller: VirtualScreenController,
        owner: String, args: OffloadArgs, account: AccountOperation): JSONObject = when (args.positional.getOrNull(1)) {
        "screenshot" -> screenshot(context, request, controller, owner, args, account)
        "info" -> frameJson(observe(request, controller, owner))
        "dump" -> nodeResult(observe(request, controller, owner, nodes = true), args, filtered = false)
        "find" -> nodeResult(observe(request, controller, owner, nodes = true), args, filtered = true)
        "node" -> {
            check(!args.hasFlag("children", "ancestors")) { UNSUPPORTED }
            node(request, controller, owner, required(args, 2)).fields
        }
        else -> error(UNSUPPORTED)
    }

    private fun observe(request: NativeOffloadRequest, controller: VirtualScreenController,
        owner: String, nodes: Boolean = false): NodeFrame {
        ScreenCallRegistry.requireSession(request)
        val observation = controller.observe()
        return try { remember(controller, owner, observation, nodes) } finally { observation.bitmap.recycle() }
    }

    private fun remember(controller: VirtualScreenController, owner: String,
        observation: ScreenObservation, nodes: Boolean): NodeFrame {
        val records = if (nodes) readNodes(controller.roots(), observation.snapshotId) else emptyList()
        controller.validateObservation(observation.snapshotId)
        val frame = NodeFrame(observation.snapshotId, observation.width, observation.height, observation.packageName, records)
        observations.remove(owner)
        observations[owner] = frame
        while (observations.size > 8) observations.remove(observations.keys.first())
        nodeOwnership.replace(owner, observation.snapshotId, records.map { it.id }.toSet())
        return frame
    }

    @Suppress("DEPRECATION") // 兼容仍要求显式回收节点的Android实现。
    private fun readNodes(roots: List<AccessibilityNodeInfo>, snapshotId: String): List<NodeRecord> {
        val records = mutableListOf<NodeRecord>()
        val pending = java.util.ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        roots.forEach { pending.add(it to 0) }
        var visited = 0
        try {
            while (pending.isNotEmpty() && records.size < 800 && visited++ < 2_000) {
                val (current, depth) = pending.removeFirst()
                try {
                    if (current.isVisibleToUser) records += record(current, "$snapshotId:${records.size}", depth)
                    if (depth < 30) repeat(minOf(current.childCount, 800 - pending.size)) { index ->
                        current.getChild(index)?.let { pending.add(it to depth + 1) }
                    }
                } finally { current.recycle() }
            }
        } finally { pending.forEach { it.first.recycle() } }
        return records
    }

    private fun record(node: AccessibilityNodeInfo, id: String, depth: Int): NodeRecord {
        val bounds = Rect().also(node::getBoundsInScreen)
        val fields = JSONObject().put("nodeId", id).put("text", node.text?.toString().orEmpty())
            .put("contentDesc", node.contentDescription?.toString().orEmpty())
            .put("resourceId", node.viewIdResourceName.orEmpty()).put("className", node.className?.toString().orEmpty())
            .put("packageName", node.packageName?.toString().orEmpty()).put("clickable", node.isClickable)
            .put("editable", node.isEditable).put("scrollable", node.isScrollable).put("checked", node.isChecked)
            .put("enabled", node.isEnabled).put("focused", node.isFocused).put("depth", depth)
            .put("bounds", JSONObject().put("left", bounds.left).put("top", bounds.top)
                .put("right", bounds.right).put("bottom", bounds.bottom))
            .put("center", JSONObject().put("x", bounds.centerX()).put("y", bounds.centerY()))
        return NodeRecord(id, bounds, fields)
    }

    private fun frameJson(frame: NodeFrame): JSONObject = JSONObject().put("snapshotId", frame.snapshotId)
        .put("width", frame.width).put("height", frame.height).put("packageName", frame.packageName)
        .put("target", "virtual_display")

    private fun nodeResult(frame: NodeFrame, args: OffloadArgs, filtered: Boolean): JSONObject {
        var records = frame.nodes.filter { it.fields.optInt("depth") <= (args.getInt("depth") ?: 30) }
        if (filtered) records = records.filter { matches(it, args) }
        args.getInt("index")?.let { records = listOfNotNull(records.getOrNull(it)) }
        val values = JSONArray(records.take((args.getInt("limit") ?: 800).coerceIn(1, 800)).map { it.fields })
        return frameJson(frame).put("count", values.length()).put(if (filtered) "data" else "nodes", values)
    }

    private fun matches(node: NodeRecord, args: OffloadArgs): Boolean {
        val exact = mapOf("text" to "text", "desc" to "contentDesc", "id" to "resourceId", "class" to "className", "package" to "packageName")
        if (exact.any { (flag, field) -> args.get(flag)?.let { it != node.fields.optString(field) } == true }) return false
        val contains = mapOf("text-contains" to "text", "desc-contains" to "contentDesc")
        if (contains.any { (flag, field) -> args.get(flag)?.let { !node.fields.optString(field).contains(it) } == true }) return false
        return listOf("clickable", "editable", "scrollable", "checked", "enabled")
            .none { args.hasFlag(it) && !node.fields.optBoolean(it) }
    }

    private fun screenshot(context: Context, request: NativeOffloadRequest, controller: VirtualScreenController,
        owner: String, args: OffloadArgs, account: AccountOperation): JSONObject {
        check(args.get("display") == null && !args.hasFlag("display")) { UNSUPPORTED }
        val scale = (args.getDouble("scale") ?: 0.5).also { require(it.isFinite() && it in 0.05..1.0) { "INVALID_SCALE" } }
        account.requireCurrent()
        ScreenCallRegistry.requireSession(request)
        val observation = controller.observe()
        var scaled: Bitmap? = null
        try {
            val frame = remember(controller, owner, observation, nodes = false)
            val image = if (scale == 1.0) observation.bitmap else Bitmap.createScaledBitmap(observation.bitmap,
                (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
                .also { if (it !== observation.bitmap) scaled = it }
            val bytes = ByteArrayOutputStream().use { output ->
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output)) { "SCREENSHOT_FAILED" }; output.toByteArray()
            }
            val result = frameJson(frame).put("originalWidth", frame.width).put("originalHeight", frame.height)
                .put("scaledWidth", image.width).put("scaledHeight", image.height).put("scale", scale).put("sizeBytes", bytes.size)
            if (args.hasFlag("inline", "b")) {
                val encoded = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                return account.files {
                    check(ScreenCallRegistry.requireSession(request) == owner) { "SCREEN_CALL_UNTRUSTED" }
                    result.put("encoding", "png+base64").put("base64", encoded)
                }
            }
            val file = ScreenCaptureStore.write(context.filesDir, owner, bytes, account) {
                check(ScreenCallRegistry.requireSession(request) == owner) { "SCREEN_CALL_UNTRUSTED" }
            }
            return result.put("path", "/var/minis/offloads/vscreen/${file.name}")
        } finally { scaled?.recycle(); observation.bitmap.recycle() }
    }

    private fun validate(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String): NodeFrame {
        ScreenCallRegistry.requireSession(request)
        val frame = observations[owner] ?: error("REREAD_REQUIRED")
        controller.validateObservation(frame.snapshotId)
        return frame
    }

    private fun node(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, id: String): NodeRecord {
        val frame = validate(request, controller, owner)
        check(nodeOwnership.owns(owner, frame.snapshotId, id)) { "STALE_NODE" }
        return frame.nodes.firstOrNull { it.id == id } ?: error("STALE_NODE")
    }

    private fun invalidate(owner: String) { observations.remove(owner); nodeOwnership.remove(owner) }

    private fun tap(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        if (args.positional.getOrNull(1) == "xy") return tapAt(request, controller, owner, number(args, 2), number(args, 3), args)
        val target = when (args.positional.getOrNull(1)) {
            "node" -> node(request, controller, owner, required(args, 2))
            "text", "id" -> findTarget(observe(request, controller, owner, nodes = true), args)
            else -> error(UNSUPPORTED)
        }
        return tapAt(request, controller, owner, target.bounds.centerX(), target.bounds.centerY(), args)
    }

    private fun findTarget(frame: NodeFrame, args: OffloadArgs): NodeRecord {
        val value = required(args, 2)
        val records = if (args.positional[1] == "id") frame.nodes.filter { it.fields.optString("resourceId") == value }
        else frame.nodes.filter {
            val text = it.text(); val description = it.fields.optString("contentDesc")
            if (args.hasFlag("contains")) text.contains(value) || description.contains(value) else text == value || description == value
        }
        return records.getOrNull(args.getInt("index") ?: 0) ?: error("NODE_NOT_FOUND")
    }

    private fun tapAt(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String,
        x: Int, y: Int, args: OffloadArgs): JSONObject {
        // 双击只派发一个连续动作，中间不插入截图；长按或自定义时长不能与双击混用。
        ScreenTapCommand(isDouble = args.hasFlag("double"), isLong = args.hasFlag("long"),
            durationValue = args.get("duration"), hasDuration = args.get("duration") != null || args.hasFlag("duration"))
            .execute(singleTap = { duration ->
                validate(request, controller, owner)
                controller.tap(x, y, duration)
            }, doubleTap = {
                validate(request, controller, owner)
                controller.doubleTap(x, y)
            })
        invalidate(owner)
        return JSONObject().put("action", "tap").put("x", x).put("y", y)
    }

    private fun input(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        val action = args.positional.getOrNull(1)
        if (action == "key") return key(request, controller, owner, required(args, 2))
        check(action == "text" || action == "clear") { UNSUPPORTED }
        val frame = validate(request, controller, owner)
        val target = args.get("node")?.let { node(request, controller, owner, it) }
            ?: frame.nodes.firstOrNull { it.isEditable() && it.fields.optBoolean("focused") }
        var text = if (action == "clear") "" else required(args, 2)
        if (args.hasFlag("append")) text = (target ?: error("REREAD_REQUIRED")).text() + text
        if (args.get("node") != null) {
            check(target?.isEditable() == true) { "INPUT_FIELD_REQUIRED" }
            controller.tap(target.bounds.centerX(), target.bounds.centerY())
            invalidate(owner)
            val focused = observe(request, controller, owner, nodes = true).nodes
                .firstOrNull { it.isEditable() && it.fields.optBoolean("focused") }
            // 聚焦后的节点必须仍是所请求的输入框，不能把文字写入同页另一个字段。
            check(focused != null && sameTarget(target, focused)) { "INPUT_FIELD_REQUIRED" }
        }
        validate(request, controller, owner)
        controller.typeText(text)
        invalidate(owner)
        return JSONObject().put("action", "setText").put("characters", text.length)
    }

    private fun sameTarget(before: NodeRecord, after: NodeRecord): Boolean = before.bounds == after.bounds &&
        listOf("resourceId", "className", "packageName").all { before.fields.optString(it) == after.fields.optString(it) }

    private fun key(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, value: String): JSONObject {
        val code = ScreenLegacyAccess.keyCode(value) ?: error(UNSUPPORTED)
        validate(request, controller, owner)
        controller.key(code)
        invalidate(owner)
        return JSONObject().put("key", value)
    }

    private fun gesture(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        check(args.positional.getOrNull(1) == "swipe") { UNSUPPORTED }
        return swipe(request, controller, owner, args)
    }

    private fun swipe(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        validate(request, controller, owner)
        val duration = args.getLong("duration") ?: args.positional.getOrNull(6)?.toLongOrNull() ?: 350
        controller.swipe(number(args, 2), number(args, 3), number(args, 4), number(args, 5), duration)
        invalidate(owner)
        return JSONObject().put("action", "swipe")
    }

    private fun scroll(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        check(args.positional.getOrNull(1) in setOf("node", "xy")) { UNSUPPORTED }
        val frame = validate(request, controller, owner)
        val bounds = if (args.positional[1] == "node") node(request, controller, owner, required(args, 2)).bounds
            else Rect(0, 0, frame.width, frame.height)
        val startX = if (args.positional[1] == "xy") number(args, 2) else bounds.centerX()
        val startY = if (args.positional[1] == "xy") number(args, 3) else bounds.centerY()
        val direction = args.get("direction") ?: "down"
        val distance = args.getInt("distance") ?: minOf(bounds.width(), bounds.height()) / 3
        require(distance > 0) { "INVALID_DISTANCE" }
        val delta = when (direction) { "down" -> 0 to -distance; "up" -> 0 to distance
            "right" -> -distance to 0; "left" -> distance to 0; else -> error("INVALID_DIRECTION") }
        val times = args.getInt("times") ?: 1
        require(times in 1..10) { "INVALID_REPEAT_COUNT" }
        repeat(times) { index ->
            if (index > 0) observe(request, controller, owner)
            validate(request, controller, owner)
            controller.swipe(startX, startY, (startX + delta.first).coerceIn(bounds.left, bounds.right - 1),
                (startY + delta.second).coerceIn(bounds.top, bounds.bottom - 1), args.getLong("duration") ?: 350)
            invalidate(owner)
        }
        return JSONObject().put("scrolled", times).put("direction", direction)
    }

    private fun waitFor(request: NativeOffloadRequest, controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        val mode = args.positional.getOrNull(1)
        check(mode in setOf("appear", "disappear", "activity", "stable")) { UNSUPPORTED }
        val timeout = args.getLong("timeout") ?: 5_000
        require(timeout in 1..15_000) { "INVALID_TIMEOUT" }
        val deadline = System.nanoTime() + timeout * 1_000_000
        var previous: String? = null
        var stableSince = System.nanoTime()
        do {
            val frame = observe(request, controller, owner, nodes = mode != "activity")
            val matching = frame.nodes.filter { matches(it, args) }
            val signature = frame.nodes.joinToString { it.fields.toString().replace(it.id, "") }
            if (signature != previous) { previous = signature; stableSince = System.nanoTime() }
            val satisfied = when (mode) {
                "appear" -> matching.isNotEmpty()
                "disappear" -> matching.isEmpty()
                "activity" -> frame.packageName == (args.get("package") ?: args.positional.getOrNull(2))
                else -> System.nanoTime() - stableSince >= 500_000_000
            }
            if (satisfied) return frameJson(frame).put("satisfied", true)
            Thread.sleep(150)
        } while (System.nanoTime() < deadline)
        error("WAIT_TIMEOUT")
    }

    private fun startActivity(controller: VirtualScreenController, owner: String, args: OffloadArgs): JSONObject {
        check(args.get("component", "c", "user", "extra-string", "extra-int", "extra-bool") == null) { UNSUPPORTED }
        val data = args.get("data", "d")
        val action = args.get("action", "a")
        if (data != null) {
            check(action == null || action == Intent.ACTION_VIEW) { UNSUPPORTED }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(data))
            args.get("package", "p")?.let(intent::setPackage)
            controller.openIntent(intent)
        } else {
            check(action == null || action == Intent.ACTION_MAIN) { UNSUPPORTED }
            controller.openApp(args.get("package", "p") ?: args.positional.getOrNull(2) ?: error("PACKAGE_REQUIRED"))
        }
        invalidate(owner)
        return JSONObject().put("status", "started").put("target", "virtual_display")
    }

    private fun required(args: OffloadArgs, index: Int): String = args.positional.getOrNull(index) ?: error("INVALID_ARGS")
    private fun number(args: OffloadArgs, index: Int): Int = required(args, index).toIntOrNull() ?: error("INVALID_COORDINATE")
}
