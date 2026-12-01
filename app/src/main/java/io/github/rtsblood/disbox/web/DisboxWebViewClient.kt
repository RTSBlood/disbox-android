package io.github.rtsblood.disbox.web

import android.graphics.Bitmap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.rtsblood.disbox.bridge.BridgeResponses
import io.github.rtsblood.disbox.bridge.ExtensionBridge
import io.github.rtsblood.disbox.extension.BridgeBlobStore

/**
 * Navigation policy, bridge payload serving, and page lifecycle signals. TLS errors keep
 * WebView's default handling (cancel); this client never calls `proceed()`.
 */
class DisboxWebViewClient(
    private val blobStore: BridgeBlobStore,
    private val bridge: ExtensionBridge,
    private val callbacks: Callbacks,
) : WebViewClient() {

    interface Callbacks {
        fun onOpenExternally(url: String)
        fun onPageStarted(url: String?)
        fun onPageFinished(url: String?)
        fun onHistoryChanged()
        fun onMainFrameError(description: String)
        fun onRendererGone(view: WebView)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        return when (val decision = NavigationPolicy.decide(request.url.toString())) {
            NavigationDecision.LoadInApp -> false
            is NavigationDecision.OpenExternally -> {
                // Only a user's tap may launch another app; scripted redirects are dropped.
                if (request.hasGesture()) callbacks.onOpenExternally(decision.url)
                true
            }
            NavigationDecision.Block -> true
        }
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        BridgeResponses.intercept(blobStore, request.url, request.method)

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        bridge.onPageStarted(view, url)
        callbacks.onPageStarted(url)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        callbacks.onPageFinished(url)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        callbacks.onHistoryChanged()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) callbacks.onMainFrameError(error.description?.toString().orEmpty())
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        callbacks.onRendererGone(view)
        return true
    }
}
