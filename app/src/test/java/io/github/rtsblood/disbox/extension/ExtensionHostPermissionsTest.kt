package io.github.rtsblood.disbox.extension

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionHostPermissionsTest {
    private fun allows(url: String) = ExtensionHostPermissions.allows(url.toHttpUrl())

    @Test
    fun `discord hosts and subdomains are allowed over https`() {
        assertTrue(allows("https://cdn.discordapp.com/attachments/1/2/file_0?ex=1&is=2&hm=3"))
        assertTrue(allows("https://discordapp.com/api/webhooks/1/token/messages/2"))
        assertTrue(allows("https://discord.com/api/webhooks/1/token"))
        assertTrue(allows("https://media.discord.com/x"))
        assertTrue(allows("https://CDN.DiscordApp.com/x"))
    }

    @Test
    fun `look-alikes and other hosts are refused`() {
        assertFalse(allows("https://discordapp.com.evil.example/x"))
        assertFalse(allows("https://evildiscordapp.com/x"))
        assertFalse(allows("https://discord.co/x"))
        assertFalse(allows("https://media.discordapp.net/x"))
        assertFalse(allows("https://api.allorigins.win/raw?url=https://cdn.discordapp.com/x"))
        assertFalse(allows("https://127.0.0.1/x"))
        assertFalse(allows("https://localhost/x"))
    }

    @Test
    fun `cleartext, odd ports and userinfo are refused`() {
        assertFalse(allows("http://cdn.discordapp.com/x"))
        assertFalse(allows("https://cdn.discordapp.com:8443/x"))
        assertFalse(allows("https://user:pass@cdn.discordapp.com/x"))
        assertFalse(allows("https://cdn.discordapp.com@evil.example/x"))
    }
}
