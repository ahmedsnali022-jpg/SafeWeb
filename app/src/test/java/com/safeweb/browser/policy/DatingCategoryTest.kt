package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Dating and hookup services: their own class, and it beats the allowlist. */
class DatingCategoryTest {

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
        datingFile = File(assets, "dating-h64.bin"),
    )

    @Test
    fun theDatingServicesAreClosedAndPopularityDoesNotRescueThem() {
        val p = policy()
        for (host in listOf("tinder.com", "grindr.com", "bumble.com", "hinge.co", "badoo.com", "match.com")) {
            assertTrue("$host is expected to be a popular, allowed name", p.explicitlyAllowed(host, false))
            assertEquals("$host must be closed", Decision.BLOCK, p.decide(host, isTopLevel = true))
            assertEquals("$host reason", NavBlockReason.DATING, p.navigationDecision(host))
        }
    }

    @Test
    fun subdomainsAreClosedWithTheirService() {
        val p = policy()
        assertEquals(Decision.BLOCK, p.decide("m.tinder.com", isTopLevel = true))
        assertEquals(NavBlockReason.DATING, p.navigationDecision("m.tinder.com"))
    }
}
