package dev.kamidanji.moon.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.kamidanji.moon.core.common.BackupLocation
import java.io.IOException

/** Reading and writing the bytes of a backup at a picked location. A seam so the logic can be tested without Android. */
interface BackupFiles {
    /**
     * Reads at most [maxBytes] + 1 bytes (so the caller can tell "too big" from "just right" without reading the
     * rest). Throws [IOException] if the location cannot be read.
     */
    fun read(location: BackupLocation, maxBytes: Int): ByteArray

    /** Writes [bytes], replacing any content. Throws [IOException] on failure. */
    fun write(location: BackupLocation, bytes: ByteArray)

    /** Best-effort removal of a file that was just written and found bad. Never throws. */
    fun deleteQuietly(location: BackupLocation)
}

/**
 * [BackupFiles] over the system file picker's content URIs. The app needs no storage permission: the picker grants
 * access to exactly the file the user chose.
 */
class ContentResolverBackupFiles(private val context: Context) : BackupFiles {
    override fun read(location: BackupLocation, maxBytes: Int): ByteArray {
        val uri = Uri.parse(location.value)
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open")
        input.use { stream ->
            val limit = maxBytes + 1
            val buffer = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
            val chunk = ByteArray(16 * 1024)
            while (buffer.size() < limit) {
                val n = stream.read(chunk, 0, minOf(chunk.size, limit - buffer.size()))
                if (n < 0) break
                buffer.write(chunk, 0, n)
            }
            return buffer.toByteArray()
        }
    }

    override fun write(location: BackupLocation, bytes: ByteArray) {
        val uri = Uri.parse(location.value)
        // "wt" truncates: a shorter backup must not leave the tail of an older, longer file behind.
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open")
        output.use {
            it.write(bytes)
            it.flush()
        }
    }

    override fun deleteQuietly(location: BackupLocation) {
        try {
            val uri = Uri.parse(location.value)
            if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.deleteDocument(context.contentResolver, uri)
            else if (uri.scheme == "file") java.io.File(requireNotNull(uri.path)).delete()
        } catch (_: Exception) {
            // The file stays; the caller has already told the user the export failed.
        }
    }
}
