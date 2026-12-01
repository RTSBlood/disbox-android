package io.github.rtsblood.disbox

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.net.toUri
import androidx.core.view.updatePadding
import io.github.rtsblood.disbox.bridge.BridgeDependencies
import io.github.rtsblood.disbox.bridge.BridgeHost
import io.github.rtsblood.disbox.bridge.BridgeResponses
import io.github.rtsblood.disbox.bridge.ExtensionBridge
import io.github.rtsblood.disbox.download.DisboxDownloadListener
import io.github.rtsblood.disbox.extension.DisboxExtensionBackground
import io.github.rtsblood.disbox.extension.ExtensionFetcher
import io.github.rtsblood.disbox.storage.DocumentSaveTarget
import io.github.rtsblood.disbox.storage.SaveDocumentPicker
import io.github.rtsblood.disbox.web.DisboxChromeClient
import io.github.rtsblood.disbox.web.DisboxWebViewClient
import io.github.rtsblood.disbox.web.FileChooserController
import io.github.rtsblood.disbox.web.NavigationDecision
import io.github.rtsblood.disbox.web.NavigationPolicy
import io.github.rtsblood.disbox.web.WebViewHardening
import kotlinx.coroutines.launch

/**
 * Hosts the live Disbox web app with the DisboxDownloader extension built in.
 *
 * Rotation and theme changes are handled in place (`configChanges` in the manifest), so an
 * upload or download in progress is not interrupted.
 */
class MainActivity : ComponentActivity(), BridgeHost, DisboxWebViewClient.Callbacks {

    private val app: DisboxApplication get() = application as DisboxApplication

    private val fileChooser = FileChooserController(this, ::mimeTypeForExtension)
    private val savePicker = SaveDocumentPicker(this, ::discardDocument)

    private var webView: WebView? = null
    private var bridge: ExtensionBridge? = null
    private var mainFrameFailed = false

    private lateinit var webContainer: FrameLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var errorPanel: View
    private lateinit var errorTitle: TextView
    private lateinit var errorMessage: TextView
    private lateinit var retryButton: Button

    private val backToPreviousPage = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            webView?.takeIf { it.canGoBack() }?.goBack()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webContainer = findViewById(R.id.web_container)
        progressBar = findViewById(R.id.page_progress)
        errorPanel = findViewById(R.id.error_panel)
        errorTitle = findViewById(R.id.error_title)
        errorMessage = findViewById(R.id.error_message)
        retryButton = findViewById(R.id.retry_button)
        retryButton.setOnClickListener { retry() }
        applyWindowInsets(findViewById(android.R.id.content))
        onBackPressedDispatcher.addCallback(this, backToPreviousPage)

        createWebView()?.loadUrl(deepLink(intent) ?: DisboxOrigin.START_URL)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deepLink(intent)?.let { webView?.loadUrl(it) }
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        teardownWebView()
        fileChooser.cancelPending()
        super.onDestroy()
    }

    private fun createWebView(): WebView? {
        val view = try {
            WebView(this)
        } catch (_: RuntimeException) {
            // Android System WebView missing, disabled or mid-update.
            showFatal(R.string.error_webview_missing)
            return null
        }
        WebViewHardening.apply(view, BuildConfig.DEBUG)

        val userAgent = view.settings.userAgentString
        val fetcher = ExtensionFetcher(app.httpClient, app.blobStore, userAgent = { userAgent })
        val bridge = ExtensionBridge(
            BridgeDependencies(
                host = this,
                background = DisboxExtensionBackground(fetcher::fetch),
                contentResolver = applicationContext.contentResolver,
                blobStore = app.blobStore,
                cleanupScope = app.cleanupScope,
                mimeTypeForExtension = ::mimeTypeForExtension,
            ),
        )
        if (!bridge.install(view)) {
            // No origin-scoped messaging (WebView older than Chromium 82): refuse rather than
            // fall back to addJavascriptInterface, which every frame and origin could reach.
            view.destroy()
            showFatal(R.string.error_webview_outdated)
            return null
        }

        view.webViewClient = DisboxWebViewClient(app.blobStore, bridge, this)
        view.webChromeClient = DisboxChromeClient(fileChooser, ::onProgressChanged, logConsole = BuildConfig.DEBUG)
        view.setDownloadListener(DisboxDownloadListener(this, bridge))
        interceptServiceWorkerRequests()

        webContainer.addView(view, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        this.webView = view
        this.bridge = bridge
        return view
    }

    /** Bridge URLs must not escape to the network even if the site adds a service worker. */
    private fun interceptServiceWorkerRequests() {
        val store = app.blobStore
        ServiceWorkerController.getInstance().setServiceWorkerClient(
            object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                    BridgeResponses.intercept(store, request.url, request.method)
            },
        )
    }

    private fun teardownWebView() {
        bridge?.dispose()
        bridge = null
        webView?.let { view ->
            webContainer.removeView(view)
            view.stopLoading()
            view.destroy()
        }
        webView = null
    }

    /** Only links into the trusted web app are accepted from other apps. */
    private fun deepLink(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val url = intent.dataString ?: return null
        return url.takeIf { NavigationPolicy.decide(it) == NavigationDecision.LoadInApp }
    }

    private fun applyWindowInsets(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun onProgressChanged(progress: Int) {
        progressBar.progress = progress
        progressBar.isVisible = progress < 100
    }

    private fun updateBackNavigation() {
        backToPreviousPage.isEnabled = webView?.canGoBack() == true
    }

    private fun retry() {
        errorPanel.isVisible = false
        val view = webView
        if (view != null) view.reload() else recreate()
    }

    private fun showFatal(@StringRes message: Int) {
        errorTitle.setText(R.string.error_webview_title)
        errorMessage.setText(message)
        retryButton.isVisible = false
        errorPanel.isVisible = true
    }

    // DisboxWebViewClient.Callbacks

    override fun onOpenExternally(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.no_app_for_link)
        }
    }

    override fun onPageStarted(url: String?) {
        mainFrameFailed = false
        updateBackNavigation()
    }

    override fun onPageFinished(url: String?) {
        if (!mainFrameFailed) errorPanel.isVisible = false
        updateBackNavigation()
    }

    override fun onHistoryChanged() = updateBackNavigation()

    override fun onMainFrameError(description: String) {
        mainFrameFailed = true
        errorTitle.setText(R.string.error_title)
        errorMessage.text = getString(R.string.error_message, description)
        retryButton.isVisible = true
        errorPanel.isVisible = true
    }

    override fun onRendererGone(view: WebView) {
        if (view !== webView) return
        // The renderer crashed or was killed for memory: start over with a fresh WebView.
        teardownWebView()
        recreate()
    }

    // BridgeHost

    override suspend fun pickSaveDocument(suggestedName: String, mimeType: String): Uri? =
        savePicker.pick(suggestedName, mimeType)

    override fun displayNameOf(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        } catch (_: Exception) {
            null
        }

    override fun share(title: String?, text: String?, url: String?): Boolean {
        val body = listOfNotNull(text, url).joinToString("\n").ifEmpty { title.orEmpty() }
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, body)
        title?.let {
            send.putExtra(Intent.EXTRA_SUBJECT, it)
            send.putExtra(Intent.EXTRA_TITLE, it)
        }
        return try {
            startActivity(Intent.createChooser(send, title))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    override fun onFileSaved(displayName: String, inDownloads: Boolean) {
        toast(if (inDownloads) R.string.saved_to_downloads else R.string.saved_file, displayName)
    }

    private fun discardDocument(uri: Uri) {
        val resolver = applicationContext.contentResolver
        app.cleanupScope.launch { DocumentSaveTarget.delete(resolver, uri) }
    }

    private fun mimeTypeForExtension(extension: String): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)

    private fun toast(@StringRes message: Int, vararg args: Any) {
        Toast.makeText(this, getString(message, *args), Toast.LENGTH_SHORT).show()
    }
}
