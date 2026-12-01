package io.github.rtsblood.disbox.extension

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.buffer
import okio.sink
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The extension's `fetch(url).then(r => r.blob())`, done natively so it is not subject to
 * CORS, as the extension's `host_permissions` allowed.
 *
 * * Every hop, redirects included, must pass [isAllowed] **before** any connection is opened
 *   (redirects are followed manually), so the page can't use the bridge to reach other hosts
 *   or the local network.
 * * The body is written to a temp file before the page is answered. A failure at any point
 *   gives `null`, the extension's "never responds", and the page falls back as in Chrome.
 * * Like `fetch()`, a non-2xx response is still a response: its body is returned (parity).
 * * Cancelling the calling coroutine cancels the HTTP call and deletes the partial file.
 * * URLs are never logged: Discord attachment URLs are signed credentials.
 */
class ExtensionFetcher(
    client: OkHttpClient,
    private val store: BridgeBlobStore,
    private val userAgent: () -> String?,
    private val isAllowed: (HttpUrl) -> Boolean = ExtensionHostPermissions::allows,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** Returns the one-shot bridge URL holding the response body, or `null`. */
    suspend fun fetch(rawUrl: String): String? {
        var url = rawUrl.toHttpUrlOrNull() ?: return null
        repeat(MAX_REDIRECTS + 1) {
            if (!isAllowed(url)) return null
            val request = Request.Builder()
                .url(url)
                .get()
                .apply { userAgent()?.let { header("User-Agent", it) } }
                .build()
            val call = client.newCall(request)
            val response = try {
                call.await()
            } catch (_: IOException) {
                return null
            }
            response.use {
                if (!it.isRedirect) return persist(call, it)
                url = it.header("Location")?.let { location -> it.request.url.resolve(location) } ?: return null
            }
        }
        return null
    }

    private suspend fun persist(call: Call, response: Response): String? {
        val body = response.body
        if (body.contentLength() > maxBytes) return null
        return withContext(io) {
            val file = try {
                store.createTempFile()
            } catch (_: IOException) {
                return@withContext null
            }
            // Reading the body blocks on the socket: cancel the call to unblock it promptly.
            val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            try {
                body.source().use { source ->
                    file.sink().buffer().use { sink ->
                        var total = 0L
                        while (true) {
                            ensureActive()
                            val read = source.read(sink.buffer, SEGMENT_BYTES)
                            if (read == -1L) break
                            total += read
                            if (total > maxBytes) throw IOException("Response body exceeds the bridge limit")
                            sink.emitCompleteSegments()
                        }
                    }
                }
                val contentType = body.contentType()
                val mimeType = contentType?.let { "${it.type}/${it.subtype}" } ?: DEFAULT_MIME_TYPE
                store.urlFor(store.register(file, mimeType, contentType?.charset()?.name()))
            } catch (_: IOException) {
                file.delete()
                null
            } catch (e: CancellationException) {
                file.delete()
                throw e
            } finally {
                cancelHook?.dispose()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 1L shl 30
        const val MAX_REDIRECTS = 5
        private const val SEGMENT_BYTES = 64L * 1024
        private const val DEFAULT_MIME_TYPE = "application/octet-stream"
    }
}

/** Suspends until OkHttp has the response headers, cancelling the call with the coroutine. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }
    })
    continuation.invokeOnCancellation { cancel() }
}
