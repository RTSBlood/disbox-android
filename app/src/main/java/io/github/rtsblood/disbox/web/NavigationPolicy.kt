package io.github.rtsblood.disbox.web

import io.github.rtsblood.disbox.DisboxOrigin
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

sealed interface NavigationDecision {
    /** Same origin as the trusted web app: keep it in the WebView. */
    data object LoadInApp : NavigationDecision

    /** Any other http(s) page: hand it to the user's browser. */
    data class OpenExternally(val url: String) : NavigationDecision

    /** Everything else (`intent:`, `file:`, `javascript:`, `content:`, malformed…). */
    data object Block : NavigationDecision
}

/**
 * Decides where a top-level navigation may go. URLs are re-parsed with OkHttp's WHATWG-style
 * parser rather than trusting `android.net.Uri`'s lenient host extraction.
 */
object NavigationPolicy {
    fun decide(rawUrl: String): NavigationDecision {
        val scheme = rawUrl.substringBefore(':', missingDelimiterValue = "").lowercase()
        if (scheme != "https" && scheme != "http") return NavigationDecision.Block
        val url = rawUrl.toHttpUrlOrNull() ?: return NavigationDecision.Block
        return if (DisboxOrigin.isTrusted(url)) {
            NavigationDecision.LoadInApp
        } else {
            NavigationDecision.OpenExternally(url.toString())
        }
    }
}
