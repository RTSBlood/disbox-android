package io.github.rtsblood.disbox.bridge

import android.content.ContentResolver
import android.net.Uri
import io.github.rtsblood.disbox.extension.BridgeBlobStore
import io.github.rtsblood.disbox.extension.DisboxExtensionBackground
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** UI capabilities the bridge needs from the hosting Activity. Called on the main thread. */
interface BridgeHost {
    /** Shows the system "Save as" dialog; `null` when the user cancels. */
    suspend fun pickSaveDocument(suggestedName: String, mimeType: String): Uri?

    /** Blocking provider query; called on an I/O dispatcher. */
    fun displayNameOf(uri: Uri): String?

    /** Opens the Android share sheet; `false` if nothing can handle it. */
    fun share(title: String?, text: String?, url: String?): Boolean

    fun onFileSaved(displayName: String, inDownloads: Boolean)
}

class BridgeDependencies(
    val host: BridgeHost,
    val background: DisboxExtensionBackground,
    val contentResolver: ContentResolver,
    val blobStore: BridgeBlobStore,
    /** Process-wide scope for cleanup that must outlive a page (deleting partial files). */
    val cleanupScope: CoroutineScope,
    val mimeTypeForExtension: (String) -> String?,
    val io: CoroutineDispatcher = Dispatchers.IO,
)
