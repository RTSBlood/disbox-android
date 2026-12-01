package io.github.rtsblood.disbox.extension

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionFetcherTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var store: BridgeBlobStore
    private lateinit var bridgeDir: java.io.File

    @Before
    fun setUp() {
        server.start()
        bridgeDir = temp.newFolder("bridge")
        store = BridgeBlobStore(bridgeDir)
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
    }

    /** Test policy: the mock server stands in for Discord; "/blocked" paths are off-limits. */
    private fun fetcher(maxBytes: Long = ExtensionFetcher.DEFAULT_MAX_BYTES) = ExtensionFetcher(
        client = OkHttpClient(),
        store = store,
        userAgent = { "DisboxTest/1.0" },
        isAllowed = { url -> url.host == server.hostName && !url.encodedPath.startsWith("/blocked") },
        maxBytes = maxBytes,
    )

    private fun claimText(bridgeUrl: String): String {
        val token = bridgeUrl.substringAfterLast('/')
        return store.claim(token)!!.stream.use { it.readBytes().decodeToString() }
    }

    @Test
    fun `body is stored and returned as a one-shot same-origin url`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "video/mp4").body("chunk-bytes").build())
        val url = fetcher().fetch(server.url("/attachments/1/2/f_0").toString())
        assertNotNull(url)
        assertTrue(url!!.startsWith("https://disboxapp.github.io/__disbox_extension_bridge__/blob/"))
        val token = url.substringAfterLast('/')
        val claimed = store.claim(token)!!
        assertEquals("video/mp4", claimed.mimeType)
        assertEquals("chunk-bytes", claimed.stream.use { it.readBytes().decodeToString() })
        assertEquals("DisboxTest/1.0", server.takeRequest().headers["User-Agent"])
    }

    @Test
    fun `non 2xx bodies are returned like fetch() does`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(404).body("gone").build())
        val url = fetcher().fetch(server.url("/attachments/expired").toString())
        assertEquals("gone", claimText(url!!))
    }

    @Test
    fun `allowed redirects are followed`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/final").build())
        server.enqueue(MockResponse.Builder().code(200).body("done").build())
        val url = fetcher().fetch(server.url("/start").toString())
        assertEquals("done", claimText(url!!))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `redirect to a disallowed target is never requested`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/blocked/secret").build())
        assertNull(fetcher().fetch(server.url("/start").toString()))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `disallowed and malformed urls are refused without a request`() = runBlocking {
        assertNull(fetcher().fetch(server.url("/blocked").toString()))
        assertNull(fetcher().fetch("not a url"))
        assertNull(fetcher().fetch("file:///etc/passwd"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `oversized bodies fail and leave no file behind`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body("x".repeat(64)).build())
        assertNull(fetcher(maxBytes = 16).fetch(server.url("/big").toString()))
        assertEquals(0, bridgeDir.listFiles()!!.size)
    }

    @Test
    fun `network failures yield no response`() = runBlocking {
        val url = server.url("/down").toString()
        server.close()
        assertNull(fetcher().fetch(url))
    }
}
