package io.github.rtsblood.disbox.bridge

import android.annotation.SuppressLint
import android.net.Uri
import android.util.Log
import androidx.webkit.JavaScriptReplyProxy
import io.github.rtsblood.disbox.extension.ExternalMessageOutcome
import io.github.rtsblood.disbox.storage.DocumentSaveTarget
import io.github.rtsblood.disbox.storage.MediaStoreDownloadTarget
import io.github.rtsblood.disbox.util.FileNames
import io.github.rtsblood.disbox.util.MimeTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.Base64

/**
 * Bridge state for one document of the trusted page. Everything it starts (Discord fetches,
 * pickers, open file streams, blob tokens) is torn down by [dispose] when that document goes
 * away, so nothing outlives the page that asked for it.
 *
 * Runs on the main thread; blocking work hops to [BridgeDependencies.io].
 */
internal class BridgeSession(
    val docId: String,
    private val replyProxy: JavaScriptReplyProxy,
    private val deps: BridgeDependencies,
) {
    private class PickedDocument(val uri: Uri, val name: String) {
        var opened = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val streams = SaveStreamRegistry(deps.io, deps.cleanupScope)
    private val pickedDocuments = HashMap<Int, PickedDocument>()
    private var nextHandleId = 1
    private var disposed = false

    fun reply(id: Long, value: Any) = post(BridgeProtocol.success(id, value))

    fun handle(request: BridgeRequest) {
        scope.launch {
            post(respond(request.id, request.method) { dispatch(request.method, request.params) })
        }
    }

    fun handleChunk(frame: ChunkFrame) {
        scope.launch {
            post(
                respond(frame.callId, "stream.write") {
                    streams.write(frame.streamId, frame.bytes, frame.offset, frame.length)
                    JSONObject()
                },
            )
        }
    }

    fun emit(event: String, params: JSONObject) = post(BridgeProtocol.event(event, params))

    fun dispose() {
        if (disposed) return
        disposed = true
        scope.cancel()
        streams.abortAll()
        deps.blobStore.clear()
        val unopened = pickedDocuments.values.filterNot { it.opened }.map { it.uri }
        pickedDocuments.clear()
        if (unopened.isNotEmpty()) {
            val resolver = deps.contentResolver
            deps.cleanupScope.launch { unopened.forEach { DocumentSaveTarget.delete(resolver, it) } }
        }
    }

    private suspend fun respond(id: Long, method: String, block: suspend () -> Any): String =
        try {
            BridgeProtocol.success(id, block())
        } catch (e: BridgeError) {
            BridgeProtocol.failure(id, e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never log messages: they may carry URLs (credentials) from the page.
            Log.w(TAG, "Bridge method $method failed: ${e.javaClass.simpleName}")
            BridgeProtocol.failure(id, BridgeError.unknown())
        }

    // A reply proxy only exists because addWebMessageListener succeeded, which required
    // WEB_MESSAGE_LISTENER (checked in ExtensionBridge.install).
    @SuppressLint("RequiresFeature")
    private fun post(message: String) {
        if (disposed) return
        try {
            replyProxy.postMessage(message)
        } catch (_: IllegalStateException) {
            // The document or WebView is already gone.
        }
    }

    private suspend fun dispatch(method: String, params: JSONObject): Any = when (method) {
        "runtime.sendMessage" -> sendRuntimeMessage(params)
        "fs.showSaveFilePicker" -> showSaveFilePicker(params)
        "fs.createWritable" -> createWritable(params)
        "download.begin" -> beginDownload(params)
        "stream.write" -> writeBase64Chunk(params)
        "stream.close" -> closeStream(params)
        "stream.abort" -> abortStream(params)
        "share" -> share(params)
        else -> throw BridgeError("NotSupportedError", "Unsupported bridge method.")
    }

    /** `chrome.runtime.sendMessage(extensionId, message, callback)` → background.js. */
    private suspend fun sendRuntimeMessage(params: JSONObject): JSONObject {
        val extensionId = params.optString("extensionId")
        val message = if (params.has("message")) params.get("message") else null
        return when (val outcome = deps.background.onMessageExternal(extensionId, message)) {
            is ExternalMessageOutcome.Respond -> JSONObject().put("response", outcome.response)
            ExternalMessageOutcome.NoResponse -> throw BridgeError.lastError(PORT_CLOSED)
            ExternalMessageOutcome.NoReceiver -> throw BridgeError.lastError(NO_RECEIVER)
        }
    }

    private suspend fun showSaveFilePicker(params: JSONObject): JSONObject {
        val name = FileNames.sanitize(params.optString("suggestedName"))
        val mimeType = MimeTypes.forFileName(name, MimeTypes.normalize(params.optString("mimeType")), deps.mimeTypeForExtension)
        val uri = deps.host.pickSaveDocument(name, mimeType)
            ?: throw BridgeError("AbortError", "The user aborted a request.")
        val displayName = withContext(deps.io) { deps.host.displayNameOf(uri) } ?: name
        val handleId = nextHandleId++
        pickedDocuments[handleId] = PickedDocument(uri, displayName)
        return JSONObject().put("handleId", handleId).put("name", displayName)
    }

    private suspend fun createWritable(params: JSONObject): JSONObject {
        val document = pickedDocuments[params.optInt("handleId", -1)]
            ?: throw BridgeError("NotFoundError", "A requested file or directory could not be found at the time an operation was processed.")
        document.opened = true
        val streamId = streams.open(DocumentSaveTarget(deps.contentResolver, document.uri, document.name))
        return JSONObject().put("streamId", streamId)
    }

    /** `<a download>` of a `blob:`/`data:` URL, resolved by the shim, saved to Downloads. */
    private suspend fun beginDownload(params: JSONObject): JSONObject {
        val name = FileNames.sanitize(params.optString("fileName"))
        val mimeType = MimeTypes.forFileName(name, MimeTypes.normalize(params.optString("mimeType")), deps.mimeTypeForExtension)
        val target = try {
            withContext(deps.io) { MediaStoreDownloadTarget.create(deps.contentResolver, name, mimeType) }
        } catch (_: IOException) {
            throw BridgeError("NotAllowedError", "The download could not be created.")
        }
        return JSONObject().put("streamId", streams.open(target))
    }

    /** Fallback when the WebView can't post ArrayBuffers. */
    private suspend fun writeBase64Chunk(params: JSONObject): JSONObject {
        val bytes = try {
            Base64.getDecoder().decode(params.optString("data"))
        } catch (_: IllegalArgumentException) {
            throw BridgeError("DataError", "The chunk is not valid base64.")
        }
        if (bytes.size > ChunkFrame.MAX_PAYLOAD_BYTES) throw BridgeError("DataError", "The chunk is too large.")
        streams.write(params.optInt("streamId", -1), bytes, 0, bytes.size)
        return JSONObject()
    }

    private suspend fun closeStream(params: JSONObject): JSONObject {
        val target = streams.close(params.optInt("streamId", -1))
        deps.host.onFileSaved(target.displayName, target.isInDownloads)
        return JSONObject().put("name", target.displayName)
    }

    private suspend fun abortStream(params: JSONObject): JSONObject {
        streams.abort(params.optInt("streamId", -1))
        return JSONObject()
    }

    /** `navigator.share({ title, text, url })` → Android share sheet. */
    private fun share(params: JSONObject): JSONObject {
        val title = params.optStringOrNull("title")?.take(MAX_SHARE_CHARS)
        val text = params.optStringOrNull("text")?.take(MAX_SHARE_CHARS)
        val url = params.optStringOrNull("url")?.let { raw ->
            raw.toHttpUrlOrNull()?.toString() ?: throw BridgeError("TypeError", "Invalid URL")
        }
        if (title == null && text == null && url == null) {
            throw BridgeError("TypeError", "No known share data fields supplied.")
        }
        if (!deps.host.share(title, text, url)) throw BridgeError("AbortError", "Share canceled")
        return JSONObject()
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key) else null

    companion object {
        private const val TAG = "DisboxBridge"
        private const val MAX_SHARE_CHARS = 16 * 1024
        const val PORT_CLOSED = "The message port closed before a response was received."
        const val NO_RECEIVER = "Could not establish connection. Receiving end does not exist."
    }
}
