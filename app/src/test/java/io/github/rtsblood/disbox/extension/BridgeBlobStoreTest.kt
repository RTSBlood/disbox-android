package io.github.rtsblood.disbox.extension

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeBlobStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var now = 1_000_000L
    private val store by lazy { BridgeBlobStore(temp.newFolder("bridge"), ttlMillis = 60_000, clock = { now }) }

    private fun registerText(text: String, mime: String = "text/plain"): String {
        val file = store.createTempFile()
        file.writeText(text)
        return store.register(file, mime, null)
    }

    @Test
    fun `token is claimed exactly once with its bytes and type`() {
        val token = registerText("hello", "video/mp4")
        val claimed = store.claim(token)
        assertNotNull(claimed)
        assertEquals("video/mp4", claimed!!.mimeType)
        assertEquals(5L, claimed.length)
        assertEquals("hello", claimed.stream.use { it.readBytes().decodeToString() })
        assertNull(store.claim(token))
    }

    @Test
    fun `file is gone after the stream is closed`() {
        val file = store.createTempFile().apply { writeText("x") }
        val token = store.register(file, "text/plain", null)
        store.claim(token)!!.stream.use { it.readBytes() }
        assertFalse(file.exists())
    }

    @Test
    fun `tokens expire and their files are deleted`() {
        val file = store.createTempFile().apply { writeText("x") }
        val token = store.register(file, "text/plain", null)
        now += 60_001
        assertNull(store.claim(token))
        assertFalse(file.exists())
    }

    @Test
    fun `clear revokes every token`() {
        val a = registerText("a")
        val b = registerText("b")
        store.clear()
        assertNull(store.claim(a))
        assertNull(store.claim(b))
    }

    @Test
    fun `tokens are unguessable url-safe and distinct`() {
        val tokens = (1..50).map { registerText("$it") }
        assertEquals(50, tokens.toSet().size)
        tokens.forEach { assertTrue(it, Regex("[A-Za-z0-9_-]{43}").matches(it)) }
        assertNotEquals(tokens[0], tokens[1])
    }

    @Test
    fun `malformed and unknown tokens are refused`() {
        assertNull(store.claim("../../etc/passwd"))
        assertNull(store.claim(""))
        assertNull(store.claim("a".repeat(43)))
    }

    @Test
    fun `urls and paths round trip`() {
        val token = registerText("x")
        val url = store.urlFor(token)
        assertEquals("https://disboxapp.github.io/__disbox_extension_bridge__/blob/$token", url)
        assertEquals(token, BridgeBlobStore.tokenFromPath("/__disbox_extension_bridge__/blob/$token"))
        assertNull(BridgeBlobStore.tokenFromPath("/web/static/js/main.js"))
        assertNull(BridgeBlobStore.tokenFromPath(null))
    }

    @Test
    fun `leftovers from previous processes are deleted`() {
        val dir = temp.newFolder("leftovers")
        val stale = java.io.File(dir, "fetch-old.part").apply { writeText("old"); setLastModified(1_000) }
        val fresh = BridgeBlobStore(dir)
        val trackedFile = fresh.createTempFile().apply { writeText("keep") }
        val token = fresh.register(trackedFile, "text/plain", null)
        fresh.deleteUntrackedFiles(olderThan = System.currentTimeMillis() + 10_000)
        assertFalse(stale.exists())
        assertNotNull(fresh.claim(token))
    }
}
