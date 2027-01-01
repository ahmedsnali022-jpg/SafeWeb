package com.safeweb.browser.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The remote-list parser and its accept/refuse decision, pinned with the cases that decide
 * whether an update is safe: a narrow rule must not widen into a whole-host block, an
 * exception must subtract, and a bad download must keep the list in use.
 */
class FilterListUpdateTest {

    @Test
    fun wholeHostRulesInEveryAcceptedForm() {
        val parsed = FilterListUpdate.parse(
            """
            [Adblock Plus 2.0]
            ! Version: 202612311200
            ||ads.example.com^
            0.0.0.0 tracker.example.net
            plain.example.org
            *.wild.example.io
            """.trimIndent(),
        )
        assertEquals(
            setOf("ads.example.com", "tracker.example.net", "plain.example.org", "wild.example.io"),
            parsed.hosts,
        )
        assertEquals("202612311200", parsed.version)
    }

    @Test
    fun narrowRulesAreRefusedNotWidened() {
        val parsed = FilterListUpdate.parse(
            """
            ||ads.example.com/banner/*
            ||ads.example.com^${'$'}third-party
            ||ads.example.com^${'$'}domain=news.com
            example.com##.ad-banner
            /ad[s]?\./
            |https://ads.example.com/
            ads.example.com/banner.gif
            """.trimIndent(),
        )
        assertTrue(parsed.hosts.isEmpty())
        assertEquals(7, parsed.rejectedLines)
    }

    @Test
    fun exceptionsSubtractTheHostAndItsSubdomains() {
        val parsed = FilterListUpdate.parse(
            """
            ||tracker.example.com^
            ||cdn.tracker.example.com^
            ||other.example.com^
            @@||tracker.example.com^
            """.trimIndent(),
        )
        assertEquals(setOf("other.example.com"), parsed.hosts)
        assertEquals(setOf("tracker.example.com"), parsed.exceptions)
    }

    @Test
    fun aBareTldOrAddressIsNeverAHost() {
        assertNull(FilterListUpdate.hostOf("||com^"))
        assertNull(FilterListUpdate.hostOf("||127.0.0.1^"))
        assertNull(FilterListUpdate.hostOf("localhost"))
        assertNull(FilterListUpdate.hostOf("||ads.example.123^"))
        assertNull(FilterListUpdate.hostOf("||-ads.example.com^"))
        assertEquals("ads.example.com", FilterListUpdate.hostOf("||ADS.Example.COM.^"))
    }

    @Test
    fun aTruncatedOrShrunkenListIsRefused() {
        val small = FilterListUpdate.parse("||a.example.com^\n||b.example.com^")
        assertEquals(
            FilterListUpdate.Verdict.TOO_FEW,
            FilterListUpdate.verdict(small, minHosts = 5_000, previousHosts = 0, previousVersion = null),
        )
        val shrank = FilterListUpdate.Parsed(
            hosts = (1..100).map { "h$it.example.com" }.toSet(),
            exceptions = emptySet(), version = null,
            totalLines = 100, acceptedLines = 100, rejectedLines = 0,
        )
        assertEquals(
            FilterListUpdate.Verdict.SHRANK,
            FilterListUpdate.verdict(shrank, minHosts = 10, previousHosts = 1_000, previousVersion = null),
        )
        assertEquals(
            FilterListUpdate.Verdict.ACCEPT,
            FilterListUpdate.verdict(shrank, minHosts = 10, previousHosts = 150, previousVersion = null),
        )
    }

    @Test
    fun anOlderVersionIsRefusedAndAnUnknownFormatIsNeutral() {
        val parsed = FilterListUpdate.parse("! Version: 2026.1230.1\n||a.example.com^")
        assertEquals(
            FilterListUpdate.Verdict.OLDER_VERSION,
            FilterListUpdate.verdict(parsed, minHosts = 1, previousHosts = 0, previousVersion = "2026.1231.1"),
        )
        assertEquals(0, FilterListUpdate.compareVersions("release-9", "2026.1"))
        assertTrue(FilterListUpdate.compareVersions("2026.1231.2", "2026.1231.10") < 0)
        assertFalse(FilterListUpdate.compareVersions("202612311200", "202612301200") < 0)
    }

    @Test
    fun aListCannotBlockItsOwnSourceHosts() {
        val hosts = setOf("easylist.to", "to", "githubusercontent.com", "ads.example.com")
            .filter { it.contains('.') }.toSet()
        val kept = FilterListUpdate.withoutProtected(
            hosts, listOf("easylist.to", "raw.githubusercontent.com"),
        )
        assertEquals(setOf("ads.example.com"), kept)
    }
}
