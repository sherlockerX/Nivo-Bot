package io.github.nanomuse.bots

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.openminis.app.R
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.io.File
import java.io.InputStream
import android.os.ParcelFileDescriptor
import io.github.nanomuse.library.LibraryEntry

/** 从系统文档选择器导入本地副本；不保留对其他目录的读取权限。 */
internal object BotImport {
    /** 只允许资源库中的普通文件，拒绝越过工作区边界的链接。 */
    fun fromLibrary(context: Context, entry: LibraryEntry): Pair<String, List<String>> {
        val file = entry.item.file
        val root = entry.sessionId?.let { File(context.filesDir, "minis-sessions/$it/workspace") }
            ?: File(context.filesDir, "minis-global/shared")
        val canonicalFile = file.canonicalFile
        val canonicalRoot = File(context.filesDir.canonicalFile, root.relativeTo(context.filesDir).path)
        require(!entry.item.isSymlink && canonicalFile.toPath().startsWith(canonicalRoot.toPath()))
        require(canonicalFile.isFile && canonicalFile.length() in 1..32_000_000L)
        return canonicalFile.name to if (canonicalFile.extension.equals("pdf", true)) {
            pdf { ParcelFileDescriptor.open(canonicalFile, ParcelFileDescriptor.MODE_READ_ONLY) }
        } else canonicalFile.inputStream().use(::text)
    }

    /** 文本按段定位，PDF按页定位，拒绝过大、损坏或没有可读文字的文件。 */
    fun read(context: Context, uri: Uri): Pair<String, List<String>> {
        require(uri.scheme == "content")
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.take(150) ?: "Document"
        if (name.endsWith(".pdf", true) || resolver.getType(uri) == "application/pdf") {
            return name to pdf { checkNotNull(resolver.openFileDescriptor(uri, "r")) }
        }
        return name to checkNotNull(resolver.openInputStream(uri)).use(::text)
    }

    private fun pdf(open: () -> ParcelFileDescriptor): List<String> {
        if (Build.VERSION.SDK_INT < 35) throw BotProblem(R.string.nm_bot_pdf)
        val pages = open().use { descriptor ->
                PdfRenderer(descriptor).use { pdf ->
                    require(pdf.pageCount <= 300)
                    var total = 0
                    List(pdf.pageCount) { page ->
                        pdf.openPage(page).use { it.textContents.joinToString("\n") { part -> part.text } }.also {
                            total += it.length
                            require(total <= 500_000)
                        }
                    }
                }
            }
        require(pages.any(String::isNotBlank))
        return pages
    }

    private fun text(input: InputStream): List<String> {
        val bytes = ByteArrayOutputStream()
        run {
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(bytes.size() + count <= 2_000_000)
                bytes.write(buffer, 0, count)
            }
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        require(text.isNotBlank() && '\u0000' !in text && text.length <= 500_000)
        return text.chunked(1000)
    }
}
