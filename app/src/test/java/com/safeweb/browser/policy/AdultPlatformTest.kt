package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The platforms he named: not adult sites, but platforms that host unmoderated adult content.
 * The class beats the allowlist, so these are blocked even though every one of them is a
 * popular domain that Tranco carries. Pinterest is deliberately outside the class.
 */
class AdultPlatformTest {

    private val assets = File("src/main/assets/policy")

    private fun policy(): BrowserPolicy = BrowserPolicy(
        noExceptionFiles = listOf(File(assets, "hard-block-h64.bin")),
        allowFile = File(assets, "safe-domains-h64.bin"),
        sharedHostingFile = File(assets, "shared-hosting-h64.bin"),
        essentialsFile = File(assets, "essentials-h64.bin"),
        arabCctlFile = File(assets, "arab-cctl-h64.bin"),
        nameRuleAllowFile = File(assets, "name-rule-allow-h64.bin"),
        adultSuspectFile = File(assets, "adult-suspect-h64.bin"),
        adultNameTerms = File(assets, "adult-name-terms.txt").readLines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") },
        knownFile = File(assets, "known-h64.bin"),
        adultPlatformFile = File(assets, "adult-platform-h64.bin"),
    )

    @Test
    fun theNamedPlatformsAreClosedAsPagesAndSubdomains() {
        val p = policy()
        for (host in listOf(
            "reddit.com", "old.reddit.com", "redd.it",
            "tumblr.com", "www.tumblr.com",
            "x.com", "twitter.com", "t.co",
            "imgur.com", "9gag.com", "9gag.com",
        )) {
            assertEquals("$host must be closed", Decision.BLOCK, p.decide(host, isTopLevel = true))
            assertEquals("$host reason", NavBlockReason.ADULT_PLATFORM, p.navigationDecision(host))
        }
    }

    @Test
    fun theClassBeatsTheAllowlist() {
        val p = policy()
        // imgur.com and 9gag.com are carried by the allowlist as well as this class, so the
        // allowlist alone would open them: the class is what closes them.
        for (host in listOf("imgur.com", "9gag.com")) {
            assertTrue("$host is expected to be an allowed name", p.explicitlyAllowed(host, false))
            assertTrue("$host is expected to be in the class", p.isAdultPlatform(host))
            assertEquals(Decision.BLOCK, p.decide(host, isTopLevel = true))
            assertEquals(NavBlockReason.ADULT_PLATFORM, p.navigationDecision(host))
        }
    }

    @Test
    fun pinterestIsNotCaughtByExtension() {
        val p = policy()
        assertFalse(p.isAdultPlatform("pinterest.com"))
        assertTrue(p.explicitlyAllowed("pinterest.com", false))
        assertEquals(Decision.ALLOW, p.decide("pinterest.com", isTopLevel = true))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("pinterest.com"))
    }
}
