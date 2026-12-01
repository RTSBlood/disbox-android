package io.github.rtsblood.disbox.web

import io.github.rtsblood.disbox.DisboxOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyTest {
    private fun decide(url: String) = NavigationPolicy.decide(url)

    @Test
    fun `the web app and its routes stay in app`() {
        for (url in listOf(
            "https://disboxapp.github.io/web/",
            "https://disboxapp.github.io/web/setup",
            "https://disboxapp.github.io/web/?/file/&name=a.png~and~size=3#eJy",
            "https://disboxapp.github.io/web/file/?name=a.png&size=3#eJy",
            "https://DisboxApp.GitHub.io:443/web/home",
        )) {
            assertEquals(url, NavigationDecision.LoadInApp, decide(url))
        }
    }

    @Test
    fun `other web pages open in the browser`() {
        assertEquals(NavigationDecision.OpenExternally("https://github.com/DisboxApp/web"), decide("https://github.com/DisboxApp/web"))
        assertEquals(NavigationDecision.OpenExternally("https://discord.com/app"), decide("https://discord.com/app"))
        assertEquals(
            NavigationDecision.OpenExternally("https://chrome.google.com/webstore/detail/disboxdownloader/jklpfhklkhbfgeencifbmkoiaokeieah"),
            decide("https://chrome.google.com/webstore/detail/disboxdownloader/jklpfhklkhbfgeencifbmkoiaokeieah"),
        )
    }

    @Test
    fun `look-alike origins are not trusted`() {
        for (url in listOf(
            "https://disboxapp.github.io.evil.example/web/",
            "https://evil.github.io/web/",
            "http://disboxapp.github.io/web/",
            "https://disboxapp.github.io:8443/web/",
            "https://user@disboxapp.github.io/web/",
        )) {
            assertTrue(url, decide(url) is NavigationDecision.OpenExternally)
        }
    }

    @Test
    fun `non web schemes are blocked`() {
        for (url in listOf(
            "intent://scan/#Intent;scheme=zxing;end",
            "javascript:alert(1)",
            "file:///sdcard/secret",
            "content://media/external/1",
            "data:text/html,hi",
            "market://details?id=x",
            "about:blank",
            "",
            "https://",
        )) {
            assertEquals(url, NavigationDecision.Block, decide(url))
        }
    }

    @Test
    fun `origin tuple checks for WebView-provided origins`() {
        assertTrue(DisboxOrigin.isTrustedOrigin("https", "disboxapp.github.io", -1))
        assertTrue(DisboxOrigin.isTrustedOrigin("https", "disboxapp.github.io", 443))
        assertFalse(DisboxOrigin.isTrustedOrigin("http", "disboxapp.github.io", -1))
        assertFalse(DisboxOrigin.isTrustedOrigin("https", "disboxapp.github.io.evil.example", -1))
        assertFalse(DisboxOrigin.isTrustedOrigin("https", "disboxapp.github.io", 444))
        assertFalse(DisboxOrigin.isTrustedOrigin(null, null, -1))
    }
}
