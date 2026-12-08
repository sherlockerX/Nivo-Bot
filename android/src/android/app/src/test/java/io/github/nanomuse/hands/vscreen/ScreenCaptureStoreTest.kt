package io.github.nanomuse.hands.vscreen

import io.github.nanomuse.account.AccountOperationGate
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 临时截图写入必须保持原账号和来源，不能跟随沙箱链接或删除用户文件。 */
class ScreenCaptureStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val accounts = AccountOperationGate()
    private val image = byteArrayOf(1, 2, 3, 4)

    /** 正常截图进入当前会话的固定目录，保存完整字节。 */
    @Test fun should_saveImageInSession_when_originalAccountAndOriginRemainValid() {
        var checks = 0
        val file = ScreenCaptureStore.write(temporary.root, "chat-a", image, accounts.capture()) { checks++ }
        assertEquals(File(temporary.root.canonicalFile, "minis-sessions/chat-a/offloads/vscreen"), file.parentFile)
        assertTrue(file.name.matches(Regex("screen-[0-9a-f-]{36}\\.png")))
        assertArrayEquals(image, file.readBytes())
        assertTrue(checks > 0)
    }

    /** 压缩期间发生账号切换后，旧截图不能进入新数据空间。 */
    @Test fun should_rejectWrite_when_capturedAccountWasInvalidated() {
        val operation = accounts.capture()
        accounts.beginTransition()
        accounts.finishTransition()
        assertThrows(CancellationException::class.java) {
            ScreenCaptureStore.write(temporary.root, "chat-a", image, operation) { }
        }
        assertTrue(temporary.root.listFiles().orEmpty().isEmpty())
    }

    /** 来源在截图返回前失效时，创建目录和旧图清理也不能发生。 */
    @Test fun should_leaveFilesUnchanged_when_originIsNoLongerTrusted() {
        val directory = captureDirectory()
        val previous = managedFile(directory, 1).apply { writeText("keep") }
        assertThrows(IllegalStateException::class.java) {
            ScreenCaptureStore.write(temporary.root, "chat-a", image, accounts.capture()) {
                error("SCREEN_CALL_UNTRUSTED")
            }
        }
        assertEquals(listOf(previous.name), directory.listFiles().orEmpty().map { it.name })
        assertEquals("keep", previous.readText())
    }

    /** 会话标识只能是宿主支持的普通标识，不能包含路径分隔符。 */
    @Test fun should_rejectWrite_when_sessionIdContainsPathOrIsEmpty() {
        listOf("", "..", "../chat-b", "chat-a/child", "chat-a\\child", "a".repeat(129)).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) {
                ScreenCaptureStore.write(temporary.root, invalid, image, accounts.capture()) { }
            }
        }
        assertTrue(temporary.root.listFiles().orEmpty().isEmpty())
    }

    /** 只淘汰规范UUID截图，普通PNG、未知名字和子目录都保留。 */
    @Test fun should_keepOnlyTwelveManagedImages_when_unknownFilesAlsoExist() {
        val directory = captureDirectory()
        val old = (1L..14L).map { index ->
            managedFile(directory, index).apply { writeText("managed"); check(setLastModified(index * 1_000)) }
        }
        val userFile = File(directory, "holiday.png").apply { writeText("user photo") }
        val unknown = File(directory, "screen-not-a-uuid.png").apply { writeText("unknown") }
        val nested = File(directory, "screen-${UUID.randomUUID()}.png").apply { mkdir() }
        val latest = ScreenCaptureStore.write(temporary.root, "chat-a", image, accounts.capture()) { }
        assertArrayEquals(image, latest.readBytes())
        assertEquals(11, old.count { it.exists() })
        assertTrue(old.take(3).none { it.exists() })
        assertEquals("user photo", userFile.readText())
        assertEquals("unknown", unknown.readText())
        assertTrue(nested.isDirectory)
    }

    /** 任一会话子路径是符号链接时拒绝写入，不在链接目标中建目录。 */
    @Test fun should_rejectWrite_when_offloadsDirectoryIsSymbolicLink() {
        val session = File(temporary.root.canonicalFile, "minis-sessions/chat-a").apply { mkdirs() }
        val outside = temporary.newFolder("outside")
        val link = File(session, "offloads")
        createLink(link, outside)
        assertThrows(IllegalStateException::class.java) {
            ScreenCaptureStore.write(temporary.root, "chat-a", image, accounts.capture()) { }
        }
        assertTrue(outside.listFiles().orEmpty().isEmpty())
        assertTrue(Files.isSymbolicLink(link.toPath()))
    }

    /** 规范文件名的符号链接也不属于可清理截图，不跟随或删除它。 */
    @Test fun should_preserveLinkedImageAndTarget_when_pruningOldCaptures() {
        val directory = captureDirectory()
        val outside = File(temporary.root, "private.png").apply { writeText("private") }
        val link = managedFile(directory, 100)
        createLink(link, outside)
        (1L..14L).forEach { managedFile(directory, it).writeText("managed") }
        ScreenCaptureStore.write(temporary.root, "chat-a", image, accounts.capture()) { }
        assertTrue(Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals("private", outside.readText())
    }

    private fun captureDirectory(): File =
        File(temporary.root.canonicalFile, "minis-sessions/chat-a/offloads/vscreen").apply { mkdirs() }

    private fun managedFile(directory: File, index: Long): File = File(directory, "screen-${UUID(0, index)}.png")

    private fun createLink(link: File, target: File) {
        try { Files.createSymbolicLink(link.toPath(), target.toPath()) }
        catch (failure: Exception) { assumeNoException("当前文件系统不支持测试符号链接", failure) }
    }
}
