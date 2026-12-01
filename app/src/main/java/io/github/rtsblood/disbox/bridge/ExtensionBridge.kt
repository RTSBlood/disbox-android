package io.github.rtsblood.disbox.bridge

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.rtsblood.disbox.DisboxOrigin
import org.json.JSONObject

/**
 * The embedded DisboxDownloader extension: wires `disbox_bridge.js` into every document of
 * `https://disboxapp.github.io` before page scripts run, and receives its messages.
 *
 * Origin isolation is enforced twice: WebView only injects the bridge object into matching
 * frames (`allowedOriginRules`), and every message is re-checked here (exact origin tuple,
 * main frame only) before it is parsed.
 */
class ExtensionBridge(private val deps: BridgeDependencies) : WebViewCompat.WebMessageListener {
    private var session: BridgeSession? = null
    private var fallbackScript: String? = null

    /** Returns `false` when this WebView is too old for an origin-scoped bridge. */
    fun install(webView: WebView): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        val binary = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        val script = BridgeScript.build(webView.context.assets, binary)
        val origins = setOf(DisboxOrigin.ORIGIN)
        WebViewCompat.addWebMessageListener(webView, BridgeScript.OBJECT_NAME, origins, this)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, script, origins)
        } else {
            // Old WebView: inject as early as we can. The site probes the extension from a
            // React effect, long after onPageStarted.
            fallbackScript = script
        }
        return true
    }

    fun onPageStarted(webView: WebView, url: String?) {
        val script = fallbackScript ?: return
        if (DisboxOrigin.isTrusted(url)) webView.evaluateJavascript(script, null)
    }

    /** Asks the page to stream a `blob:`/`data:` download it created. */
    fun requestBlobDownload(url: String, mimeType: String?, fileName: String): Boolean {
        val current = session ?: return false
        current.emit(
            "download.requested",
            JSONObject().put("url", url).put("mimeType", mimeType.orEmpty()).put("fileName", fileName),
        )
        return true
    }

    fun dispose() {
        session?.dispose()
        session = null
    }

    override fun onPostMessage(
        view: WebView,
        message: WebMessageCompat,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (!isMainFrame) return
        if (!DisboxOrigin.isTrustedOrigin(sourceOrigin.scheme, sourceOrigin.host, sourceOrigin.port)) return
        when (message.type) {
            WebMessageCompat.TYPE_STRING -> message.data?.let { onTextMessage(it, replyProxy) }
            WebMessageCompat.TYPE_ARRAY_BUFFER ->
                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) {
                    ChunkFrame.parse(message.arrayBuffer)?.let { session?.handleChunk(it) }
                }
        }
    }

    private fun onTextMessage(text: String, replyProxy: JavaScriptReplyProxy) {
        val request = BridgeProtocol.parseRequest(text) ?: return
        if (request.method == BridgeProtocol.METHOD_HELLO) {
            if (request.doc.isEmpty()) return
            // A new document took over: cancel whatever the previous one had in flight.
            session?.dispose()
            session = BridgeSession(request.doc, replyProxy, deps).also { it.reply(request.id, JSONObject()) }
            return
        }
        val current = session ?: return
        if (current.docId != request.doc) return
        current.handle(request)
    }
}
