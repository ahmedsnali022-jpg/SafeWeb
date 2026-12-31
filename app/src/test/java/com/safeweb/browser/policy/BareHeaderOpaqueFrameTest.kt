package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three doors left after the stock proxy paths were closed: a bare server on a
 * moved endpoint, named by its headers; an opaque frame stretched over the screen;
 * and a data:/blob: document as the page, which the WebView client now refuses on
 * every route in. The first two are decided here, in pure rules.
 */
class BareHeaderOpaqueFrameTest {

    @Test
    fun aBareRequestNamesItselfInItsHeaders() {
        assertNotNull(
            ProxyClass.headerHit(
                mapOf(
                    "x-bare-host" to "example.com",
                    "x-bare-protocol" to "https:",
                    "x-bare-path" to "/",
                    "x-bare-port" to "443",
                )
            )
        )
        // One header is enough, and the name's case does not matter: a client that
        // trims the optional headers is still speaking bare.
        assertNotNull(ProxyClass.headerHit(mapOf("X-Bare-Host" to "example.com")))
        assertNotNull(ProxyClass.headerHit(mapOf("x-bare-forward-headers" to "[]")))
    }

    @Test
    fun ordinaryHeadersAreNotABareServer() {
        assertNull(ProxyClass.headerHit(null))
        assertNull(ProxyClass.headerHit(emptyMap()))
        assertNull(
            ProxyClass.headerHit(
                mapOf(
                    "Accept" to "text/html",
                    "Referer" to "https://example.com/",
                    "X-Requested-With" to "XMLHttpRequest",
                    // A prefix that merely contains the word is not the protocol.
                    "x-barefoot" to "1",
                    "x-not-bare-host" to "example.com",
                )
            )
        )
    }

    @Test
    fun theInPageGuardRefusesBareHeadersToo() {
        // The gate reads the headers the WebView reports; the guard refuses the
        // request in the page, for the headers a WebView may not report.
        assertTrue(PageInspector.networkGuardScript().contains("x-bare-"))
        assertTrue(PageInspector.script().contains("opaqueRatio"))
    }

    private fun verdict(ratio: Double, nested: List<String> = emptyList()) =
        PageInspector.Verdict(
            "https://front.example/", 900, emptyList(), emptyList(), 0, 0.0, 0,
            opaqueFrameRatio = ratio,
            opaqueNestedHosts = nested,
        )

    @Test
    fun aFullscreenOpaqueFrameOnAnUnlistedPageIsClosed() {
        val allowed = { _: String -> false }
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.opaqueFrameReason(verdict(1.0), "front.example", false, allowed),
        )
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.opaqueFrameReason(verdict(0.85), "front.example", false, allowed),
        )
    }

    @Test
    fun smallOpaqueFramesAreOrdinaryPlumbing() {
        val allowed = { _: String -> false }
        // Editors, payment widgets and ad slots: left alone at any size a widget
        // would use, on listed and unlisted pages alike.
        assertNull(PageInspector.opaqueFrameReason(verdict(0.0), "front.example", false, allowed))
        assertNull(PageInspector.opaqueFrameReason(verdict(0.3), "front.example", false, allowed))
        assertNull(PageInspector.opaqueFrameReason(verdict(0.84), "front.example", false, allowed))
    }

    @Test
    fun aFullscreenOpaqueFrameOnAnAllowedPageIsLeftAlone() {
        val allowed = { _: String -> false }
        assertNull(PageInspector.opaqueFrameReason(verdict(1.0), "docs.example", true, allowed))
    }

    @Test
    fun aFrameHiddenInsideAnOpaqueOneIsClosedEvenOnAnAllowedPage() {
        val allowed = { h: String -> h == "cdn.example" }
        // Half the screen or more, nesting a host nobody vetted: a direct frame to
        // that host would already have been refused by the frame rule.
        assertEquals(
            NavBlockReason.PROXY,
            PageInspector.opaqueFrameReason(
                verdict(0.6, listOf("hidden.example")), "docs.example", true, allowed,
            ),
        )
        // The page's own host, and a vetted host, nested the same way stay open.
        assertNull(
            PageInspector.opaqueFrameReason(
                verdict(0.6, listOf("docs.example", "cdn.example")), "docs.example", true, allowed,
            )
        )
        // Below half the screen the nested shape is a widget, not a cloak.
        assertNull(
            PageInspector.opaqueFrameReason(
                verdict(0.4, listOf("hidden.example")), "docs.example", true, allowed,
            )
        )
    }
}
