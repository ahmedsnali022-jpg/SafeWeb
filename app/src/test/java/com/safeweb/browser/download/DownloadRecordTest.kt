package com.safeweb.browser.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule that keeps a resumed download from being spliced out of two versions of a file.
 * These are the cases that produce a corrupt result if they are wrong.
 */
class DownloadRecordTest {

    @Test
    fun theSameFileResumes() {
        assertTrue(DownloadRecord.sameFile("\"abc\"", "\"abc\"", 1000, 1000))
    }

    @Test
    fun aChangedEtagRestarts() {
        assertFalse(DownloadRecord.sameFile("\"abc\"", "\"def\"", 1000, 1000))
    }

    @Test
    fun aChangedLengthRestartsEvenWithNoEtag() {
        assertFalse(DownloadRecord.sameFile(null, null, 1000, 2000))
    }

    @Test
    fun aServerThatDropsTheEtagDoesNotForceARestart() {
        assertTrue(DownloadRecord.sameFile("\"abc\"", null, 1000, 1000))
    }

    @Test
    fun anUnknownLengthDoesNotForceARestart() {
        assertTrue(DownloadRecord.sameFile("\"abc\"", "\"abc\"", -1, 1000))
    }

    @Test
    fun aRecordSurvivesTheRoundTripToDisk() {
        val record = DownloadRecord(
            id = "1", url = "https://example.com/f.zip", userAgent = "ua", mime = "application/zip",
            name = "f.zip", state = DownloadRecord.State.PAUSED, total = 1000,
            etag = "\"abc\"", lastModified = "date", acceptRanges = true,
            parts = listOf(DownloadPart(0, 0, 499, 120), DownloadPart(1, 500, 999, 0)),
        )
        assertEquals(record, DownloadRecord.from(record.toJson()))
    }
}
