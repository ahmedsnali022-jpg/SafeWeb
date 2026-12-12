package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every APK he installs arrives from a GitHub release, so the download path has to open as
 * a navigation at every hop: github.com, the asset redirect, and the host that serves the
 * bytes. If one hop closes, the update fails silently from his side and he cannot update
 * either app. This asserts the chain, and that the substrates beside it stay closed.
 */
class ReleaseDownloadChainTest {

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
    )

    @Test
    fun everyHopOfAReleaseDownloadOpens() {
        val p = policy()
        for (host in listOf(
            "github.com",              // the release page and the download link
            "api.github.com",          // the releases API, covered by the same parent
            "codeload.github.com",     // tarball and zipball downloads
            "objects.githubusercontent.com",        // where the asset redirect lands
            "release-assets.githubusercontent.com", // the newer asset host
        )) {
            assertEquals("$host must open as a navigation", NavBlockReason.NONE, p.navigationDecision(host))
            assertEquals("$host must open as a page", Decision.ALLOW, p.decide(host, isTopLevel = true))
        }
    }

    @Test
    fun theSubstratesBesideTheChainStayClosed() {
        val p = policy()
        for (host in listOf(
            "raw.githubusercontent.com",
            "gist.githubusercontent.com",
            "camo.githubusercontent.com",
            "avatars.githubusercontent.com",
            "media.githubusercontent.com",
            "private-user-images.githubusercontent.com",
            "anything.github.io",
            "someone.pages.dev",
        )) {
            assertEquals("$host must stay closed as a page", Decision.BLOCK, p.decide(host, isTopLevel = true))
        }
        assertEquals(NavBlockReason.SHARED_HOSTING, p.navigationDecision("raw.githubusercontent.com"))
    }
}
