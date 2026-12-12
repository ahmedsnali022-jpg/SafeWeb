package com.safeweb.browser.filter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The matcher's semantics, pinned with the cases that decide whether a filter is honest: an
 * exception must win, a third-party rule must not fire on a first-party request, a domain rule
 * must not leak to another site, and a path rule must not match the wrong path.
 */
class FilterMatcherTest {

    private fun matcher(vararg rules: String): FilterMatcher {
        val blocked = longArrayOf(FilterMatcher.hash("ads.example.org"))
        return FilterMatcher(blocked, LongArray(0), rules.toList())
    }

    @Test
    fun aHostAnchorCoversItsSubdomainsAndNotItsNeighbours() {
        val m = matcher("B\t||doubleclick.net^")
        assertTrue(m.blocks("https://ad.doubleclick.net/pixel.gif", "news.com", "image"))
        assertTrue(m.blocks("https://doubleclick.net/x.js", "news.com", "script"))
        assertFalse(m.blocks("https://notdoubleclick.net/x.js", "news.com", "script"))
        assertFalse(m.blocks("https://doubleclick.net.example.com/x.js", "news.com", "script"))
    }

    @Test
    fun aRuleOnAParentHostBlocksAChild() {
        val m = matcher("B\t||doubleclick.net^")
        assertTrue(m.blocks("https://ad.doubleclick.net/pixel.gif", "news.com", "image"))
        assertTrue(m.blocks("https://a.b.doubleclick.net/pixel.gif", "news.com", "image"))
    }

    @Test
    fun anExceptionOnAChildBeatsABlockOnTheParent() {
        val m = matcher("B\t||tracker.net^", "X\t||cdn.tracker.net^")
        assertFalse(m.blocks("https://cdn.tracker.net/lib.js", "news.com", "script"))
        assertTrue(m.blocks("https://other.tracker.net/lib.js", "news.com", "script"))
    }

    @Test
    fun aRuleOnOneHostDoesNotReachASimilarNeighbour() {
        val m = matcher("B\t||example.com^")
        assertTrue(m.blocks("https://ads.example.com/x.gif", "news.com", "image"))
        assertFalse(m.blocks("https://notexample.com/x.gif", "news.com", "image"))
        assertFalse(m.blocks("https://example.com.evil.net/x.gif", "news.com", "image"))
    }

    @Test
    fun theWholeHostTableBlocks() {
        val m = matcher()
        assertTrue(m.blocks("https://ads.example.org/a.gif", "news.com", "image"))
        assertTrue(m.blocks("https://cdn.ads.example.org/a.gif", "news.com", "image"))
        assertFalse(m.blocks("https://example.org/a.gif", "news.com", "image"))
    }

    @Test
    fun anExceptionWins() {
        val m = matcher("B\t||tracker.net^", "X\t||tracker.net/allowed/")
        assertTrue(m.blocks("https://tracker.net/beacon", "news.com", "image"))
        assertFalse(m.blocks("https://tracker.net/allowed/beacon", "news.com", "image"))
    }

    @Test
    fun thirdPartyOnlyFiresAcrossSites() {
        val m = matcher("B\t||tracker.net^\tthird-party")
        assertTrue(m.blocks("https://tracker.net/beacon", "news.com", "image"))
        assertFalse(m.blocks("https://tracker.net/beacon", "tracker.net", "image"))
    }

    @Test
    fun aDomainRuleIsScopedToItsSite() {
        val m = matcher("B\t||cms.net/ads/\tdomain=news.com|blog.com")
        assertTrue(m.blocks("https://cms.net/ads/1.gif", "news.com", "image"))
        assertTrue(m.blocks("https://cms.net/ads/1.gif", "www.blog.com", "image"))
        assertFalse(m.blocks("https://cms.net/ads/1.gif", "other.com", "image"))
    }

    @Test
    fun aNegatedDomainKeepsTheRuleOffThatSite() {
        val m = matcher("B\t||cms.net/ads/\tdomain=news.com|~pay.news.com")
        assertTrue(m.blocks("https://cms.net/ads/1.gif", "news.com", "image"))
        assertFalse(m.blocks("https://cms.net/ads/1.gif", "pay.news.com", "image"))
    }

    @Test
    fun aTypeRuleOnlyFiresForItsType() {
        val m = matcher("B\t||media.net/clip\tmedia")
        assertTrue(m.blocks("https://media.net/clip.mp4", "news.com", "media"))
        assertFalse(m.blocks("https://media.net/clip.mp4", "news.com", "image"))
    }

    @Test
    fun aPathRuleDoesNotMatchAnotherPath() {
        val m = matcher("B\t||example.com/ads/")
        assertTrue(m.blocks("https://example.com/ads/1.png", "news.com", "image"))
        assertFalse(m.blocks("https://example.com/news/1.png", "news.com", "image"))
    }

    /**
     * The per-request budget. This does not prove the phone's cost, but it catches the mistake
     * that would make it slow: a linear walk over thousands of rules on every request. The
     * assertion is generous so a busy CI machine does not fail the build; the printed number is
     * the one to read.
     */
    @Test
    fun theCommonCaseStaysCheap() {
        val rules = ArrayList<String>()
        for (i in 0 until 4000) rules.add("B\t||host$i.example^\tthird-party")
        for (i in 0 until 2000) rules.add("B\t/banner$i/")
        val blocked = LongArray(2000) { FilterMatcher.hash("blocked$it.example") }.sortedArray()
        val m = FilterMatcher(blocked, LongArray(0), rules)
        val url = "https://sub.news.example/assets/picture.png"
        repeat(2000) { m.blocks(url, "news.example", "image") }
        val start = System.nanoTime()
        val iterations = 20000
        repeat(iterations) { m.blocks(url, "news.example", "image") }
        val perRequest = (System.nanoTime() - start) / iterations
        println("ad filter: $perRequest ns per request over ${m.ruleCount()} rules")
        assertTrue("the matcher walked every rule on a miss", perRequest < 200_000)
    }
}

/**
 * The bucketed matcher must agree with a plain scan over every rule. This is the test that
 * catches a precedence mistake: the buckets change which rules are looked at, never the order
 * they are judged in, and any disagreement is a bug in the bucketing.
 */
class FilterMatcherAgreementTest {

    private val rules = listOf(
        "B\t||tracker.net^",
        "B\t||tracker.net/allowed/\timportant",
        "X\t||tracker.net/allowed/ok",
        "B\t||cms.net/ads/\tdomain=news.com",
        "B\t/banner-",
        "B\t||media.net/clip\tmedia",
        "B\tads-bucket",
        "X\t||safe.net/",
        "B\t||safe.net/pixel",
        "B\t||third.net^\tthird-party",
    )

    private val urls = listOf(
        "https://tracker.net/beacon.gif",
        "https://tracker.net/allowed/ok/pixel.gif",
        "https://tracker.net/allowed/no.gif",
        "https://cms.net/ads/1.gif",
        "https://news.com/banner-1.png",
        "https://example.com/banner-2.png",
        "https://media.net/clip.mp4",
        "https://example.com/ads-bucket/x.js",
        "https://safe.net/pixel.gif",
        "https://safe.net/page.html",
        "https://third.net/x.js",
        "https://third.net/assets/app.css",
        "https://nothing.example/plain.png",
    )

    private val pages = listOf("news.com", "example.com", "safe.net", "third.net")

    @Test
    fun theBucketedMatcherAgreesWithTheScanOnEveryUrl() {
        val matcher = FilterMatcher(longArrayOf(FilterMatcher.hash("blocked.example")), LongArray(0), rules)
        var compared = 0
        for (url in urls) {
            for (page in pages) {
                for (type in listOf("script", "image", "media", "document")) {
                    val fast = matcher.blocks(url, page, type)
                    val slow = matcher.blocksLinear(url, page, type)
                    assertTrue(
                        "bucketed=$fast linear=$slow for $url on $page as $type",
                        fast == slow,
                    )
                    compared++
                }
            }
        }
        println("ad filter: $compared verdicts agreed between the bucketed matcher and the scan")
        assertTrue(compared > 100)
    }
}
