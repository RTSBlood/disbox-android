package io.github.rtsblood.disbox.storage

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContract
import io.github.rtsblood.disbox.bridge.BridgeError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** `ACTION_CREATE_DOCUMENT` with a MIME type chosen per request. */
class CreateTypedDocument : ActivityResultContract<CreateTypedDocument.Request, Uri?>() {
    data class Request(val fileName: String, val mimeType: String)

    override fun createIntent(context: Context, input: Request): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType)
            .putExtra(Intent.EXTRA_TITLE, input.fileName)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.takeIf { resultCode == Activity.RESULT_OK }?.data
}

/**
 * Suspending "Save as" dialog behind `window.showSaveFilePicker`. One picker at a time
 * (`NotAllowedError` otherwise, as in Chrome). A document picked after its requester went away
 * (page navigated, Activity recreated) is handed to [discardOrphan] so no empty file remains.
 *
 * Must be constructed before the Activity reaches STARTED (field initializer).
 */
class SaveDocumentPicker(
    caller: ActivityResultCaller,
    private val discardOrphan: (Uri) -> Unit,
) {
    private var pending: CompletableDeferred<Uri?>? = null

    private val launcher = caller.registerForActivityResult(CreateTypedDocument()) { uri ->
        val waiter = pending
        pending = null
        val delivered = waiter?.complete(uri) ?: false
        if (!delivered && uri != null) discardOrphan(uri)
    }

    suspend fun pick(fileName: String, mimeType: String): Uri? {
        if (pending != null) throw BridgeError("NotAllowedError", "File picker already active.")
        val waiter = CompletableDeferred<Uri?>()
        pending = waiter
        try {
            launcher.launch(CreateTypedDocument.Request(fileName, mimeType))
        } catch (_: ActivityNotFoundException) {
            pending = null
            throw BridgeError("AbortError", "No app on this device can save files.")
        }
        return try {
            waiter.await()
        } catch (e: CancellationException) {
            // Makes the late result count as an orphan.
            waiter.cancel()
            throw e
        }
    }
}
