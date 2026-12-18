package com.safeweb.browser.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The two decisions desktop mode makes without a phone in front of it: which site a host belongs
 * to, and which Chrome version the desktop user agent claims.
 *
 * The site key matters because it is what gets written down: if `www.` folded into one site and
 * `m.` did not, he would switch desktop on for a site and find it off again on the next page the
 * site sent him to.
 */
class DesktopModeTest {

    @Test
    fun theWwwPrefixIsTheSameSite() {
        assertEquals("pinterest.com", DesktopMode.siteKey("www.pinterest.com"))
        assertEquals("pinterest.com", DesktopMode.siteKey("pinterest.com"))
    }

    @Test
    fun theHostIsLowercasedAndTheTrailingDotDropped() {
        assertEquals("pinterest.com", DesktopMode.siteKey("WWW.Pinterest.COM."))
        assertEquals("example.com.eg", DesktopMode.siteKey("Example.com.eg"))
    }

    @Test
    fun otherSubdomainsAreTheirOwnSite() {
        // Deliberate: folding every subdomain would need a public suffix list, and guessing at
        // one makes every .co.za site a single site.
        assertEquals("m.pinterest.com", DesktopMode.siteKey("m.pinterest.com"))
        assertEquals("news.example.co.za", DesktopMode.siteKey("news.example.co.za"))
    }

    @Test
    fun anEmptyOrMissingHostHasNoSite() {
        assertNull(DesktopMode.siteKey(null))
        assertNull(DesktopMode.siteKey(""))
        assertNull(DesktopMode.siteKey("  "))
        assertNull(DesktopMode.siteKey("."))
    }

    @Test
    fun theDesktopAgentCopiesTheEnginesOwnVersion() {
        val webViewAgent = "Mozilla/5.0 (Linux; Android 13; Infinix X6837 Build/TP1A.220624.014; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.6099.230 Mobile Safari/537.36"
        assertEquals("120.0.6099.230", DesktopMode.chromeVersion(webViewAgent))
    }

    @Test
    fun aReducedVersionIsKeptAsItIs() {
        assertEquals("120.0.0.0", DesktopMode.chromeVersion("Mozilla/5.0 Chrome/120.0.0.0 Safari/537.36"))
    }

    @Test
    fun anAgentWithoutAVersionFallsBackRatherThanClaimingNothing() {
        assertEquals("120.0.0.0", DesktopMode.chromeVersion(null))
        assertEquals("120.0.0.0", DesktopMode.chromeVersion(""))
        assertEquals("120.0.0.0", DesktopMode.chromeVersion("Mozilla/5.0 (Linux; Android 13)"))
    }
}
