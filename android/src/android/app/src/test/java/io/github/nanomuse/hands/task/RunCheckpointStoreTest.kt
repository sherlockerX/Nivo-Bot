package io.github.nanomuse.hands.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** 检查点只供回看，不能恢复进程死亡前的自动控制。 */
class RunCheckpointStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val runId = "11111111-1111-4111-8111-111111111111"

    /** 非终态读出时一律标记中断，不能自动继续。 */
    @Test fun should_restoreAsInterrupted_when_processEndedDuringRun() {
        val checkpoint = RunCheckpoint.create(runId, "session-a", RunProgress("original goal", 100),
            "running", false, emptyList(), 110, 1_000)
        val file = File(temporary.root, "checkpoint.json")
        RunCheckpointStore.write(file, checkpoint)
        val restored = RunCheckpointStore.read(file)
        assertNotNull(restored)
        assertEquals("interrupted", restored?.status)
        assertFalse(restored!!.canResume)
        assertTrue(restored.terminal)
    }

    /** 已完成结果仍保留终态标识，迟到运行摘要不可覆盖。 */
    @Test fun should_preserveTerminal_when_lateProgressArrives() {
        val progress = RunProgress("goal", 100).checkpoint("Tap", 110)
        val terminal = RunCheckpoint.create(runId, "session-a", progress, "done", true,
            listOf("Verified screen result"), 120, 1_000)
        val file = File(temporary.root, "checkpoint.json")
        RunCheckpointStore.write(file, terminal)
        RunCheckpointStore.write(file, terminal.copy(status = "running", terminal = false))
        assertEquals("done", RunCheckpointStore.read(file)?.status)
        assertEquals(1, RunCheckpointStore.read(file)?.step)
    }

    /** 停止后的迟到成功也不能改写首次终态。 */
    @Test fun should_preserveStop_when_lateCompletionArrives() {
        val stopped = RunCheckpoint.create(runId, "session-a", RunProgress("goal", 100),
            "stopped", true, emptyList(), 120, 1_000)
        val file = File(temporary.root, "checkpoint.json")
        RunCheckpointStore.write(file, stopped)
        RunCheckpointStore.write(file, stopped.copy(status = "done", updatedAtMillis = 2_000))
        assertEquals("stopped", RunCheckpointStore.read(file)?.status)
    }

    /** 密码、验证码和联系信息不会以明文进入检查点。 */
    @Test fun should_omitSensitiveText_when_checkpointIsWritten() {
        val progress = RunProgress("Send to person@example.test with password abc-secret", 100)
        val checkpoint = RunCheckpoint.create(runId, "session-a", progress, "paused", false,
            listOf("code 123456"), 110, 1_000)
        val file = File(temporary.root, "checkpoint.json")
        RunCheckpointStore.write(file, checkpoint)
        val stored = file.readText()
        assertFalse(stored.contains("person@example.test"))
        assertFalse(stored.contains("abc-secret"))
        assertFalse(stored.contains("123456"))
        assertTrue(stored.contains("sha256"))
        assertTrue(stored.contains("goal"))
    }

    /** 损坏或未来版本的检查点不能作为运行指令。 */
    @Test fun should_ignoreCheckpoint_when_schemaIsUnknownOrCorrupt() {
        val file = File(temporary.root, "checkpoint.json")
        file.writeText("{\"version\":99}")
        assertNull(RunCheckpointStore.read(file))
        file.writeText("not json")
        assertNull(RunCheckpointStore.read(file))
    }

    /** 当前会话目录的元数据仍必须属于调用方认证的会话。 */
    @Test fun should_rejectCheckpoint_when_sessionOrRunDoesNotMatch() {
        val checkpoint = RunCheckpoint.create(runId, "session-a", RunProgress("goal", 100),
            "done", true, emptyList(), 120, 1_000)
        val file = File(File(temporary.root, runId), "checkpoint.json")
        RunCheckpointStore.write(file, checkpoint)
        assertNotNull(RunCheckpointStore.loadRun(temporary.root, runId, "session-a"))
        assertNull(RunCheckpointStore.loadRun(temporary.root, runId, "session-b"))
        file.delete()
        RunCheckpointStore.write(file, checkpoint.copy(runId = UUID.randomUUID().toString()))
        assertNull(RunCheckpointStore.loadRun(temporary.root, runId, "session-a"))
    }

    /** 查询拒绝路径片段和UUID缩写。 */
    @Test fun should_rejectRunLookup_when_idIsNotCanonicalUuid() {
        listOf("../$runId", "$runId/..", "1-1-1-1-1", "", "$runId\\..").forEach { invalid ->
            assertFalse(RunCheckpointStore.isRunId(invalid))
            assertNull(RunCheckpointStore.loadRun(temporary.root, invalid, "session-a"))
        }
    }

    /** 历史查询最多返回当前会话最近20次运行。 */
    @Test fun should_boundHistory_when_moreThanTwentyRunsExist() {
        val ids = (1..22).map { UUID(0, it.toLong()).toString() }
        ids.forEachIndexed { index, id ->
            val checkpoint = RunCheckpoint.create(id, "session-a", RunProgress("goal", 100),
                "done", true, emptyList(), 120, 1_000L + index)
            val file = File(File(temporary.root, id), "checkpoint.json")
            RunCheckpointStore.write(file, checkpoint)
            assertTrue(file.setLastModified(10_000L + index * 1_000L))
        }
        val recent = RunCheckpointStore.recent(temporary.root, "session-a")
        assertEquals(ids.takeLast(20).reversed(), recent.map { it.runId })
        assertTrue(RunCheckpointStore.recent(temporary.root, "session-b").isEmpty())
    }

    /** checkpoint和trace的较新修改时间决定保留顺序，与随机UUID无关。 */
    @Test fun should_pruneByNewestSummaryTime_when_uuidOrderDiffers() {
        val current = summaryRun(UUID(0, 1).toString(), "checkpoint.json", 10_000)
        val newestTrace = summaryRun(UUID(0, 2).toString(), "trace.jsonl", 30_000)
        val old = summaryRun(UUID(0, 999).toString(), "checkpoint.json", 20_000)
        File(newestTrace, "checkpoint.json").apply { writeText("{}"); setLastModified(1_000) }
        RunCheckpointStore.prune(temporary.root.canonicalFile, current.name, 2)
        assertTrue(current.isDirectory)
        assertTrue(newestTrace.isDirectory)
        assertFalse(old.exists())
    }

    /** 无摘要的当前目录也占一个名额；旧式目录和未知用户文件保持原样。 */
    @Test fun should_keepUnknownDirectories_when_pruningManagedSummaries() {
        val current = File(temporary.root.canonicalFile, UUID(0, 1).toString()).apply { mkdir() }
        val old = summaryRun(UUID(0, 2).toString(), "trace.jsonl", 10_000)
        val legacy = summaryRun("20261206-120000", "trace.jsonl", 1_000)
        val unknown = summaryRun(UUID(0, 3).toString(), "notes.txt", 1_000)
        val mixed = summaryRun(UUID(0, 4).toString(), "checkpoint.json", 1_000)
        File(mixed, "user-file.txt").writeText("keep")
        RunCheckpointStore.prune(temporary.root.canonicalFile, current.name, 1)
        assertTrue(current.isDirectory)
        assertFalse(old.exists())
        assertTrue(File(legacy, "trace.jsonl").isFile)
        assertTrue(File(unknown, "notes.txt").isFile)
        assertEquals("keep", File(mixed, "user-file.txt").readText())
        assertTrue(File(mixed, "checkpoint.json").isFile)
    }

    /** 带子目录的UUID目录不进入清理，避免递归触及其它聊天路径。 */
    @Test fun should_keepNestedDirectory_when_uuidContainsNonSummaryChildren() {
        val current = summaryRun(UUID(0, 1).toString(), "trace.jsonl", 20_000)
        val unexpected = summaryRun(UUID(0, 2).toString(), "checkpoint.json", 1_000)
        val nested = File(unexpected, "other-chat").apply { mkdir() }
        File(nested, "checkpoint.json").writeText("private")
        RunCheckpointStore.prune(temporary.root.canonicalFile, current.name, 1)
        assertEquals("private", File(nested, "checkpoint.json").readText())
        assertTrue(File(unexpected, "checkpoint.json").isFile)
    }

    private fun summaryRun(id: String, fileName: String, modified: Long): File {
        val directory = File(temporary.root.canonicalFile, id).apply { mkdir() }
        File(directory, fileName).apply { writeText("{}"); check(setLastModified(modified)) }
        return directory
    }
}
