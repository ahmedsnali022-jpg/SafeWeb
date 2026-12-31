package com.safeweb.browser.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fences around speculation, as assertions: a blocked host is never warmed, a
 * prefetch needs Wi-Fi and the same HTTPS host, and an action-shaped link gets nothing.
 */
class SpeedPolicyTest {

    private fun decide(
        url: String?,
        current: String? = "https://example.com/start",
        hints: LinkHints = LinkHints(),
        network: NetworkKind = NetworkKind.WIFI,
        dataSaver: Boolean = false,
        preconnect: Boolean = true,
        prefetch: Boolean = true,
        allowed: Boolean = true,
    ) = SpeedPolicy.decide(
        url = url,
        currentUrl = current,
        hints = hints,
        network = network,
        dataSaverActive = dataSaver,
        preconnectEnabled = preconnect,
        prefetchEnabled = prefetch,
        policyAllowed = allowed,
    )

    @Test
    fun sameHostHttpsOnWifiPrefetches() {
        assertEquals(
            SpeculationDecision.PREFETCH,
            decide("https://example.com/article/2"),
        )
    }

    @Test
    fun crossOriginOnlyPreconnects() {
        assertEquals(
            SpeculationDecision.PRECONNECT,
            decide("https://other.example.org/page"),
        )
    }

    @Test
    fun mobileDataNeverPrefetches() {
        assertEquals(
            SpeculationDecision.PRECONNECT,
            decide("https://example.com/article/2", network = NetworkKind.MOBILE),
        )
        assertEquals(
            SpeculationDecision.PRECONNECT,
            decide("https://example.com/article/2", network = NetworkKind.OTHER_METERED),
        )
    }

    @Test
    fun blockedOrUnlistedHostGetsNothing() {
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/article/2", allowed = false),
        )
    }

    @Test
    fun dataSaverStopsAllSpeculation() {
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/article/2", dataSaver = true),
        )
    }

    @Test
    fun switchesAreHonoured() {
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://other.example.org/", preconnect = false),
        )
        assertEquals(
            SpeculationDecision.PRECONNECT,
            decide("https://example.com/a", prefetch = false),
        )
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/a", preconnect = false, prefetch = false),
        )
    }

    @Test
    fun actionAndDownloadLinksGetNothing() {
        for (url in listOf(
            "https://example.com/login",
            "https://example.com/account/logout",
            "https://example.com/signin?next=/home",
            "https://example.com/checkout",
            "https://example.com/files/report.pdf",
            "https://example.com/app.apk",
            "https://example.com/watch?token=abc",
            "https://example.com/go?url=https://elsewhere.example.net/",
            "https://example.com/api/items",
            "https://example.com/delete/42",
        )) {
            assertEquals(url, SpeculationDecision.NONE, decide(url))
        }
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/file", hints = LinkHints(download = true)),
        )
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/page", hints = LinkHints(rel = "nofollow")),
        )
    }

    @Test
    fun nonWebAndPrivateAddressesGetNothing() {
        for (url in listOf(
            "javascript:alert(1)",
            "data:text/html,hi",
            "blob:https://example.com/x",
            "file:///etc/passwd",
            "https://127.0.0.1/admin",
            "https://192.168.1.1/",
            "https://localhost:8080/",
            "https://printer.local/",
            "https://user:pass@example.com/",
            "not a url",
            "",
            null,
        )) {
            assertEquals(url.toString(), SpeculationDecision.NONE, decide(url))
        }
    }

    @Test
    fun sameDocumentAndFragmentGetNothing() {
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/start#section"),
        )
    }

    @Test
    fun httpPageDoesNotPrefetch() {
        assertEquals(
            SpeculationDecision.PRECONNECT,
            decide(
                "https://example.com/a",
                current = "http://example.com/start",
            ),
        )
        assertEquals(
            SpeculationDecision.PRECONNECT,
            decide("http://example.com/a"),
        )
    }

    @Test
    fun offlineAndUnknownGetNothing() {
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/a", network = NetworkKind.OFFLINE),
        )
        assertEquals(
            SpeculationDecision.NONE,
            decide("https://example.com/a", network = NetworkKind.UNKNOWN),
        )
    }

    @Test
    fun dataSaverModes() {
        assertFalse(
            SpeedPolicy.dataSaverActive(DataSaverMode.OFF, NetworkKind.MOBILE, false)
        )
        assertTrue(
            SpeedPolicy.dataSaverActive(DataSaverMode.ON, NetworkKind.WIFI, false)
        )
        assertTrue(
            SpeedPolicy.dataSaverActive(DataSaverMode.AUTO, NetworkKind.MOBILE, false)
        )
        assertTrue(
            SpeedPolicy.dataSaverActive(DataSaverMode.AUTO, NetworkKind.OTHER_METERED, false)
        )
        assertFalse(
            SpeedPolicy.dataSaverActive(DataSaverMode.AUTO, NetworkKind.WIFI, false)
        )
        assertTrue(
            SpeedPolicy.dataSaverActive(DataSaverMode.AUTO, NetworkKind.WIFI, true)
        )
        // The legacy Save-Data switch still counts until the picker replaces it.
        assertTrue(
            SpeedPolicy.dataSaverActive(
                DataSaverMode.OFF, NetworkKind.WIFI, false, legacySaveDataHeader = true
            )
        )
    }

    @Test
    fun cacheModes() {
        assertEquals(
            SpeedPolicy.CACHE_LOAD_DEFAULT,
            SpeedPolicy.cacheMode(incognito = false, network = NetworkKind.WIFI),
        )
        assertEquals(
            SpeedPolicy.CACHE_LOAD_CACHE_ELSE_NETWORK,
            SpeedPolicy.cacheMode(incognito = false, network = NetworkKind.OFFLINE),
        )
        assertEquals(
            SpeedPolicy.CACHE_LOAD_NO_CACHE,
            SpeedPolicy.cacheMode(incognito = true, network = NetworkKind.OFFLINE),
        )
    }

    @Test
    fun cacheTrimNeedsSizeAndInterval() {
        val now = SpeedPolicy.CACHE_TRIM_MIN_INTERVAL_MS * 2
        assertTrue(
            SpeedPolicy.shouldTrimCache(SpeedPolicy.CACHE_CAP_BYTES + 1, 0L, now)
        )
        assertFalse(
            SpeedPolicy.shouldTrimCache(SpeedPolicy.CACHE_CAP_BYTES, 0L, now)
        )
        assertFalse(
            SpeedPolicy.shouldTrimCache(
                SpeedPolicy.CACHE_CAP_BYTES + 1, now - 1000, now
            )
        )
    }

    @Test
    fun fontAndImageDetection() {
        assertTrue(SpeedPolicy.isFontUrl("https://cdn.example.com/f.woff2?v=3"))
        assertTrue(SpeedPolicy.isFontUrl("https://cdn.example.com/f.TTF"))
        assertFalse(SpeedPolicy.isFontUrl("https://cdn.example.com/style.css"))
        assertTrue(SpeedPolicy.isImageUrl("https://cdn.example.com/a.webp#x"))
        assertFalse(SpeedPolicy.isImageUrl(null))
    }
}
