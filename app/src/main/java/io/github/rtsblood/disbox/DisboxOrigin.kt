package io.github.rtsblood.disbox

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The only origin trusted with the embedded extension bridge. Mirrors the extension's
 * `externally_connectable.matches` (its `localhost` entry is a dev origin the APK never loads).
 *
 * Every check compares a parsed (scheme, host, port) tuple, never a string prefix, so
 * look-alikes such as `https://disboxapp.github.io.evil.example` or userinfo tricks fail.
 */
object DisboxOrigin {
    const val SCHEME = "https"
    const val HOST = "disboxapp.github.io"
    const val PORT = 443
    const val ORIGIN = "https://disboxapp.github.io"
    const val START_URL = "https://disboxapp.github.io/web/"

    fun isTrusted(url: HttpUrl): Boolean =
        url.scheme == SCHEME &&
            url.host == HOST &&
            url.port == PORT &&
            url.username.isEmpty() &&
            url.password.isEmpty()

    fun isTrusted(url: String?): Boolean = url?.toHttpUrlOrNull()?.let(::isTrusted) ?: false

    /** For origins WebView has already split into parts (`-1` = the scheme's default port). */
    fun isTrustedOrigin(scheme: String?, host: String?, port: Int): Boolean =
        scheme == SCHEME && host == HOST && (port == -1 || port == PORT)
}
