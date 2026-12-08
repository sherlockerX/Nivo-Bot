package io.github.nanomuse.hands.vscreen.platform

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import java.util.concurrent.TimeUnit

/**
 * 读取系统任务归属并执行有限启动操作。
 * rootTasks字段兼容逻辑参考agent-vscreen的VScreenDisplayService.kt:1379-1408,1525-1530。
 * 上游Copyright (c) 2026 kilolonion，MIT许可，完整许可见NOTICE。
 */
internal class PrivilegedTasks {
    /** 任务仅供服务内部核验，不把主屏任务内容传给宿主。 */
    private data class Task(val displayId: Int, val taskId: Int, val top: ComponentName?, val isVisible: Boolean)

    private val activityTasks: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            ?: throw ScreenFailure("TASK_QUERY_UNAVAILABLE")
    }

    /** 返回指定副屏顶层可见任务；空屏也是可确认的观察结果。 */
    fun top(displayId: Int): TopInfo {
        if (displayId <= 0) throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
        val task = tasks().firstOrNull { it.displayId == displayId && it.isVisible }
        return TopInfo(task?.taskId ?: -1, task?.top, displayId)
    }

    /** 主屏同包占用仅形成拒绝信号，不产生主屏内容响应。 */
    fun checkUserConflict(packageName: String) {
        if (tasks().any { it.displayId == 0 && it.isVisible && it.top?.packageName == packageName }) {
            throw ScreenFailure("APP_WITH_USER")
        }
    }

    /** 启动前后都核验目标显示，不用默认显示回退，也不杀死任何应用进程。 */
    fun launch(displayId: Int, component: ComponentName, uri: Uri?, userId: Int, isLive: () -> Unit): TopInfo {
        if (displayId <= 0) throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
        validateComponent(component)
        validateUri(uri)
        checkUserConflict(component.packageName)
        isLive()
        // 启动只等待系统受理，再核验真实任务落点；首帧渲染交给下一次观察，避免冷启动耗尽输入租约。
        val argv = mutableListOf("/system/bin/am", "start", "--user", userId.toString(),
            "--display", displayId.toString(), "--windowingMode", "1", "-f", "0x18000000",
            "-n", component.flattenToString())
        if (uri != null) argv.addAll(listOf("-a", "android.intent.action.VIEW", "-d", uri.toString()))
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        val output = StringBuilder()
        val reader = Thread({
            runCatching { process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line -> synchronized(output) {
                    if (output.length < 16_384) output.append(line.take(2048)).append('\n')
                } }
            } }
        }, "nivo-vscreen-launch").apply { isDaemon = true; start() }
        try {
            while (!process.waitFor(20, TimeUnit.MILLISECONDS)) isLive()
            isLive()
            reader.join(100)
            val text = synchronized(output) { output.toString() }
            if (process.exitValue() != 0 || text.contains("Error:") || text.contains("Status: error")) {
                throw ScreenFailure("UNSUPPORTED_APP")
            }
            val started = SystemClock.elapsedRealtime()
            do {
                isLive()
                checkUserConflict(component.packageName)
                val current = top(displayId)
                if (current.packageName == component.packageName) return current
                Thread.sleep(30)
            } while (SystemClock.elapsedRealtime() - started < 1_500)
            throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
        } catch (failure: Throwable) {
            // am已经启动后无法证明没有产生副作用，后置争用不能伪装成可重试的前置拒绝。
            throw ScreenFailure("ACTION_STATUS_UNKNOWN", cause = failure)
        } finally {
            if (process.isAlive) process.destroyForcibly()
            runCatching { process.inputStream.close() }
            reader.join(100)
        }
    }

    private fun validateComponent(component: ComponentName) {
        val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
        val classPattern = Regex("[A-Za-z_$][A-Za-z0-9_.$]*")
        if (!packagePattern.matches(component.packageName) || !classPattern.matches(component.className)) {
            throw ScreenFailure("INVALID_COMPONENT")
        }
    }

    private fun validateUri(uri: Uri?) {
        if (uri == null) return
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null || uri.toString().length > 8_192) {
            throw ScreenFailure("UNSUPPORTED_INTENT")
        }
    }

    private fun tasks(): List<Task> {
        val raw = runCatching { activityTasks.javaClass.getMethod("getAllRootTaskInfos").invoke(activityTasks) }
            .getOrElse { activityTasks.javaClass.getMethod("getAllStackInfos").invoke(activityTasks) }
        val rows = raw as? List<*> ?: throw ScreenFailure("TASK_QUERY_UNAVAILABLE")
        return rows.filterNotNull().map { row ->
            val displayId = field(row, "displayId") as? Int ?: throw ScreenFailure("TASK_QUERY_UNAVAILABLE")
            val children = (field(row, "childTaskIds") ?: field(row, "taskIds")) as? IntArray
            val taskId = children?.lastOrNull() ?: (field(row, "taskId") as? Int ?: -1)
            val visible = field(row, "visible") as? Boolean ?: throw ScreenFailure("TASK_QUERY_UNAVAILABLE")
            Task(displayId, taskId, field(row, "topActivity") as? ComponentName, visible)
        }
    }

    private fun field(target: Any, name: String): Any? =
        runCatching { target.javaClass.getField(name).get(target) }.getOrNull()
}
