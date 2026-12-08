package io.github.nanomuse.hands.task

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** 持久检查点中的摘要与原文指纹。 */
data class CheckpointSummary(val summary: String, val sha256: String) {
    companion object {
        private val SECRET_FIELD = Regex(
            "(?i)passw\\w*|secret|token|api.?key|authorization|验证码|密码|口令|密钥|银行卡|卡号|cvv|pin\\b",
        )
        private val CONTACT = Regex("(?i)https?://\\S+|[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}|\\+?\\d[\\d -]{4,}\\d")
        private val QUOTED = Regex("\"[^\"]*\"|'[^']*'|“[^”]*”|「[^」]*」")

        /** 遮盖常见敏感字段；摘要仍属于当前账号数据，不能视为匿名数据。 */
        fun create(text: String): CheckpointSummary {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            val summary = if (SECRET_FIELD.containsMatchIn(text)) "[sensitive content omitted]"
                else QUOTED.replace(CONTACT.replace(text, "[redacted]"), "[quoted content omitted]")
                    .replace(Regex("\\s+"), " ").trim().take(240)
            return CheckpointSummary(summary, digest)
        }
    }
}

/** 只供回看的版本化任务摘要，不包含可恢复的副屏lease。 */
data class RunCheckpoint(
    val runId: String,
    val sessionId: String,
    val goal: CheckpointSummary,
    val step: Int,
    val status: String,
    val terminal: Boolean,
    val subgoals: List<CheckpointSummary>,
    val checkpoints: List<CheckpointSummary>,
    val evidence: List<CheckpointSummary>,
    val clarifications: List<CheckpointSummary>,
    val elapsedMillis: Long,
    val updatedAtMillis: Long,
) {
    /** 历史摘要永远不能作为恢复输入控制的授权。 */
    val canResume: Boolean get() = false

    /** 进程重启后未结束任务只显示interrupted，不重建lease或恢复动作。 */
    fun afterRestart(): RunCheckpoint = if (terminal) this else copy(status = "interrupted", terminal = true)

    companion object {
        /** 从当前内存进度生成可持久保存的摘要。 */
        fun create(
            runId: String,
            sessionId: String,
            progress: RunProgress,
            status: String,
            terminal: Boolean,
            evidence: List<String>,
            nowElapsed: Long,
            nowMillis: Long,
        ): RunCheckpoint {
            require(RunCheckpointStore.isRunId(runId))
            progress.remainingMillis(nowElapsed)
            return RunCheckpoint(runId, sessionId, CheckpointSummary.create(progress.goal), progress.steps,
                status, terminal, progress.subgoals.map(CheckpointSummary::create),
                progress.checkpoints.map(CheckpointSummary::create), evidence.take(8).map(CheckpointSummary::create),
                progress.clarifications.map(CheckpointSummary::create), nowElapsed - progress.startedAtElapsed, nowMillis)
        }
    }
}

/** 原子写入摘要，读取时只允许展示，永不签发新的控制权。 */
object RunCheckpointStore {
    private const val VERSION = 1
    private const val MAX_BYTES = 64_000L

    /** 持久保存当前摘要。 */
    @Synchronized
    fun write(file: File, checkpoint: RunCheckpoint) {
        val previous = readRaw(file)
        if (previous?.runId == checkpoint.runId && previous.terminal) return
        val parent = requireNotNull(file.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val temporary = File(parent, "checkpoint-${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(toJson(checkpoint).toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            replaceAtomically(temporary, file)
        } finally {
            temporary.delete()
        }
    }

    /** 读到未完成运行时将其标记为interrupted。 */
    fun read(file: File): RunCheckpoint? = readRaw(file)?.afterRestart()

    /** 仅从调用方已认证会话目录加载指定UUID，元数据还必须属于同一会话。 */
    fun loadRun(sessionHandsDir: File, runId: String, sessionId: String): RunCheckpoint? = runCatching {
        if (!isRunId(runId)) return null
        val root = sessionHandsDir.canonicalFile
        val runDirectory = File(root, runId).canonicalFile
        if (runDirectory.parentFile != root) return null
        val checkpointFile = File(runDirectory, "checkpoint.json").canonicalFile
        if (checkpointFile.parentFile != runDirectory || checkpointFile.name != "checkpoint.json") return null
        read(checkpointFile)
            ?.takeIf { it.runId == runId && it.sessionId == sessionId }
    }.getOrNull()

    /** 历史限于当前会话最新20项，不跨账号或扫描其他聊天。 */
    fun recent(sessionHandsDir: File, sessionId: String): List<RunCheckpoint> =
        sessionHandsDir.listFiles { entry -> entry.isDirectory && isRunId(entry.name) }.orEmpty()
            .sortedByDescending { File(it, "checkpoint.json").lastModified() }.take(20)
            .mapNotNull { loadRun(sessionHandsDir, it.name, sessionId) }

    /** 文件名只使用规范UUID，拒绝分隔符和非规范UUID缩写。 */
    fun isRunId(runId: String): Boolean = RunRetention.isRunId(runId)

    /** 调用方须持原账号files门禁；仅清理当前会话中已识别的直接摘要目录。 */
    fun prune(sessionHandsDir: File, activeRunId: String, keepRuns: Int = RunRetention.MAX_RUNS) {
        val root = sessionHandsDir.absoluteFile.normalize()
        if (!root.isDirectory || root.canonicalFile != root || !isRunId(activeRunId)) return
        val ages = root.listFiles().orEmpty().mapNotNull { summaryAge(root, it, activeRunId) }
        RunRetention.expired(ages, activeRunId, keepRuns).forEach { runId ->
            runCatching { removeSummary(root, File(root, runId), activeRunId) }
        }
    }

    private fun summaryAge(root: File, directory: File, activeRunId: String): RunSummaryAge? {
        if (!isRunId(directory.name) || !directory.isDirectory || directory.parentFile != root) return null
        if (directory.canonicalFile != directory) return null
        val files = directory.listFiles() ?: return null
        if (files.any { !it.isFile || !isSummaryFile(it.name) || it.canonicalFile != it }) return null
        val summaries = files.filter { it.name == "checkpoint.json" || it.name == "trace.jsonl" }
        if (summaries.isEmpty() && directory.name != activeRunId) return null
        return RunSummaryAge(directory.name, summaries.maxOfOrNull { it.lastModified() } ?: 0)
    }

    private fun isSummaryFile(name: String): Boolean = name in setOf("checkpoint.json", "trace.jsonl") ||
        (name.startsWith("checkpoint-") && name.endsWith(".tmp") &&
            isRunId(name.removePrefix("checkpoint-").removeSuffix(".tmp")))

    private fun removeSummary(root: File, directory: File, activeRunId: String) {
        // 删除前再次确认目录身份，只删直接文件；未知目录和链接绝不递归遍历。
        if (root.canonicalFile != root || summaryAge(root, directory, activeRunId) == null) return
        val files = directory.listFiles() ?: return
        files.forEach { file ->
            check(root.canonicalFile == root && directory.canonicalFile == directory)
            check(file.parentFile == directory && file.canonicalFile == file && file.isFile && isSummaryFile(file.name))
            check(file.delete())
        }
        directory.delete()
    }

    private fun replaceAtomically(temporary: File, target: File) {
        try {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun readRaw(file: File): RunCheckpoint? = runCatching {
        if (!file.isFile || file.length() > MAX_BYTES) return null
        val json = JSONObject(file.readText())
        if (json.optInt("version") != VERSION || !isRunId(json.getString("runId"))) return null
        RunCheckpoint(json.getString("runId"), json.getString("sessionId"), summary(json.getJSONObject("goal")),
            json.getInt("step"), json.getString("status"), json.getBoolean("terminal"),
            summaries(json, "subgoals", 8), summaries(json, "checkpoints", 12), summaries(json, "evidence", 8),
            summaries(json, "clarifications", 8), json.getLong("elapsedMillis"), json.getLong("updatedAtMillis"))
    }.getOrNull()

    private fun toJson(checkpoint: RunCheckpoint): JSONObject = JSONObject()
        .put("version", VERSION).put("runId", checkpoint.runId).put("sessionId", checkpoint.sessionId)
        .put("goal", summaryJson(checkpoint.goal)).put("step", checkpoint.step)
        .put("status", checkpoint.status).put("terminal", checkpoint.terminal).put("canResume", false)
        .put("subgoals", summaryArray(checkpoint.subgoals)).put("checkpoints", summaryArray(checkpoint.checkpoints))
        .put("evidence", summaryArray(checkpoint.evidence)).put("clarifications", summaryArray(checkpoint.clarifications))
        .put("elapsedMillis", checkpoint.elapsedMillis).put("updatedAtMillis", checkpoint.updatedAtMillis)

    private fun summaryJson(summary: CheckpointSummary): JSONObject = JSONObject()
        .put("summary", summary.summary).put("sha256", summary.sha256)

    private fun summaryArray(values: List<CheckpointSummary>): JSONArray =
        JSONArray().also { array -> values.forEach { array.put(summaryJson(it)) } }

    private fun summary(json: JSONObject): CheckpointSummary =
        CheckpointSummary(json.getString("summary").take(240), json.getString("sha256").take(64))

    private fun summaries(json: JSONObject, key: String, limit: Int): List<CheckpointSummary> {
        val array = json.getJSONArray(key)
        return (0 until minOf(array.length(), limit)).map { summary(array.getJSONObject(it)) }
    }
}
