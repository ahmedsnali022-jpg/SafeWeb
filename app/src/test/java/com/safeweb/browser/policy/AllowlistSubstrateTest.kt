package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The allowlist may not carry the substrate a proxy is built on.
 *
 * A site can only host a proxy if it lets a page run arbitrary code or fetch arbitrary
 * addresses on the reader's behalf, so the platform, free-subdomain, dynamic-DNS,
 * playground, paste and file-hosting families are excluded before anything is added. This
 * reads the shipped tables and fails if a rebuild lets one back in, rather than leaving the
 * invariant true only by accident.
 */
class AllowlistSubstrateTest {

    private val assets = File("src/main/assets/policy")

    private fun values(file: File): LongArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return LongArray(bytes.size / 8) { buffer.getLong() }
    }

    @Test
    fun noAllowlistedHostIsASharedHostingPlatform() {
        val shared = HashTable(File(assets, "shared-hosting-h64.bin"))
        val hits = values(File(assets, "safe-domains-h64.bin")).filter { shared.containsHash(it) }
        assertEquals("allowlist entries that are also shared hosting", 0, hits.size)
    }

    @Test
    fun noAllowlistedHostIsAProxyPlatformFamily() {
        val families = ProxyPlatformRule.families.map { DomainHash.of(it) }.toSet()
        val hits = values(File(assets, "safe-domains-h64.bin")).filter { it in families }
        assertEquals("allowlist entries that are proxy platform families", 0, hits.size)
    }

    @Test
    fun theFamiliesAreNotEmptyAndAreRefusedAsPages() {
        assertTrue(ProxyPlatformRule.families.size > 50)
        for (family in ProxyPlatformRule.families) {
            assertTrue("$family must be refused as a page", ProxyPlatformRule.hit(family) != null)
            assertTrue(
                "a subdomain of $family must be refused as a page",
                ProxyPlatformRule.hit("proxy.$family") != null,
            )
        }
    }
}
