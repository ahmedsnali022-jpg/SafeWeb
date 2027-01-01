package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lookalike warning and the https upgrade as assertions: the real sites stay quiet,
 * the imitations ask, and local addresses are never upgraded into breakage.
 */
class PhishingHttpsGuardTest {

    private fun warns(url: String) = PhishingGuard.assess(url).warn

    @Test
    fun realBrandSitesStayQuiet() {
        assertFalse(warns("https://www.google.com/search?q=x"))
        assertFalse(warns("https://mail.google.com/mail/u/0/"))
        assertFalse(warns("https://www.google.com.eg/"))
        assertFalse(warns("https://www.youtube.com/watch?v=1"))
        assertFalse(warns("https://www.facebook.com/"))
        assertFalse(warns("https://web.whatsapp.com/"))
        assertFalse(warns("https://www.paypal.com/eg/home"))
        assertFalse(warns("https://www.amazon.eg/"))
        assertFalse(warns("https://github.com/ahmedsnali022-jpg/SafeWeb"))
        assertFalse(warns("https://en.wikipedia.org/wiki/Phishing"))
    }

    @Test
    fun ordinarySitesStayQuiet() {
        assertFalse(warns("https://www.bbc.com/news"))
        assertFalse(warns("https://example.com/"))
        assertFalse(warns("https://sub.domain.example.co.uk/page"))
        assertFalse(warns("https://my-local-bakery.com/"))
        // A suspicious TLD on its own is not a warning.
        assertFalse(warns("https://some-indie-game.xyz/"))
        // A single-script international name is not a warning.
        assertFalse(warns("https://xn--mgbaam7a8h.com/"))
    }

    @Test
    fun internalAndLocalNeverWarn() {
        assertFalse(warns("about:blank"))
        assertFalse(warns("file:///android_asset/homepage.html"))
        assertFalse(warns("https://appassets.androidplatform.net/assets/font.woff2"))
        assertFalse(warns("http://localhost:8080/"))
        assertFalse(warns("http://192.168.1.1/"))
        assertFalse(warns("http://router.local/"))
    }

    @Test
    fun misspellingsWarn() {
        assertTrue(warns("https://www.goggle.com/"))
        assertTrue(warns("https://googel.com/"))
        assertTrue(warns("https://facebok.com/login"))
        assertTrue(warns("https://instgram.com/"))
        assertTrue(warns("https://microsft.com/"))
        assertTrue(warns("https://paypai.com/"))
        assertEquals("google", PhishingGuard.assess("https://goggle.com/").brand)
    }

    @Test
    fun confusablesWarn() {
        assertTrue(warns("https://paypa1.com/"))
        assertTrue(warns("https://g00gle.com/"))
        assertTrue(warns("https://rnicrosoft.com/"))
        assertTrue(warns("https://faceb00k.com/"))
        // Cyrillic а inside a Latin name.
        val mixed = PhishingGuard.assess("https://p\u0430ypal.com/")
        assertTrue(mixed.warn)
        assertTrue(PhishingGuard.Reason.MIXED_SCRIPT in mixed.reasons)
    }

    @Test
    fun brandInFrontOfStrangerWarns() {
        for (url in listOf(
            "https://paypal.secure-login.xyz/",
            "https://google.com.evil-example.com/",
            "https://apple.id-verify.top/",
            "https://paypal-secure.com/",
            "https://securepaypal-login.com/",
            "https://google.xyz/",
        )) {
            val assessment = PhishingGuard.assess(url)
            assertTrue(
                "$url scored ${assessment.score} with ${assessment.reasons}",
                assessment.warn,
            )
        }
    }

    @Test
    fun userinfoTrickWarns() {
        val a = PhishingGuard.assess("https://www.google.com@evil-example.com/")
        assertTrue(a.warn)
        assertTrue(PhishingGuard.Reason.USERINFO_TRICK in a.reasons)
        assertEquals("evil-example.com", a.displayHost)
    }

    @Test
    fun punycodeIsDecodedForDisplay() {
        // xn--pypal-4ve is "pаypal" with a Cyrillic а.
        val a = PhishingGuard.assess("https://xn--pypal-4ve.com/")
        assertTrue(a.warn)
        assertTrue(PhishingGuard.Reason.PUNYCODE in a.reasons)
        assertTrue(a.displayHost.contains('\u0430'))
    }

    @Test
    fun httpsUpgradeRewritesOnlyTheScheme() {
        assertEquals(
            "https://example.com/path?q=1#frag",
            HttpsGuard.upgrade("http://example.com/path?q=1#frag"),
        )
        assertEquals("https://example.com/", HttpsGuard.upgrade("http://example.com:80/"))
        assertEquals(
            "https://example.com:8080/",
            HttpsGuard.upgrade("http://example.com:8080/"),
        )
        assertNull(HttpsGuard.upgrade("https://example.com/"))
        assertNull(HttpsGuard.upgrade("about:blank"))
        assertNull(HttpsGuard.upgrade("data:text/html,hi"))
    }

    @Test
    fun localHostsAreNotUpgraded() {
        assertNull(HttpsGuard.upgrade("http://localhost/admin"))
        assertNull(HttpsGuard.upgrade("http://192.168.0.1/"))
        assertNull(HttpsGuard.upgrade("http://10.0.0.5:8080/"))
        assertNull(HttpsGuard.upgrade("http://172.16.3.4/"))
        assertNull(HttpsGuard.upgrade("http://printer.local/"))
        assertNull(HttpsGuard.upgrade("http://nas.lan/"))
        assertNull(HttpsGuard.upgrade("http://intranet/page"))
        assertNull(HttpsGuard.upgrade("http://[::1]:8080/"))
        assertTrue(HttpsGuard.isLocalHost("files.home"))
        assertFalse(HttpsGuard.isLocalHost("example.com"))
        assertFalse(HttpsGuard.isLocalHost("8.8.8.8"))
    }

    @Test
    fun upgradeFailureCodes() {
        assertTrue(HttpsGuard.isUpgradeFailure(-2))
        assertTrue(HttpsGuard.isUpgradeFailure(-6))
        assertTrue(HttpsGuard.isUpgradeFailure(-8))
        assertTrue(HttpsGuard.isUpgradeFailure(-11))
        assertFalse(HttpsGuard.isUpgradeFailure(-1))
        assertFalse(HttpsGuard.isUpgradeFailure(-12))
    }

    @Test
    fun editDistanceCountsTranspositionAsOne() {
        assertEquals(1, PhishingGuard.editDistance("googel", "google"))
        assertEquals(1, PhishingGuard.editDistance("goggle", "google"))
        assertEquals(0, PhishingGuard.editDistance("google", "google"))
        assertTrue(PhishingGuard.editDistance("example", "google", 1) > 1)
    }
}
