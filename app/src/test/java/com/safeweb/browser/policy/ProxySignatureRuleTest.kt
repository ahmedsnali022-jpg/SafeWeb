package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        "https://thin.example/index.php?_proxurl=https%3A%2F%2Fexample.com",
        "https://thin.example/browse.php?u=https%3A%2F%2Fexample.com%2F&b=0",
        "https://thin.example/?https://example.com",
        "https://thin.example/?quest=https%3A%2F%2Fexample.com",
        "https://thin.example/main/https://example.com",
        "https://example-com.translate.goog/page?_x_tr_sl=auto",
        "https://translate.goog/https://example.com",
        // Textise: the parameter name is the signature, and the value still has to be an address.
        "https://thin.example/showText.aspx?strURL=https%3A%2F%2Fexample.com",
        // PHProxy's encrypted mode: a ciphertext, not an address, so the name is what is read.
        "https://thin.example/index.php?_proxurl=aHR0cHM6Ly9leGFtcGxlLmNvbQ==",
        // CGIProxy: the target is in the path with no scheme, which is why it needs its own rule.
        "https://thin.example/nph-proxy.cgi/0000/http/example.com/",
        "https://thin.example/nph-proxy.pl/0000/http/example.com/",
        // Framework internals that no ordinary site puts in a path.
        "https://thin.example/scramjet/controller.sw.js",
        "https://thin.example/hammerhead.js",
        "https://thin.example/worker-hammerhead.js",
        "https://thin.example/transport-worker.js",
        "https://thin.example/womginxaddcookie/123/https%3A%2F%2Fexample.com",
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
        // The same parameter name with something that is not an address in it.
        "https://example.com/showText.aspx?strURL=page-2",
        // A file that merely mentions the script name is not a script.
        "https://example.com/docs/about-nph-proxy-cgi.html",
    )

    @Test
    fun theSignatureShapesAreNamed() {
        // Every unnamed shape in one message: a per-URL assertion only ever names the first one,
        // and the build log is where this gets read.
        val unnamed = proxies.filter { ProxySignatureRule.hit(it) == null }
        assertTrue("shapes not named: $unnamed", unnamed.isEmpty())
    }

    @Test
    fun ordinaryAddressesAreNotNamed() {
        for (url in ordinary) assertNull(url, ProxySignatureRule.hit(url))
    }
}

/** The globals rule, and the one case that must never close: a page the tables allow. */
class ProxyGlobalRuleTest {

    private fun verdict(global: String) = PageInspector.Verdict(
        url = "https://example.com/",
        textLength = 500,
        scriptHosts = emptyList(),
        frameHosts = emptyList(),
        canvasCount = 0,
        paintedRatio = 0.0,
        formCount = 0,
        proxyGlobal = global,
    )

    /**
     * The yield to the allowlist is gone, and this test is the reason it is safe to remove:
     * an allowlisted host serving a single-file proxy defines one of these names, and nothing
     * an ordinary allowlisted page defines looks like them.
     */
    @Test
    fun anAllowedPageIsClosedForDefiningAGlobal() {
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.proxyGlobalReason(verdict("__uv\$config"), pageAllowed = true),
        )
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.proxyGlobalReason(verdict("__bareMux"), pageAllowed = true),
        )
    }

    @Test
    fun aPageNobodyVettedIsClosedWhenItDefinesOne() {
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.proxyGlobalReason(verdict("__uv\$config"), pageAllowed = false),
        )
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.proxyGlobalReason(verdict("__scramjet_controller"), pageAllowed = false),
        )
    }

    @Test
    fun aPageWithNoGlobalIsNotClosed() {
        assertNull(PageInspector.proxyGlobalReason(verdict(""), pageAllowed = false))
    }
}
