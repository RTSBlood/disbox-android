package io.github.rtsblood.disbox.extension

import io.github.rtsblood.disbox.DisboxOrigin
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Holds fetched payloads until the page reads them through a one-shot, same-origin URL:
 * `https://disboxapp.github.io/__disbox_extension_bridge__/blob/<token>`.
 *
 * This replaces the extension's `data:` URL answer without base64-encoding megabytes across
 * the bridge: the page calls `fetch(data)` and `shouldInterceptRequest` streams the file.
 *
 * Tokens carry 256 bits of `SecureRandom`, can be claimed once, and expire after [ttlMillis].
 * Thread-safe: `register` runs on a coroutine, `claim` on a WebView I/O thread.
 */
class BridgeBlobStore(
    private val directory: File,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    class Claimed(
        val stream: InputStream,
        val mimeType: String,
        val charset: String?,
        val length: Long,
    )

    private class Entry(
        val file: File,
        val mimeType: String,
        val charset: String?,
        val length: Long,
        val createdAt: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    @Throws(IOException::class)
    fun createTempFile(): File {
        directory.mkdirs()
        return File.createTempFile("fetch-", ".part", directory)
    }

    /** Takes ownership of [file] and returns the token that unlocks it once. */
    fun register(file: File, mimeType: String, charset: String?): String {
        purgeExpired()
        val token = newToken()
        entries[token] = Entry(file, mimeType, charset, file.length(), clock())
        return token
    }

    fun urlFor(token: String): String = DisboxOrigin.ORIGIN + PATH_PREFIX + token

    /** Removes the token and returns its bytes, or `null` if unknown, expired or already used. */
    fun claim(token: String): Claimed? {
        purgeExpired()
        if (!TOKEN_PATTERN.matches(token)) return null
        val entry = entries.remove(token) ?: return null
        val input = try {
            FileInputStream(entry.file)
        } catch (_: IOException) {
            entry.file.delete()
            return null
        }
        // Unlink right away: the open descriptor keeps the bytes readable on Android, and nothing
        // is left on disk even if WebView never closes the stream.
        entry.file.delete()
        return Claimed(DeleteOnCloseInputStream(input, entry.file), entry.mimeType, entry.charset, entry.length)
    }

    fun purgeExpired() {
        val now = clock()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (now - entry.createdAt > ttlMillis) {
                iterator.remove()
                entry.file.delete()
            }
        }
    }

    /** Revokes every token (used when the page that requested them goes away). */
    fun clear() {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            iterator.remove()
            entry.file.delete()
        }
    }

    /** Deletes leftovers of a previous process that this instance does not track. */
    fun deleteUntrackedFiles(olderThan: Long) {
        val tracked = entries.values.mapTo(HashSet()) { it.file.absoluteFile }
        directory.listFiles()?.forEach { file ->
            if (file.absoluteFile !in tracked && file.lastModified() < olderThan) file.delete()
        }
    }

    private fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** Second chance for platforms that refuse to delete an open file (e.g. Windows JVM tests). */
    private class DeleteOnCloseInputStream(input: InputStream, private val file: File) : FilterInputStream(input) {
        override fun close() {
            try {
                super.close()
            } finally {
                file.delete()
            }
        }
    }

    companion object {
        const val PATH_PREFIX = "/__disbox_extension_bridge__/blob/"
        const val DEFAULT_TTL_MILLIS = 5 * 60_000L
        private const val TOKEN_BYTES = 32
        private val TOKEN_PATTERN = Regex("[A-Za-z0-9_-]{43}")

        /** Extracts the token from a request path, or `null` for any other path. */
        fun tokenFromPath(path: String?): String? =
            path?.takeIf { it.startsWith(PATH_PREFIX) }?.removePrefix(PATH_PREFIX)
    }
}
