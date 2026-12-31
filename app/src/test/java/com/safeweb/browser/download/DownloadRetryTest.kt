package com.safeweb.browser.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Retry and range validation: what resumes on its own, and what must not. */
class DownloadRetryTest {

    @Test
    fun backoffDoublesAndCaps() {
        assertEquals(2_000L, DownloadRetry.delayMillis(1))
        assertEquals(4_000L, DownloadRetry.delayMillis(2))
        assertEquals(32_000L, DownloadRetry.delayMillis(5))
        assertEquals(60_000L, DownloadRetry.delayMillis(6))
        assertEquals(60_000L, DownloadRetry.delayMillis(20))
    }

    @Test
    fun cutConnectionsAreTransient() {
        assertTrue(DownloadRetry.isTransient(UnknownHostException("dns")))
        assertTrue(DownloadRetry.isTransient(SocketTimeoutException("read timed out")))
        assertTrue(DownloadRetry.isTransient(IOException("stream ended at 10 of 99 bytes")))
        assertTrue(DownloadRetry.isTransient(DownloadHttpException(503, "busy")))
        assertTrue(DownloadRetry.isTransient(DownloadHttpException(429, "slow down")))
    }

    @Test
    fun expiredLinksAndFullStorageAreNotRetried() {
        assertFalse(DownloadRetry.isTransient(DownloadHttpException(403, "expired")))
        assertFalse(DownloadRetry.isTransient(DownloadHttpException(404, "gone")))
        assertFalse(DownloadRetry.isTransient(DownloadHttpException(410, "gone")))
        assertFalse(DownloadRetry.isTransient(IOException("No space left on device")))
    }

    @Test
    fun aPolicyBlockIsNotAnExpiredLink() {
        assertFalse(DownloadRetry.isTransient(DownloadBlockedException("blocked by policy")))
        assertEquals(
            "This download is blocked: the file is on a site SafeWeb does not open.",
            DownloadRetry.describe(DownloadBlockedException("blocked by policy: https://x/")),
        )
    }

    @Test
    fun contentRangeParsesAndValidates() {
        val range = DownloadRanges.parse("bytes 100-199/1000")
        assertEquals(100L, range?.start)
        assertEquals(199L, range?.end)
        assertEquals(1000L, range?.total)
        assertTrue(DownloadRanges.matches("bytes 100-199/1000", 100, 199, 1000))
        // A server streaming from zero must be caught before its bytes land in a part.
        assertFalse(DownloadRanges.matches("bytes 0-999/1000", 100, 199, 1000))
        assertFalse(DownloadRanges.matches("bytes 100-199/2000", 100, 199, 1000))
        assertFalse(DownloadRanges.matches(null, 100, 199, 1000))
        assertFalse(DownloadRanges.matches("nonsense", 100, 199, 1000))
    }
}
