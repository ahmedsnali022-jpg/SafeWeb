package com.safeweb.browser.policy

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The shipped signature shapes, and the ordinary web addresses that must never be read as
 * one. The gated shapes are tested in both directions on purpose: ?q=, ?url=, /session and
 * /main/ are all ordinary on real sites and only count when they carry an absolute URL.
 */
class ProxySignatureRuleTest {

    private val proxies = listOf(
        "https://thin.example/https://www.google.com/",
        "https://thin.example/uv/uv.config.js",
        "https://thin.example/uv/service/aHR0cHM6Ly9leGFtcGxlLmNvbQ==",
        "https://thin.example/scramjet/scramjet.js",
        "https://thin.example/~/sj/something",
        "https://thin.example/newsession",
        "https://thin.example/needpassword",
        "https://thin.example/bare/v3/",
        "https://thin.example/wisp/",
        "https://thin.example/?url=https%3A%2F%2Fexample.com",
        "https://thin.example/index.php?_proxurl=aHR0cHM6Ly9leGFtcGxlLmNvbQ",
        "https://thin.example/browse.php?u=https%3A%2F%2Fexample.com%2F&b=0",
        "https://thin.example/?https://example.com",
        "https://thin.example/?quest=https%3A%2F%2Fexample.com",
        "https://thin.example/main/https://example.com",
    )

    private val ordinary = listOf(
        "https://www.google.com/search?q=weather+cairo",
        "https://www.google.com/search?q=https%3A%2F%2Fexample.com",
        "https://duckduckgo.com/?q=https%3A%2F%2Fexample.com",
        "https://example.com/session/42",
        "https://example.com/main/",
        "https://example.com/gateway/health",
        "https://example.com/articles/2026/12/how-to",
        "https://example.com/?q=weather",
        "https://example.com/?u=someone",
        "https://example.com/?page=2",
        "https://en.wikipedia.org/wiki/Proxy_server",
        "https://www.youtube.com/watch?v=UVV1ASg7yt4",
        "https://github.com/user/repo/blob/main/file.js",
        "https://example.com/uv/",
        "https://example.com/static/app.bundle.js",
    )

    @Test
    fun theSignatureShapesAreNamed() {
        for (url in proxies) assertNotNull(url, ProxySignatureRule.hit(url))
    }

    @Test
    fun ordinaryAddressesAreNotNamed() {
        for (url in ordinary) assertNull(url, ProxySignatureRule.hit(url))
    }
}
