package io.github.rtsblood.disbox.download

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import io.github.rtsblood.disbox.DisboxOrigin
import io.github.rtsblood.disbox.R
import io.github.rtsblood.disbox.bridge.ExtensionBridge
import io.github.rtsblood.disbox.util.FileNames
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Downloads WebView itself can't save:
 * * `blob:` / `data:` (from `<a download>`): only the page can read them, so the bridge asks
 *   the shim to stream the bytes to MediaStore Downloads.
 * * `https:`: handed to the system DownloadManager (saved to Downloads, with a notification).
 */
class DisboxDownloadListener(
    private val context: Context,
    private val bridge: ExtensionBridge,
) : DownloadListener {

    override fun onDownloadStart(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?,
        contentLength: Long,
    ) {
        val fileName = FileNames.sanitize(URLUtil.guessFileName(url, contentDisposition, mimetype))
        when {
            url.startsWith("blob:", ignoreCase = true) -> {
                val trusted = DisboxOrigin.isTrusted(url.substring("blob:".length))
                if (!trusted || !bridge.requestBlobDownload(url, mimetype, fileName)) toast(R.string.download_failed)
            }
            url.startsWith("data:", ignoreCase = true) -> {
                if (!bridge.requestBlobDownload(url, mimetype, fileName)) toast(R.string.download_failed)
            }
            else -> enqueue(url, userAgent, mimetype, fileName)
        }
    }

    private fun enqueue(url: String, userAgent: String?, mimetype: String?, fileName: String) {
        val httpUrl = url.toHttpUrlOrNull()?.takeIf { it.isHttps }
        val manager = context.getSystemService<DownloadManager>()
        if (httpUrl == null || manager == null) {
            toast(R.string.download_failed)
            return
        }
        val request = DownloadManager.Request(httpUrl.toString().toUri()).apply {
            mimetype?.takeIf { it.isNotBlank() }?.let(::setMimeType)
            userAgent?.let { addRequestHeader("User-Agent", it) }
            CookieManager.getInstance().getCookie(httpUrl.toString())?.let { addRequestHeader("Cookie", it) }
            setTitle(fileName)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        }
        try {
            manager.enqueue(request)
            toast(R.string.download_started, fileName)
        } catch (_: IllegalArgumentException) {
            toast(R.string.download_failed)
        } catch (_: SecurityException) {
            toast(R.string.download_failed)
        }
    }

    private fun toast(@StringRes message: Int, vararg args: Any) {
        Toast.makeText(context, context.getString(message, *args), Toast.LENGTH_SHORT).show()
    }
}
