package io.github.rtsblood.disbox.bridge

import android.net.Uri
import android.webkit.WebResourceResponse
import io.github.rtsblood.disbox.DisboxOrigin
import io.github.rtsblood.disbox.extension.BridgeBlobStore
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Serves `https://disboxapp.github.io/__disbox_extension_bridge__/blob/<token>` from
 * [BridgeBlobStore]. Requests under that path never reach the network: unknown tokens fail.
 * Responses are same-origin, not cached, and can't be sniffed or embedded cross-origin.
 */
object BridgeResponses {
    private val BASE_HEADERS = mapOf(
        "Cache-Control" to "no-store",
        "X-Content-Type-Options" to "nosniff",
        "Cross-Origin-Resource-Policy" to "same-origin",
    )

    /** Called on a WebView I/O thread; `null` lets every other request through untouched. */
    fun intercept(store: BridgeBlobStore, url: Uri, method: String?): WebResourceResponse? {
        if (!DisboxOrigin.isTrustedOrigin(url.scheme, url.host, url.port)) return null
        val token = BridgeBlobStore.tokenFromPath(url.path) ?: return null
        if (!"GET".equals(method, ignoreCase = true)) {
            return WebResourceResponse("text/plain", "utf-8", 405, "Method Not Allowed", BASE_HEADERS, ByteArrayInputStream(ByteArray(0)))
        }
        // Unknown, expired or reused token: fail the body read so the page's
        // `await (await fetch(data)).blob()` throws. An empty 404 body would otherwise be
        // written into the user's file as a silently missing chunk.
        val claimed = store.claim(token)
            ?: return WebResourceResponse("application/octet-stream", null, 410, "Gone", BASE_HEADERS, UnavailableStream)
        val headers = BASE_HEADERS + ("Content-Length" to claimed.length.toString())
        return WebResourceResponse(claimed.mimeType, claimed.charset, 200, "OK", headers, claimed.stream)
    }

    private object UnavailableStream : InputStream() {
        override fun read(): Int = throw IOException("Bridge payload is no longer available")
        override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("Bridge payload is no longer available")
    }
}
