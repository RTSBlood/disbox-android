package io.github.rtsblood.disbox.extension

import org.json.JSONArray
import org.json.JSONObject

/** The Chrome Web Store id of DisboxDownloader, hard-coded in the web app. */
const val DISBOX_EXTENSION_ID = "jklpfhklkhbfgeencifbmkoiaokeieah"

/** What `chrome.runtime.sendMessage`'s callback observes for one external message. */
sealed interface ExternalMessageOutcome {
    /** `sendResponse(response)` was called. */
    data class Respond(val response: JSONObject) : ExternalMessageOutcome

    /** The listener kept the channel open but never answered (port closes, `lastError` set). */
    data object NoResponse : ExternalMessageOutcome

    /** No extension with that id accepts messages from this page. */
    data object NoReceiver : ExternalMessageOutcome
}

/**
 * Clean-room reimplementation of the external-message behavior of the DisboxDownloader
 * extension (https://github.com/DisboxApp/extension, `background.js`):
 *
 * * falsy request, or request without a truthy `message`: the channel stays open and no
 *   answer is ever sent;
 * * `message` without a truthy `url`: answers `{ installed: true }` (presence probe);
 * * `message.url`: fetches it, answers `{ data }` (the body as a fetchable URL), and stays
 *   silent if the fetch fails.
 *
 * `request` is the JSON value sent by the page (`JSONObject`, `JSONArray`, `String`, `Number`,
 * `Boolean`, `JSONObject.NULL` or `null`), so JavaScript truthiness is reproduced exactly.
 *
 * @param fetchAsBridgeUrl performs the CORS-free fetch and returns a URL the page can pass to
 *   `fetch()` (the extension returned a `data:` URL), or `null` when the fetch failed.
 */
class DisboxExtensionBackground(
    private val fetchAsBridgeUrl: suspend (String) -> String?,
) {
    suspend fun onMessageExternal(extensionId: String, request: Any?): ExternalMessageOutcome {
        if (extensionId != DISBOX_EXTENSION_ID) return ExternalMessageOutcome.NoReceiver
        if (!isTruthy(request)) return ExternalMessageOutcome.NoResponse

        // Property access on a primitive or array yields `undefined` in JS.
        val message = (request as? JSONObject)?.opt("message")
        if (!isTruthy(message)) return ExternalMessageOutcome.NoResponse

        val url = (message as? JSONObject)?.opt("url")
        if (!isTruthy(url)) {
            return ExternalMessageOutcome.Respond(JSONObject().put("installed", true))
        }

        // Only a string can name a Discord URL; anything else would make fetch() fail.
        val target = url as? String ?: return ExternalMessageOutcome.NoResponse
        val data = fetchAsBridgeUrl(target) ?: return ExternalMessageOutcome.NoResponse
        return ExternalMessageOutcome.Respond(JSONObject().put("data", data))
    }

    companion object {
        /** JavaScript `ToBoolean` over org.json values. */
        fun isTruthy(value: Any?): Boolean = when (value) {
            null, JSONObject.NULL -> false
            is Boolean -> value
            is String -> value.isNotEmpty()
            is Number -> {
                // Statically typed Double: IEEE comparison, so -0.0 is falsy like +0.
                val number: Double = value.toDouble()
                number != 0.0 && !number.isNaN()
            }
            is JSONObject, is JSONArray -> true
            else -> true
        }
    }
}
