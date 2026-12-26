package dev.moose1005.moeplus.source

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class Folders(private val context: Context) {
    data class Entry(val uri: Uri, val id: String, val name: String, val mime: String)

    fun keep(tree: Uri) =
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun label(tree: Uri): String =
        DocumentsContract.getTreeDocumentId(tree).substringAfter(':').trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

    suspend fun media(tree: Uri): List<Entry> = withContext(Dispatchers.IO) {
        val found = ArrayList<Entry>()
        val pending = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree) to 0))
        while (pending.isNotEmpty() && found.size < MAX_MEDIA) {
            val (folder, depth) = pending.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && found.size < MAX_MEDIA) {
                    val id = cursor.getString(0)
                    val name = cursor.getString(1).orEmpty()
                    val reported = cursor.getString(2).orEmpty()
                    var mime = mediaMime(reported, name)
                    if (mime == null && reported != Document.MIME_TYPE_DIR) {
                        mime = sniff(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                    }
                    when {
                        mime == Document.MIME_TYPE_DIR -> if (depth < MAX_DEPTH) pending += id to depth + 1
                        mime != null ->
                            found += Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), id, name, mime)
                    }
                }
            }
        }
        found.sortedBy(Entry::id)
    }

    fun open(uri: Uri): InputStream? = context.contentResolver.openInputStream(uri)

    private fun mediaMime(reported: String, name: String): String? {
        if (reported == Document.MIME_TYPE_DIR) return reported
        if (reported.startsWith("image/") || reported.startsWith("video/")) return reported
        val extension = name.substringAfterLast('.', "").lowercase()
        val mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: return null
        return mapped.takeIf { it.startsWith("image/") || it.startsWith("video/") }
    }

    private fun sniff(uri: Uri): String? {
        val head = ByteArray(16)
        val read = try {
            context.contentResolver.openInputStream(uri)?.use { it.read(head) } ?: -1
        } catch (e: Exception) {
            -1
        }
        if (read < 12) return null
        fun at(i: Int, vararg bytes: Int) = bytes.withIndex().all { (o, b) -> head[i + o] == b.toByte() }
        return when {
            at(0, 0xFF, 0xD8) -> "image/jpeg"
            at(0, 0x89, 0x50, 0x4E, 0x47) -> "image/png"
            at(0, 0x47, 0x49, 0x46, 0x38) -> "image/gif"
            at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> "image/webp"
            at(4, 0x66, 0x74, 0x79, 0x70) -> "video/mp4"
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> "video/webm"
            else -> null
        }
    }

    private companion object {
        const val MAX_MEDIA = 5000
        const val MAX_DEPTH = 4
    }
}
