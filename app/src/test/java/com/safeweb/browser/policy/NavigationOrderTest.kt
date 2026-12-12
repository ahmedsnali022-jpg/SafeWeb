package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The order the policy is applied in, as an assertion.
 *
 * Mechanism rules come first, then the curated adult tiers, then the allowlists, then
 * default deny. Every case below is a host that two tables disagree about, so a change
 * that lets an allowlist answer before a mechanism rule fails here instead of on his phone.
 */
class NavigationOrderTest {

    /** A table of exactly these hosts, in the shipped format: FNV-1a 64, LE, sorted. */
    private fun table(vararg hosts: String): File {
        val file = File.createTempFile("policy-order", ".bin")
        file.deleteOnExit()
        // The table is sorted as unsigned 64-bit, so the test data has to be too: a plain
        // sorted() puts the negative Longs first and the lookup then misses half the table.
        val values = hosts.map { DomainHash.of(it) }.distinct()
            .sortedWith(compareBy { it xor Long.MIN_VALUE })
        val buffer = ByteBuffer.allocate(values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putLong(it) }
        file.writeBytes(buffer.array())
        return file
    }

    private fun policy(): BrowserPolicy = BrowserPolicy(
        noExceptionFiles = listOf(table("hard.example.test")),
        // Every host in this test is on the allowlist, so each answer below is the
        // allowlist losing to something above it rather than a host nobody knows.
        allowFile = table(
            "hard.example.test", "shared.example.test", "ess.example.test",
            "suspect.example.test", "page.example.test", "known.example.test",
        ),
        sharedHostingFile = table("shared.example.test", "ess.example.test"),
        essentialsFile = table("ess.example.test"),
        arabCctlFile = table(),
        nameRuleAllowFile = table(),
        adultSuspectFile = table("suspect.example.test"),
        adultNameTerms = listOf("exampleporn"),
        knownFile = table("known.example.test"),
    )

    @Test
    fun theHardBlockWinsOverTheAllowlist() {
        val p = policy()
        assertEquals(Decision.BLOCK, p.decide("hard.example.test", isTopLevel = true))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("hard.example.test"))
    }

    @Test
    fun sharedHostingWinsOverTheAllowlistAndTheEssentials() {
        val p = policy()
        assertEquals(Decision.BLOCK, p.decide("shared.example.test", isTopLevel = true))
        assertEquals(NavBlockReason.SHARED_HOSTING, p.navigationDecision("shared.example.test"))
        // Essentials carries this one too. A page host is not a page even when the
        // government list says the domain above it is fine.
        assertEquals(Decision.BLOCK, p.decide("ess.example.test", isTopLevel = true))
        assertEquals(NavBlockReason.SHARED_HOSTING, p.navigationDecision("ess.example.test"))
    }

    @Test
    fun theAdultTierWinsOverTheAllowlist() {
        val p = policy()
        assertEquals(Decision.BLOCK, p.decide("suspect.example.test", isTopLevel = true))
        assertEquals(NavBlockReason.ADULT_SUSPECT, p.navigationDecision("suspect.example.test"))
    }

    @Test
    fun theAllowlistOpensAndTheKnownTableOpens() {
        val p = policy()
        assertEquals(Decision.ALLOW, p.decide("page.example.test", isTopLevel = true))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("page.example.test"))
        assertEquals(Decision.ALLOW, p.decide("known.example.test", isTopLevel = true))
    }

    @Test
    fun aHostInNoTableIsDefaultDeny() {
        val p = policy()
        assertEquals(Decision.BLOCK, p.decide("nobody.example.test", isTopLevel = true))
        assertEquals(NavBlockReason.NOT_LISTED, p.navigationDecision("nobody.example.test"))
        // And the same host is not a stored allow: the password decides, nothing else.
        assertEquals(Decision.ALLOW, p.decide("nobody.example.test", isTopLevel = true, userAllowed = true))
    }

    @Test
    fun aPageHostStillServesAssets() {
        val p = policy()
        assertEquals(Decision.ALLOW, p.decide("shared.example.test", isTopLevel = false))
    }
}
