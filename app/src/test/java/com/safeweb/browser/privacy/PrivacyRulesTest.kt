package com.safeweb.browser.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cookie-exception and private-wipe decisions, without a phone: what he types is
 * what is enforced, an exception covers a site and its subdomains but never a lookalike,
 * and the shared private stores are wiped exactly when the session ends.
 */
class PrivacyRulesTest {

    @Test
    fun aTypedHostIsNormalized() {
        assertEquals("example.com", PrivacyRules.normalizeHost("https://www.Example.COM./login?x=1"))
        assertEquals("example.com", PrivacyRules.normalizeHost("*.example.com"))
        assertEquals("accounts.example.com", PrivacyRules.normalizeHost("accounts.example.com:8443"))
        assertEquals("example.co.uk", PrivacyRules.normalizeHost(" example.co.uk "))
    }

    @Test
    fun whatIsNotAHostIsRefused() {
        assertNull(PrivacyRules.normalizeHost(null))
        assertNull(PrivacyRules.normalizeHost(""))
        assertNull(PrivacyRules.normalizeHost("localhost"))
        assertNull(PrivacyRules.normalizeHost("192.168.1.1"))
        assertNull(PrivacyRules.normalizeHost("-bad.example.com"))
        assertNull(PrivacyRules.normalizeHost("bad..example.com"))
        assertNull(PrivacyRules.normalizeHost("example.c"))
        assertNull(PrivacyRules.normalizeHost("exa mple.com"))
    }

    @Test
    fun theExceptionListParsesAndRoundTrips() {
        val parsed = PrivacyRules.parseExceptions("Example.com, accounts.other.org\nnot a host; example.com")
        assertEquals(listOf("example.com", "accounts.other.org"), parsed)
        assertEquals("example.com, accounts.other.org", PrivacyRules.formatExceptions(parsed))
        assertEquals(emptyList<String>(), PrivacyRules.parseExceptions(null))
        assertEquals(emptyList<String>(), PrivacyRules.parseExceptions(" , ; "))
    }

    @Test
    fun anExceptionCoversTheSiteAndItsSubdomains() {
        val exceptions = listOf("example.com")
        assertTrue(PrivacyRules.isExcepted("example.com", exceptions))
        assertTrue(PrivacyRules.isExcepted("www.example.com", exceptions))
        assertTrue(PrivacyRules.isExcepted("accounts.example.com", exceptions))
        assertTrue(PrivacyRules.isExcepted("deep.accounts.example.com", exceptions))
    }

    @Test
    fun anExceptionNeverCoversALookalike() {
        val exceptions = listOf("example.com")
        assertFalse(PrivacyRules.isExcepted("notexample.com", exceptions))
        assertFalse(PrivacyRules.isExcepted("example.com.evil.com", exceptions))
        assertFalse(PrivacyRules.isExcepted("example.org", exceptions))
        assertFalse(PrivacyRules.isExcepted(null, exceptions))
        assertFalse(PrivacyRules.isExcepted("example.com", emptyList()))
    }

    @Test
    fun aSubdomainExceptionDoesNotWidenToTheParent() {
        assertFalse(PrivacyRules.isExcepted("example.com", listOf("accounts.example.com")))
        assertTrue(PrivacyRules.isExcepted("accounts.example.com", listOf("accounts.example.com")))
    }

    @Test
    fun thirdPartyCookiesAreRefusedByDefaultAndAllowedOnlyAsChosen() {
        // Blocking on, no exception: refused, whatever the top site is.
        assertFalse(PrivacyRules.acceptThirdPartyCookies(true, "news.example", emptyList()))
        assertFalse(PrivacyRules.acceptThirdPartyCookies(true, null, emptyList()))
        // Blocking on, excepted top site: allowed while he is on that site.
        assertTrue(
            PrivacyRules.acceptThirdPartyCookies(true, "accounts.example.com", listOf("example.com"))
        )
        // Blocking off by his choice: allowed, exceptions irrelevant.
        assertTrue(PrivacyRules.acceptThirdPartyCookies(false, "news.example", emptyList()))
    }

    @Test
    fun thePrivateStoresWipeOnlyWhenTheSessionEnds() {
        assertTrue(PrivacyRules.shouldWipePrivateSession(closingTabIsPrivate = true, remainingPrivateTabs = 0))
        assertFalse(PrivacyRules.shouldWipePrivateSession(closingTabIsPrivate = true, remainingPrivateTabs = 2))
        assertFalse(PrivacyRules.shouldWipePrivateSession(closingTabIsPrivate = false, remainingPrivateTabs = 0))
    }
}
