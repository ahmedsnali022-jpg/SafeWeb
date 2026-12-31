package com.safeweb.browser.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The resume path, tested the way it has to be: with a record that was interrupted mid-file, not
 * with one that has never been touched. A resume that was never interrupted is not evidence.
 */
class DownloadPlanTest {

    private fun record(
        total: Long = 1000,
        etag: String? = "\"v1\"",
        parts: List<DownloadPart> = emptyList(),
    ) = DownloadRecord(
        id = "1", url = "https://example.com/f.bin", userAgent = "ua", mime = "",
        name = "f.bin", state = DownloadRecord.State.RUNNING, total = total,
        etag = etag, acceptRanges = true, parts = parts,
    )

    @Test
    fun aFreshRecordAsksForTheWholeFile() {
        val step = DownloadPlan.plan(record(parts = emptyList()), 1000, "\"v1\"", true)
        assertTrue(step is DownloadPlan.Step.Resume)
        assertEquals(0L..999L, (step as DownloadPlan.Step.Resume).ranges.single())
    }

    @Test
    fun anInterruptedRecordAsksOnlyForWhatIsMissing() {
        val parts = listOf(
            DownloadPart(0, 0, 499, 500),
            DownloadPart(1, 500, 999, 166),
        )
        val step = DownloadPlan.plan(record(parts = parts), 1000, "\"v1\"", true)
        assertTrue(step is DownloadPlan.Step.Resume)
        assertEquals(666L..999L, (step as DownloadPlan.Step.Resume).ranges.single())
    }

    @Test
    fun aRecordWhosePartsAreAllDoneOnlyNeedsTheJoin() {
        val parts = listOf(
            DownloadPart(0, 0, 499, 500),
            DownloadPart(1, 500, 999, 500),
        )
        assertTrue(DownloadPlan.plan(record(parts = parts), 1000, "\"v1\"", true) is DownloadPlan.Step.Merge)
    }

    @Test
    fun aChangedFileRestartsInsteadOfSplicing() {
        val parts = listOf(DownloadPart(0, 0, 499, 500), DownloadPart(1, 500, 999, 0))
        assertTrue(DownloadPlan.plan(record(parts = parts), 1000, "\"v2\"", true) is DownloadPlan.Step.Restart)
    }

    @Test
    fun aServerWithoutRangesGetsOneStreamAndNoResume() {
        assertTrue(DownloadPlan.plan(record(parts = emptyList()), 1000, null, false) is DownloadPlan.Step.SingleStream)
    }

    @Test
    fun unknownLengthGetsOneStreamEvenWithRanges() {
        assertTrue(DownloadPlan.plan(record(parts = emptyList()), -1, null, true) is DownloadPlan.Step.SingleStream)
    }

    @Test
    fun aChangedLastModifiedRestartsWhenPartsExist() {
        val parts = listOf(DownloadPart(0, 0, 999, 400))
        val withStamp = record(parts = parts).copy(lastModified = "Mon, 01 Dec 2026 00:00:00 GMT")
        assertTrue(
            DownloadPlan.plan(withStamp, 1000, "\"v1\"", true, "Tue, 02 Dec 2026 00:00:00 GMT")
                is DownloadPlan.Step.Restart
        )
        assertTrue(
            DownloadPlan.plan(withStamp, 1000, "\"v1\"", true, "Mon, 01 Dec 2026 00:00:00 GMT")
                is DownloadPlan.Step.Resume
        )
    }

    @Test
    fun aChangedLengthRestartsEvenWithoutAValidator() {
        val parts = listOf(DownloadPart(0, 0, 999, 400))
        assertTrue(DownloadPlan.plan(record(parts = parts), 2000, null, true) is DownloadPlan.Step.Restart)
    }
}
