package io.github.rtsblood.disbox.web

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import io.github.rtsblood.disbox.R

/** WebView settings: what the site needs on, everything else off. */
object WebViewHardening {
    // JavaScript is required by the site (a React app). Reviewed: no addJavascriptInterface,
    // only the trusted origin is loaded in-app, and the bridge is origin-scoped.
    @SuppressLint("SetJavaScriptEnabled")
    fun apply(webView: WebView, debuggable: Boolean) {
        WebView.setWebContentsDebuggingEnabled(debuggable)

        webView.settings.apply {
            // Required by the React app (state, webhook URL in localStorage).
            javaScriptEnabled = true
            domStorageEnabled = true
            // Legacy WebSQL switch, a no-op on current WebView; IndexedDB is always available.
            @Suppress("DEPRECATION")
            databaseEnabled = true

            // The app only ever loads https://disboxapp.github.io: no local file or provider URLs.
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // Popups (target=_blank, window.open) become top-level navigations, which
            // NavigationPolicy routes to the browser.
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false

            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
            safeBrowsingEnabled = true

            // The site is laid out for desktop; let users pinch-zoom.
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        // The site ships its own light/dark theme switch; never auto-invert it.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, false)
        }

        webView.setBackgroundColor(ContextCompat.getColor(webView.context, R.color.disbox_background))
    }
}
