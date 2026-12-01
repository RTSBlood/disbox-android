package io.github.rtsblood.disbox.bridge

import android.content.res.AssetManager
import io.github.rtsblood.disbox.DisboxOrigin
import io.github.rtsblood.disbox.extension.DISBOX_EXTENSION_ID
import org.json.JSONObject

/** Builds the document-start script from `assets/disbox_bridge.js` and its runtime config. */
object BridgeScript {
    /** Name of the object `addWebMessageListener` injects; the shim hides it after capture. */
    const val OBJECT_NAME = "__disboxNative"
    const val ASSET_PATH = "disbox_bridge.js"
    const val CONFIG_PLACEHOLDER = "/*__DISBOX_BRIDGE_CONFIG__*/null"

    private const val BINARY_CHUNK_BYTES = 1024 * 1024
    private const val BASE64_CHUNK_BYTES = 512 * 1024

    fun build(assets: AssetManager, binaryMessages: Boolean): String {
        val source = assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
        return inject(source, binaryMessages)
    }

    fun inject(source: String, binaryMessages: Boolean): String {
        check(source.contains(CONFIG_PLACEHOLDER)) { "Bridge script is missing its config placeholder" }
        val config = JSONObject()
            .put("v", BridgeProtocol.VERSION)
            .put("origin", DisboxOrigin.ORIGIN)
            .put("objectName", OBJECT_NAME)
            .put("extensionId", DISBOX_EXTENSION_ID)
            .put("binary", binaryMessages)
            .put("chunkSize", if (binaryMessages) BINARY_CHUNK_BYTES else BASE64_CHUNK_BYTES)
        return source.replace(CONFIG_PLACEHOLDER, config.toString())
    }
}
