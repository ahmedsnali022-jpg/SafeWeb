package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Tests over the shipped tables and the policy rules. The tables are read straight from
 * app/src/main/assets/policy, so a rebuilt table is tested by the next CI run.
 */
class PolicyTest {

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
    )

    @Test
    fun tableSizesMatchTheManifest() {
        val manifest = File(assets, "MANIFEST.txt").readText()
        val p = policy()
        assertEquals("safe-domains", countIn(manifest, "safe-domains-h64.bin"), p.allowCount)
        assertEquals("hard-block", countIn(manifest, "hard-block-h64.bin"), p.hardBlockCount)
        assertEquals("essentials", countIn(manifest, "essentials-h64.bin"), p.essentialsCount)
        assertEquals("shared-hosting", countIn(manifest, "shared-hosting-h64.bin"), p.sharedHostingCount)
    }

    /** A signed comparison silently misses about half of each table, so check both halves. */
    @Test
    fun everyTableValueIsFound() {
        for (name in listOf(
            "hard-block-h64.bin", "safe-domains-h64.bin",
            "shared-hosting-h64.bin", "essentials-h64.bin",
        )) {
            val file = File(assets, name)
            val table = HashTable(file)
            val bytes = file.readBytes()
            val values = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val n = bytes.size / 8
            val step = maxOf(1, n / 500)
            var i = 0
            while (i < n) {
                val v = values.getLong(i * 8)
                assertTrue("$name misses its own value at $i", table.containsHash(v))
                i += step
            }
        }
    }

    @Test
    fun tldGrantsCoverEverythingUnderThem() {
        val p = policy()
        assertEquals(NavBlockReason.NONE, p.navigationDecision("anything-at-all.gov"))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("new-dept.gov.eg"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("anything.casino"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("anything.xxx"))
    }

    @Test
    fun hardBlockBeatsEverythingElse() {
        val p = policy()
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("xvideos.com"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("www.facebook.com"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("x.com"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("web.telegram.org"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("omegle.com"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("tinder.com"))
    }

    @Test
    fun essentialsAndAllowlistAndSharedHosting() {
        val p = policy()
        assertEquals(NavBlockReason.NONE, p.navigationDecision("eta.gov.eg"))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("nbe.com.eg"))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("wikipedia.org"))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("youtube.com"))
        // Telegram is excluded on purpose since 2026-12-12: he asked for the app stores but not
        // for Telegram, so its hosts are out of the allowlist and fall to the password surface.
        assertEquals(NavBlockReason.NOT_LISTED, p.navigationDecision("telegram.org"))
        assertEquals(NavBlockReason.SHARED_HOSTING, p.navigationDecision("sites.google.com"))
        assertEquals(NavBlockReason.SHARED_HOSTING, p.navigationDecision("gateway.pinata.cloud"))
        assertEquals(NavBlockReason.NOT_LISTED, p.navigationDecision("random-nothing-abc123.com"))
    }

    @Test
    fun subresourcesPassUnlessHardBlocked() {
        val p = policy()
        assertEquals(Decision.ALLOW, p.decide("cdn.example-nowhere.com", isTopLevel = false))
        assertEquals(Decision.BLOCK, p.decide("xvideos.com", isTopLevel = false))
        assertEquals(Decision.BLOCK, p.decide("random-nothing-abc123.com", isTopLevel = true))
    }

    /**
     * A bare address is not a site any table can vouch for, and the unlisted-site path would hand
     * it the countdown he set for himself. It is refused for good instead, page and subresource
     * alike, because a proxy on a rotating address is exactly what that countdown would open.
     */
    @Test
    fun aBareAddressIsRefusedForGood() {
        val p = policy()
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("185.199.108.153"))
        assertEquals(NavBlockReason.HARD_BLOCKED, p.navigationDecision("[2001:db8::1]"))
        assertEquals(Decision.BLOCK, p.decide("185.199.108.153", isTopLevel = false))
        assertEquals(Decision.BLOCK, p.decide("2001:db8::1", isTopLevel = true))
        // A name that happens to start with digits is still a name, and follows the tables.
        assertEquals(NavBlockReason.NOT_LISTED, p.navigationDecision("123host.example"))
        assertTrue(isAddressHost("10.0.0.1"))
        assertTrue(isAddressHost("2001:db8::1"))
        assertFalse(isAddressHost("10.0.0"))
        assertFalse(isAddressHost("example.com"))
        assertFalse(isAddressHost("1.2.3.4.example.com"))
        assertFalse(isAddressHost(""))
    }

    /**
     * Pinterest's own CDN carries every script tag and every image on its sign-in page, so the
     * host is vetted the way youtube's asset hosts are. Without this row the page arrives as
     * HTML with no code on it and no button on it does anything, which is what he reported on
     * 2026-12-17 and again on 2026-12-18.
     */
    @Test
    fun pinterestCdnIsVettedSoItsCodeLoads() {
        val p = policy()
        assertTrue(p.explicitlyAllowed("s.pinimg.com", false))
        assertTrue(p.explicitlyAllowed("i.pinimg.com", false))
        assertEquals(Decision.ALLOW, p.decide("s.pinimg.com", isTopLevel = false))
        assertEquals(NavBlockReason.NONE, p.navigationDecision("pinterest.com"))
    }

    // ---- SafeSearch ----------------------------------------------------------------

    @Test
    fun safeSearchIsForcedAndIdempotent() {
        assertTrue(SafeSearch.enforce("https://www.google.com/search?q=cats").contains("safe=active"))
        assertTrue(SafeSearch.enforce("https://www.google.com/search?q=cats&safe=off").contains("safe=active"))
        assertFalse(SafeSearch.enforce("https://www.google.com/search?q=cats&safe=off").contains("safe=off"))
        assertTrue(SafeSearch.enforce("https://www.google.com.eg/search?q=cats").contains("safe=active"))
        assertTrue(SafeSearch.enforce("https://www.bing.com/search?q=cats").contains("adlt=strict"))
        assertTrue(SafeSearch.enforce("https://duckduckgo.com/?q=cats").contains("kp=1"))
        assertTrue(SafeSearch.enforce("https://search.yahoo.com/search?p=cats").contains("vm=r"))
        assertTrue(SafeSearch.enforce("https://searx.be/?q=cats").contains("safesearch=2"))
        assertEquals("https://example.com/?q=cats", SafeSearch.enforce("https://example.com/?q=cats"))
        val once = SafeSearch.enforce("https://www.google.com/search?q=cats&safe=off")
        assertEquals(once, SafeSearch.enforce(once))
    }

    @Test
    fun safeSearchOffValuesAreSpotted() {
        assertEquals("off", SafeSearch.disablingValue("https://www.bing.com/search?q=x&adlt=off"))
        assertEquals("-1", SafeSearch.disablingValue("https://duckduckgo.com/?q=x&kp=-1"))
        assertEquals("off", SafeSearch.disablingValue("https://www.google.com/search?q=x&safe=off"))
        assertEquals("0", SafeSearch.disablingValue("https://searx.be/?q=x&safesearch=0"))
        assertNull(SafeSearch.disablingValue("https://www.google.com/search?q=x&safe=active"))
        assertNull(SafeSearch.disablingValue("https://example.com/?safe=off"))
    }

    // ---- proxy classes -------------------------------------------------------------

    private val allowed = setOf("wikipedia.org", "google.com", "bbc.co.uk")
    private fun isAllowed(host: String) = host in allowed || allowed.any { host.endsWith(".$it") }
    private fun kind(url: String) = ProxyClass.classify(url, ::isAllowed)?.kind

    @Test
    fun translatorAndCacheAndIpfsAreCaught() {
        assertEquals(ProxyClass.Kind.TRANSLATOR, kind("https://example-com.translate.goog/page"))
        assertEquals(ProxyClass.Kind.TRANSLATOR, kind("https://translate.google.com/translate?sl=auto&u=https://evil.example"))
        assertEquals(ProxyClass.Kind.CACHE, kind("https://webcache.googleusercontent.com/search?q=cache:x"))
        assertEquals(ProxyClass.Kind.CACHE, kind("https://web.archive.org/web/2020/https://xvideos.com"))
        assertEquals(ProxyClass.Kind.CACHE, kind("https://archive.ph/abc"))
        assertNull(kind("https://web.archive.org/"))
        assertEquals(ProxyClass.Kind.IPFS, kind("https://ipfs.io/ipfs/Qm123"))
        assertEquals(ProxyClass.Kind.IPFS, kind("https://bafy123.ipfs.dweb.link/"))
    }

    @Test
    fun urlBoxIsCaughtOnlyWhenTheTargetIsNotAllowed() {
        assertEquals(ProxyClass.Kind.URL_BOX, kind("https://someproxy.example/?url=https://xvideos.com"))
        assertEquals(ProxyClass.Kind.URL_BOX, kind("https://someproxy.example/https://xvideos.com/x"))
        assertNull(kind("https://someproxy.example/?url=https://wikipedia.org"))
        assertNull(kind("https://www.google.com/search?q=https://xvideos.com"))
        assertNull(kind("https://example.com/?q=cats"))
        // A search engine's own result redirector is not a proxy: the destination is
        // checked as its own navigation.
        assertNull(kind("https://www.google.com/url?q=https://xvideos.com&sa=D"))
        assertNull(kind("https://www.bing.com/ck/a?u=https://xvideos.com"))
        assertNull(kind("https://www.youtube.com/redirect?q=https://xvideos.com"))
    }

    /**
     * The hole he described before he had seen the translate row: an allowed host is not an
     * allowed URL. bbc.co.uk is in the allowed set above, which is the whole point of the case,
     * and it still may not carry another address past the gate.
     */
    @Test
    fun anAllowedHostCarryingAnotherAddressIsStillAProxy() {
        assertEquals(
            ProxyClass.Kind.URL_BOX,
            kind("https://www.bbc.co.uk/news?url=https://evil.example/x"),
        )
        assertEquals(
            ProxyClass.Kind.URL_BOX,
            kind("https://www.bbc.co.uk/news?u=https://evil.example/x"),
        )
        // The same address with no second address in it is not a proxy, so the rule does not
        // close the site itself.
        assertNull(kind("https://www.bbc.co.uk/news"))
    }

    /** A vetted name in front of a translator is still a translator. */
    @Test
    fun aVettedHostIsNotAnExcuseForATranslateWrapper() {
        assertEquals(
            ProxyClass.Kind.TRANSLATOR,
            kind("https://www-bbc-co-uk.translate.goog/news"),
        )
    }

    /**
     * Only a verified password writes the allow list, and that starts at the type: a proof can
     * only be built for an action that asks for one. An action that opens nothing cannot be
     * dressed up as proof of anything.
     */
    @Test(expected = IllegalArgumentException::class)
    fun aProofCannotBeBuiltFromAnActionThatOpensNothing() {
        LockState.PasswordProof(GateRule.Action.BLOCK_SITE, ByteArray(32))
    }

    @Test
    fun aProofCanBeBuiltFromAnActionThatOpens() {
        val proof = LockState.PasswordProof(GateRule.Action.OPEN_WITH_PASSWORD, ByteArray(32))
        assertEquals(GateRule.Action.OPEN_WITH_PASSWORD, proof.action)
    }
    /** A reader host is caught on its subdomains too: an exact match let www. walk past it. */
    @Test
    fun aReaderHostIsCaughtOnItsSubdomainsToo() {
        assertEquals(ProxyClass.Kind.CACHE, kind("https://www.textise.net/showText.aspx?strURL=https://x.example/"))
        assertEquals(ProxyClass.Kind.CACHE, kind("https://textise.net/showText.aspx?strURL=https://x.example/"))
        assertEquals(ProxyClass.Kind.CACHE, kind("https://archive.ph/abc"))
    }

    /** And the reader is off the allowlist, so nothing opens it as an ordinary site either. */
    @Test
    fun theReaderIsNoLongerOnTheAllowlist() {
        assertFalse(
            "textise.net is back on the allowlist",
            policy().navigationDecision("www.textise.net") == NavBlockReason.NONE,
        )
    }

    /**
     * The small domains the school-proxy sweep found serving a front end are out of the table.
     * They were on it because the allowlist came from a popularity list, and a popularity
     * entry is not a vetted site.
     */
    @Test
    fun theProxyFrontsTheSweepFoundAreOffTheAllowlist() {
        val p = policy()
        for (host in listOf(
            "duck.classroomcommunity.com", "duckmathgames.com", "edu.rawr.africa.com",
            "english.pii.at", "eatingood.airlinemeals.net", "offensive-asian.mysaol.com",
            "notdominospizzeria.fluxus.org", "let-us-have-our-phones-out-of-class.nichesite.org",
            "strawberry.autos", "win11.blueedge.me", "study.englishbridalcouture.com",
        )) {
            assertFalse(
                "$host is still open as an ordinary site",
                p.navigationDecision(host) == NavBlockReason.NONE,
            )
        }
    }

    /**
     * Two entries the Shield side found when the allowlist was allowed to win: an image CDN and
     * a search engine's explicit-image host. They belong in the curated adult tier as well as in
     * the hard block, so the tier carries them rather than the allowlist deciding.
     */
    @Test
    fun theAdultCdnsAreInTheCuratedTierAndTheHardBlock() {
        val p = policy()
        assertTrue("phncdn.com is not hard-blocked", p.hardBlocked("phncdn.com"))
        assertTrue("explicit.bing.net is not hard-blocked", p.hardBlocked("explicit.bing.net"))
        val curated = HashTable(File(assets, "adult-confirmed-h64.bin"))
        assertTrue("phncdn.com is not in adult-confirmed", curated.containsHash(DomainHash.of("phncdn.com")))
        assertTrue(
            "explicit.bing.net is not in adult-confirmed",
            curated.containsHash(DomainHash.of("explicit.bing.net")),
        )
    }

    /**
     * A public library in Zeeland was being closed by a four-letter term in the adult name list.
     * The term is gone, and the place it was closing is not.
     */
    @Test
    fun theZeelandLibraryIsNotAnAdultName() {
        val p = policy()
        assertFalse("zebi.nl is closed as an adult name", p.nameMatched("zebi.nl"))
        assertFalse("zeeland.zebi.nl is closed as an adult name", p.nameMatched("zeeland.zebi.nl"))
    }

}

/** Pulls "964,303" style counts out of the shipped MANIFEST. */
private fun countIn(manifest: String, fileName: String): Int {
    val line = manifest.lineSequence().firstOrNull { it.contains(fileName) } ?: return -1
    val number = Regex("([0-9][0-9,]*)").find(line.substringAfter(fileName))?.groupValues?.get(1)
        ?: Regex("([0-9][0-9,]*)").find(line)?.groupValues?.get(1)
        ?: return -1
    return number.replace(",", "").toInt()

}
