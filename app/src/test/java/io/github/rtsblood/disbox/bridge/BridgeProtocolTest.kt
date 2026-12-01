package io.github.rtsblood.disbox.bridge

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BridgeProtocolTest {
    @Test
    fun `parses a shim request`() {
        val request = BridgeProtocol.parseRequest(
            """{"v":1,"doc":"d-1","id":7,"method":"runtime.sendMessage","params":{"extensionId":"x","message":{"message":{}}}}""",
        )
        assertNotNull(request)
        assertEquals(7L, request!!.id)
        assertEquals("d-1", request.doc)
        assertEquals("runtime.sendMessage", request.method)
        assertEquals("x", request.params.getString("extensionId"))
    }

    @Test
    fun `rejects malformed, foreign-version and oversized messages`() {
        assertNull(BridgeProtocol.parseRequest("not json"))
        assertNull(BridgeProtocol.parseRequest("""{"v":2,"id":1,"method":"hello"}"""))
        assertNull(BridgeProtocol.parseRequest("""{"v":1,"id":1}"""))
        assertNull(BridgeProtocol.parseRequest("""{"v":1,"id":-1,"method":"hello"}"""))
        assertNull(BridgeProtocol.parseRequest("""{"v":1,"id":4294967296,"method":"hello"}"""))
        val huge = """{"v":1,"id":1,"method":"x","params":{"data":"${"a".repeat(BridgeProtocol.MAX_TEXT_MESSAGE_CHARS)}"}}"""
        assertNull(BridgeProtocol.parseRequest(huge))
    }

    @Test
    fun `missing params become an empty object`() {
        assertEquals(0, BridgeProtocol.parseRequest("""{"v":1,"id":1,"method":"hello"}""")!!.params.length())
    }

    @Test
    fun `replies and events have the shape the shim expects`() {
        val ok = JSONObject(BridgeProtocol.success(3, JSONObject().put("response", JSONObject().put("installed", true))))
        assertEquals(1, ok.getInt("v"))
        assertEquals(3, ok.getInt("id"))
        assertEquals(true, ok.getBoolean("ok"))
        assertEquals(true, ok.getJSONObject("value").getJSONObject("response").getBoolean("installed"))

        val failed = JSONObject(BridgeProtocol.failure(4, BridgeError("AbortError", "The user aborted a request.")))
        assertFalse(failed.getBoolean("ok"))
        assertEquals("AbortError", failed.getJSONObject("error").getString("name"))
        assertEquals("The user aborted a request.", failed.getJSONObject("error").getString("message"))

        val event = JSONObject(BridgeProtocol.event("download.requested", JSONObject().put("url", "blob:x")))
        assertEquals("download.requested", event.getString("event"))
        assertEquals("blob:x", event.getJSONObject("params").getString("url"))
    }

    @Test
    fun `chunk frames round trip with an ascii DBX1 header`() {
        val payload = ByteArray(300) { it.toByte() }
        val encoded = ChunkFrame.encode(callId = 0xFFFF_FFF0L, streamId = 9, payload = payload)
        assertArrayEquals("DBX1".toByteArray(Charsets.US_ASCII), encoded.copyOfRange(0, 4))
        val frame = ChunkFrame.parse(encoded)!!
        assertEquals(0xFFFF_FFF0L, frame.callId)
        assertEquals(9, frame.streamId)
        assertArrayEquals(payload, frame.bytes.copyOfRange(frame.offset, frame.offset + frame.length))
    }

    @Test
    fun `bad frames are ignored`() {
        assertNull(ChunkFrame.parse(ByteArray(11)))
        assertNull(ChunkFrame.parse(ByteArray(20)))
        assertNull(ChunkFrame.parse(ChunkFrame.encode(1, 1, ByteArray(ChunkFrame.MAX_PAYLOAD_BYTES + 1))))
        assertNotNull(ChunkFrame.parse(ChunkFrame.encode(1, 1, ByteArray(0))))
    }
}
