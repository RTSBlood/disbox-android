package io.github.rtsblood.disbox.bridge

import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * An error crossing the bridge. [name] is a `DOMException` name (`AbortError`,
 * `NotAllowedError`…), `TypeError`, or [LAST_ERROR] for `chrome.runtime.lastError`.
 * Messages never contain URLs or file contents.
 */
class BridgeError(val name: String, override val message: String) : Exception(message) {
    companion object {
        const val LAST_ERROR = "RuntimeLastError"

        fun lastError(message: String) = BridgeError(LAST_ERROR, message)
        fun invalidState(message: String) = BridgeError("InvalidStateError", message)
        fun unknown() = BridgeError("UnknownError", "The operation failed for an unknown transient reason.")
    }
}

/** `{"v":1,"doc":"<uuid>","id":N,"method":"…","params":{…}}` sent by `disbox_bridge.js`. */
data class BridgeRequest(
    val id: Long,
    val doc: String,
    val method: String,
    val params: JSONObject,
)

object BridgeProtocol {
    const val VERSION = 1
    const val METHOD_HELLO = "hello"

    /** Base64 of a 1 MiB chunk is ~1.4 M chars; anything far beyond is rejected unparsed. */
    const val MAX_TEXT_MESSAGE_CHARS = 4 * 1024 * 1024

    fun parseRequest(text: String): BridgeRequest? {
        if (text.length > MAX_TEXT_MESSAGE_CHARS) return null
        val json = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return null
        }
        if (json.optInt("v", -1) != VERSION) return null
        val id = json.optLong("id", -1L)
        if (id !in 0L..0xFFFF_FFFFL) return null
        val method = json.optString("method")
        if (method.isEmpty()) return null
        val doc = json.optString("doc")
        val params = json.optJSONObject("params") ?: JSONObject()
        return BridgeRequest(id, doc, method, params)
    }

    fun success(id: Long, value: Any): String =
        JSONObject()
            .put("v", VERSION)
            .put("id", id)
            .put("ok", true)
            .put("value", value)
            .toString()

    fun failure(id: Long, error: BridgeError): String =
        JSONObject()
            .put("v", VERSION)
            .put("id", id)
            .put("ok", false)
            .put("error", JSONObject().put("name", error.name).put("message", error.message))
            .toString()

    fun event(name: String, params: JSONObject): String =
        JSONObject()
            .put("v", VERSION)
            .put("event", name)
            .put("params", params)
            .toString()
}

/**
 * A binary `stream.write` sent as an ArrayBuffer (no base64):
 * `"DBX1" | callId: u32 LE | streamId: u32 LE | payload`.
 */
class ChunkFrame(
    val callId: Long,
    val streamId: Int,
    val bytes: ByteArray,
    val offset: Int,
    val length: Int,
) {
    companion object {
        /** ASCII "DBX1" read as a little-endian u32. */
        const val MAGIC = 0x31584244
        const val HEADER_BYTES = 12
        const val MAX_PAYLOAD_BYTES = 4 * 1024 * 1024

        fun parse(data: ByteArray): ChunkFrame? {
            if (data.size < HEADER_BYTES || data.size - HEADER_BYTES > MAX_PAYLOAD_BYTES) return null
            val header = ByteBuffer.wrap(data, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            if (header.int != MAGIC) return null
            val callId = header.int.toLong() and 0xFFFF_FFFFL
            val streamId = header.int
            return ChunkFrame(callId, streamId, data, HEADER_BYTES, data.size - HEADER_BYTES)
        }

        fun encode(callId: Long, streamId: Int, payload: ByteArray): ByteArray =
            ByteBuffer.allocate(HEADER_BYTES + payload.size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(MAGIC)
                .putInt(callId.toInt())
                .putInt(streamId)
                .put(payload)
                .array()
    }
}
