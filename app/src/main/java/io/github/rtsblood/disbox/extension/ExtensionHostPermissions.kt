package io.github.rtsblood.disbox.extension

import okhttp3.HttpUrl

/**
 * The extension manifest's `host_permissions` (any scheme, any path on `*.discordapp.com` and
 * `*.discord.com`), the only hosts the background fetch could read cross-origin, tightened to
 * HTTPS on 443. (Match patterns are not spelled out here: Kotlin block comments nest.)
 *
 * Matching is an exact or dot-prefixed comparison on OkHttp's canonical (lowercase, punycode)
 * host, so `discord.com.evil.example` and `evildiscord.com` are rejected.
 */
object ExtensionHostPermissions {
    private val DOMAINS = listOf("discordapp.com", "discord.com")

    fun allows(url: HttpUrl): Boolean =
        url.isHttps &&
            url.port == 443 &&
            url.username.isEmpty() &&
            url.password.isEmpty() &&
            DOMAINS.any { domain -> url.host == domain || url.host.endsWith(".$domain") }
}
