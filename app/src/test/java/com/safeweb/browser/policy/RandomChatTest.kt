package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stranger-chat and video roulette: their own class, and it beats the allowlist. */
class RandomChatTest {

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
        randomChatFile = File(assets, "random-chat-h64.bin"),
    )

    @Test
    fun theStrangerChatServicesAreClosed() {
        val p = policy()
        for (host in listOf("ome.tv", "chatroulette.com", "chatrandom.com", "chatiw.com", "shagle.com", "camsurf.com")) {
            assertTrue("$host must be in the class", p.isRandomChat(host))
            assertEquals("$host must be closed", Decision.BLOCK, p.decide(host, isTopLevel = true))
        }
    }

    @Test
    fun messengersStayOpen() {
        val p = policy()
        assertEquals(NavBlockReason.NONE, p.navigationDecision("web.whatsapp.com"))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("www.messenger.com"))
    }
}
