package io.github.rtsblood.disbox.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.IOException
import java.io.OutputStream

/** Somewhere a streamed save ends up. All methods block and run on an I/O dispatcher. */
interface SaveTarget {
    val displayName: String
    val isInDownloads: Boolean

    @Throws(IOException::class)
    fun openOutput(): OutputStream

    @Throws(IOException::class)
    fun commit()

    /** Best-effort removal of a partial or abandoned file. */
    fun discard()
}

/** A document the user picked in the system "Save as" dialog (`showSaveFilePicker`). */
class DocumentSaveTarget(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val displayName: String,
) : SaveTarget {
    override val isInDownloads = false

    override fun openOutput(): OutputStream =
        resolver.openOutputStream(uri, "wt") ?: throw IOException("Document is unavailable")

    override fun commit() = Unit

    override fun discard() = delete(resolver, uri)

    companion object {
        fun delete(resolver: ContentResolver, uri: Uri) {
            try {
                DocumentsContract.deleteDocument(resolver, uri)
            } catch (_: Exception) {
                // Provider gone or deletion unsupported: nothing else to do.
            }
        }
    }
}

/** A file in the shared Downloads collection, hidden (`IS_PENDING`) until committed. */
class MediaStoreDownloadTarget private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val displayName: String,
) : SaveTarget {
    override val isInDownloads = true

    override fun openOutput(): OutputStream =
        resolver.openOutputStream(uri, "w") ?: throw IOException("Download entry is unavailable")

    override fun commit() {
        val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (resolver.update(uri, published, null, null) != 1) throw IOException("Could not publish download")
    }

    override fun discard() {
        try {
            resolver.delete(uri, null, null)
        } catch (_: Exception) {
            // Already gone.
        }
    }

    companion object {
        @Throws(IOException::class)
        fun create(resolver: ContentResolver, fileName: String, mimeType: String): MediaStoreDownloadTarget {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create download")
            // MediaStore may rename on conflict ("name (1).ext"): report the real name.
            val actualName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            return MediaStoreDownloadTarget(resolver, uri, actualName ?: fileName)
        }
    }
}
