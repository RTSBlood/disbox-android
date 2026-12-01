package io.github.rtsblood.disbox.extension

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors background.js `onMessageExternal` branch by branch. */
class DisboxExtensionBackgroundTest {
    private val fetched = mutableListOf<String>()
    private val background = DisboxExtensionBackground { url ->
        fetched += url
        if (url.contains("fail")) null else "https://disboxapp.github.io/__disbox_extension_bridge__/blob/token"
    }

    private fun request(json: String): Any = JSONObject("{\"r\":$json}").get("r")

    @Test
    fun `presence probe answers installed true`() = runTest {
        val outcome = background.onMessageExternal(DISBOX_EXTENSION_ID, request("""{"message":{}}"""))
        assertTrue(outcome is ExternalMessageOutcome.Respond)
        assertEquals(true, (outcome as ExternalMessageOutcome.Respond).response.getBoolean("installed"))
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `url message answers with data`() = runTest {
        val url = "https://cdn.discordapp.com/attachments/1/2/3_0?ex=a&is=b&hm=c"
        val outcome = background.onMessageExternal(DISBOX_EXTENSION_ID, request("""{"message":{"url":"$url"}}"""))
        assertEquals(listOf(url), fetched)
        val response = (outcome as ExternalMessageOutcome.Respond).response
        assertEquals("https://disboxapp.github.io/__disbox_extension_bridge__/blob/token", response.getString("data"))
        assertEquals(1, response.length())
    }

    @Test
    fun `failed fetch never responds`() = runTest {
        val outcome = background.onMessageExternal(DISBOX_EXTENSION_ID, request("""{"message":{"url":"https://cdn.discordapp.com/fail"}}"""))
        assertEquals(ExternalMessageOutcome.NoResponse, outcome)
    }

    @Test
    fun `falsy request or message never responds`() = runTest {
        for (value in listOf("null", "false", "0", "\"\"", "{}", """{"message":null}""", """{"message":0}""", """{"message":""}""", "[]", "\"text\"", "5")) {
            assertEquals(value, ExternalMessageOutcome.NoResponse, background.onMessageExternal(DISBOX_EXTENSION_ID, request(value)))
        }
        assertEquals(ExternalMessageOutcome.NoResponse, background.onMessageExternal(DISBOX_EXTENSION_ID, null))
    }

    @Test
    fun `truthy message without url answers installed`() = runTest {
        for (value in listOf("""{"message":true}""", """{"message":"x"}""", """{"message":[]}""", """{"message":{"url":""}}""", """{"message":{"url":0}}""")) {
            val outcome = background.onMessageExternal(DISBOX_EXTENSION_ID, request(value))
            assertTrue(value, outcome is ExternalMessageOutcome.Respond)
            assertEquals(true, (outcome as ExternalMessageOutcome.Respond).response.getBoolean("installed"))
        }
    }

    @Test
    fun `non string url is not fetched`() = runTest {
        val outcome = background.onMessageExternal(DISBOX_EXTENSION_ID, request("""{"message":{"url":{"href":"x"}}}"""))
        assertEquals(ExternalMessageOutcome.NoResponse, outcome)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `other extension ids have no receiver`() = runTest {
        assertEquals(ExternalMessageOutcome.NoReceiver, background.onMessageExternal("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", request("""{"message":{}}""")))
        assertEquals(ExternalMessageOutcome.NoReceiver, background.onMessageExternal("", request("""{"message":{}}""")))
    }

    @Test
    fun `truthiness follows JavaScript`() {
        val truthy = listOf<Any>(true, 1, -1, 0.5, "0", "false", JSONObject(), JSONArray())
        val falsy = listOf<Any?>(null, JSONObject.NULL, false, 0, 0L, 0.0, -0.0, Double.NaN, "")
        truthy.forEach { assertTrue("$it", DisboxExtensionBackground.isTruthy(it)) }
        falsy.forEach { assertTrue("$it", !DisboxExtensionBackground.isTruthy(it)) }
    }
}
