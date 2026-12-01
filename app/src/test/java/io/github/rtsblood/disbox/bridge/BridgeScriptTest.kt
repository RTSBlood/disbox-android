package io.github.rtsblood.disbox.bridge

import io.github.rtsblood.disbox.extension.DISBOX_EXTENSION_ID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Checks the shipped asset against the config contract the native side injects. */
class BridgeScriptTest {
    private val source = File("src/main/assets/${BridgeScript.ASSET_PATH}").readText()

    @Test
    fun `asset has exactly one config placeholder`() {
        assertEquals(1, source.split(BridgeScript.CONFIG_PLACEHOLDER).size - 1)
    }

    @Test
    fun `injected config is valid and complete`() {
        for (binary in listOf(true, false)) {
            val script = BridgeScript.inject(source, binary)
            assertFalse(script.contains(BridgeScript.CONFIG_PLACEHOLDER))
            val json = Regex("const CONFIG = (\\{.*?\\});").find(script)!!.groupValues[1]
            val config = JSONObject(json)
            assertEquals(BridgeProtocol.VERSION, config.getInt("v"))
            assertEquals("https://disboxapp.github.io", config.getString("origin").replace("\\/", "/"))
            assertEquals(BridgeScript.OBJECT_NAME, config.getString("objectName"))
            assertEquals(DISBOX_EXTENSION_ID, config.getString("extensionId"))
            assertEquals(binary, config.getBoolean("binary"))
            assertTrue(config.getInt("chunkSize") <= ChunkFrame.MAX_PAYLOAD_BYTES)
        }
    }

    @Test
    fun `script avoids dangerous sinks`() {
        for (sink in listOf("eval(", "innerHTML", "outerHTML", "document.write", "new Function(")) {
            assertFalse(sink, source.contains(sink))
        }
    }
}
