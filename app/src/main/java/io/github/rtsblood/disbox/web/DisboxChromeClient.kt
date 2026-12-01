package io.github.rtsblood.disbox.web

import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * File chooser and progress. Device permissions (camera, mic, location) are always denied:
 * Disbox needs none of them.
 *
 * @param logConsole forward page console output to logcat. Off in release builds, since the
 *   page's errors can contain the webhook URL.
 */
class DisboxChromeClient(
    private val fileChooser: FileChooserController,
    private val onProgress: (Int) -> Unit,
    private val logConsole: Boolean,
) : WebChromeClient() {

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean = fileChooser.show(filePathCallback, fileChooserParams)

    override fun onProgressChanged(view: WebView, newProgress: Int) = onProgress(newProgress)

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = !logConsole

    override fun onPermissionRequest(request: PermissionRequest) = request.deny()

    override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
        callback.invoke(origin, false, false)
    }
}
