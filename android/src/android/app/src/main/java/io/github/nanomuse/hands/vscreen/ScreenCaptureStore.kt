package io.github.nanomuse.hands.vscreen

import io.github.nanomuse.account.AccountOperation
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** 截图压缩完成后才进入原账号文件门禁，临时文件不能沿沙箱符号链接写到其它目录。 */
internal object ScreenCaptureStore {
    private const val MAX_CAPTURE_COUNT = 12
    private val SESSION_ID = Regex("[A-Za-z0-9_-]{1,128}")
    private val CAPTURE_NAME = Regex("screen-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png")

    /** 使用发起请求时的凭证保存图片，调用方在门禁内复核同一个请求来源。 */
    @Synchronized
    fun write(
        filesRoot: File,
        sessionId: String,
        bytes: ByteArray,
        account: AccountOperation,
        validateOrigin: () -> Unit,
    ): File {
        require(SESSION_ID.matches(sessionId)) { "SCREEN_CALL_UNTRUSTED" }
        return account.files {
            validateOrigin()
            val root = filesRoot.canonicalFile
            val directory = captureDirectory(root, sessionId)
            val file = File(directory, "screen-${UUID.randomUUID()}.png")
            validateOrigin()
            requireDirectory(root, directory)
            // CREATE_NEW拒绝碰撞，NOFOLLOW_LINKS拒绝在创建窗口中被替换的最终符号链接。
            val options = setOf<OpenOption>(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            Files.newByteChannel(file.toPath(), options).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
            }
            requireDirectory(root, directory)
            check(isManagedImage(directory, file)) { "SCREENSHOT_PATH_UNSAFE" }
            prune(root, directory, file, validateOrigin)
            file
        }
    }

    private fun captureDirectory(root: File, sessionId: String): File {
        requireDirectory(root, root)
        return listOf("minis-sessions", sessionId, "offloads", "vscreen").fold(root) { parent, segment ->
            requireDirectory(root, parent)
            val directory = File(parent, segment)
            if (!Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory.toPath())
            requireDirectory(root, directory)
            directory
        }
    }

    private fun requireDirectory(root: File, directory: File) {
        check(root.canonicalFile == root && directory.canonicalFile == directory &&
            directory.toPath().startsWith(root.toPath()) &&
            Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) { "SCREENSHOT_PATH_UNSAFE" }
    }

    private fun isManagedImage(directory: File, file: File): Boolean =
        file.parentFile == directory && CAPTURE_NAME.matches(file.name) && file.canonicalFile == file &&
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun prune(root: File, directory: File, current: File, validateOrigin: () -> Unit) {
        val expired = directory.listFiles().orEmpty()
            .filter { it != current && isManagedImage(directory, it) }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
            .drop(MAX_CAPTURE_COUNT - 1)
        expired.forEach { file ->
            validateOrigin()
            requireDirectory(root, directory)
            // 仅删除规范截图的直接文件，未知PNG、子目录和链接均不清理。
            if (isManagedImage(directory, file)) Files.deleteIfExists(file.toPath())
        }
    }
}
