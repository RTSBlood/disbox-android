package io.github.rtsblood.disbox.web

import android.content.ActivityNotFoundException
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts

/**
 * `<input type="file">` → system document picker. WebView requires the callback to be called
 * exactly once per request (with `null` on cancel), or later choosers stop opening.
 *
 * Must be constructed before the Activity reaches STARTED (field initializer).
 */
class FileChooserController(
    caller: ActivityResultCaller,
    private val mimeTypeForExtension: (String) -> String?,
) {
    private var pending: ValueCallback<Array<Uri>>? = null

    private val openOne = caller.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        deliver(uri?.let { arrayOf(it) })
    }

    private val openMany = caller.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        deliver(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
    }

    fun show(callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
        deliver(null)
        pending = callback
        val mimeTypes = AcceptTypes.toMimeTypes(params.acceptTypes, mimeTypeForExtension)
        try {
            when (params.mode) {
                FileChooserParams.MODE_OPEN -> openOne.launch(mimeTypes)
                FileChooserParams.MODE_OPEN_MULTIPLE -> openMany.launch(mimeTypes)
                else -> deliver(null)
            }
        } catch (_: ActivityNotFoundException) {
            deliver(null)
        }
        return true
    }

    fun cancelPending() = deliver(null)

    private fun deliver(result: Array<Uri>?) {
        val callback = pending ?: return
        pending = null
        callback.onReceiveValue(result)
    }
}

/** Converts an `accept` attribute (MIME types, wildcards such as `image/` + `*`, `.pdf`…) to picker MIME types. */
object AcceptTypes {
    fun toMimeTypes(acceptTypes: Array<String>?, mimeTypeForExtension: (String) -> String?): Array<String> {
        val mimeTypes = acceptTypes.orEmpty()
            .flatMap { it.split(',') }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .mapNotNull { type ->
                when {
                    type.startsWith('.') -> mimeTypeForExtension(type.removePrefix("."))
                    '/' in type -> type
                    else -> null
                }
            }
            .distinct()
        return if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes.toTypedArray()
    }
}
