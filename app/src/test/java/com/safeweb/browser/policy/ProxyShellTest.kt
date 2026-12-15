package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The proxy shells found on 2026-12-15: nine hosts on the allowlist that rendered somebody
 * else's proxy front end, and the free-hosting family behind two of them.
 *
 * The tables are read from the shipped assets, so a rebuilt table is tested by the next run.
 */
class ProxyShellTest {

    private val assets = File("src/main/assets/policy")

    private val nine = listOf(
        "denisonisd.org",
        "frog.hpsschools.org",
        "parkviewpylusd.org",
        "frogieone.theworkpc.com",
        "canvas.instructure.page.gd",
        "dgzfgfyfz.ceifjskdj.fwh.is",
        "ogdoh.ceifjskdj.fwh.is",
        "vu0f9yd9.ceifjskdj.fwh.is",
        "yd0yf9ydpyr.ceifjskdj.fwh.is",
    )

    private fun table(name: String) = HashTable(File(assets, name))

    /** The tables are looked up by walking parent suffixes, so the test has to as well. */
    private fun inTable(host: String, table: HashTable): Boolean {
        var h = host.lowercase().trimEnd('.')
        while (true) {
            if (table.containsHash(DomainHash.of(h))) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    @Test
    fun everyShellHostIsClosed() {
        val allow = table("safe-domains-h64.bin")
        val known = table("known-h64.bin")
        val hard = table("hard-block-h64.bin")
        for (host in nine) {
            assertFalse("$host is still on the allowlist", inTable(host, allow))
            assertFalse("$host is still on the known table", inTable(host, known))
            assertTrue(
                "$host has a route out",
                inTable(host, hard) || ProxyPlatformRule.hit(host) != null,
            )
        }
    }

    @Test
    fun theRepurposedDomainsCannotBeOpenedWithThePassword() {
        val hard = table("hard-block-h64.bin")
        for (host in listOf(
            "denisonisd.org", "hpsschools.org", "parkviewpylusd.org", "theworkpc.com",
        )) {
            assertTrue("$host is not hard-blocked", inTable(host, hard))
        }
    }

    @Test
    fun theFreeHostingProvidersAreFamilies() {
        assertNotNull(ProxyPlatformRule.hit("fwh.is"))
        assertNotNull(ProxyPlatformRule.hit("page.gd"))
        assertNotNull(ProxyPlatformRule.hit("anything.kesug.com"))
        assertNotNull(ProxyPlatformRule.hit("byet.host"))
        assertNotNull(ProxyPlatformRule.hit("is-a.dev"))
    }

    @Test
    fun realPagesStillOpen() {
        val allow = table("safe-domains-h64.bin")
        assertTrue(inTable("study.com", allow))
        assertTrue(inTable("dallasisd.org", allow))
        assertNull(ProxyPlatformRule.hit("study.com"))
        assertNull(ProxyPlatformRule.hit("dallasisd.org"))
        assertNull(BrandWordRule.hit("study.com"))
        assertNull(BrandWordRule.hit("dallasisd.org"))
    }

    @Test
    fun aTitleWearingAnotherSitesNameIsClosed() {
        val allowed = { h: String -> h == "study.com" }
        assertEquals(
            "study.com",
            PageInspector.brandTitleReason(verdict(title = "Study.com"), "denisonisd.org", allowed),
        )
        // The genuine page is titled with its own name and must not fire.
        assertNull(PageInspector.brandTitleReason(verdict(title = "Study.com"), "study.com", allowed))
        // A title that merely mentions the brand is not this shape.
        assertNull(
            PageInspector.brandTitleReason(
                verdict(title = "Study.com launches a new test"),
                "example.org",
                allowed,
            ),
        )
        // The cloaked second family names a search engine, not a domain, so the exact rule
        // leaves it to the tables, which already refuse that host.
        assertNull(
            PageInspector.brandTitleReason(
                verdict(title = "calculator - Google Search"),
                "ajhsvault.org",
                allowed,
            ),
        )
    }

    @Test
    fun theShellNavigationIsClosed() {
        val shell = PageInspector.Verdict(
            "https://denisonisd.org/", 900, emptyList(), emptyList(), 0, 0.0, 0,
            paths = listOf("/math/", "/partners.html", "/extras.html"),
        )
        assertNotNull(PageInspector.partnersExtrasReason(shell))
        val single = PageInspector.Verdict(
            "https://example.org/", 900, emptyList(), emptyList(), 0, 0.0, 0,
            paths = listOf("/partners.html"),
        )
        assertNull(PageInspector.partnersExtrasReason(single))
    }

    @Test
    fun aBrandStackedInFrontOfAnotherDomainIsRefused() {
        assertNotNull(BrandWordRule.hit("google.com.net.rotinwest.com"))
        assertNull(BrandWordRule.hit("google.com"))
        assertNull(BrandWordRule.hit("mail.google.com"))
        assertNull(BrandWordRule.hit("notgoogle.com"))
        assertNull(BrandWordRule.hit("dallasisd.org"))
    }

    @Test
    fun theTunnelPathsAreKnown() {
        assertNotNull(ProxyClass.pathHit("/wisp/"))
        assertNotNull(ProxyClass.pathHit("/bare/v1/"))
        assertNotNull(ProxyClass.pathHit("/bare/v2/"))
        assertNotNull(ProxyClass.pathHit("/bare/v3/"))
        assertNull(ProxyClass.pathHit("/articles/2026/some-story"))
    }

    private fun verdict(title: String) =
        PageInspector.Verdict(
            "https://denisonisd.org/", 900, emptyList(), emptyList(), 0, 0.0, 0,
            title = title,
        )
}
