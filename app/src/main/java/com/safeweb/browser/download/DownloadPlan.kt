package com.safeweb.browser.download

/**
 * What to do with a download record before any byte is fetched.
 *
 * This is the decision a resume path lives or dies on, and it is separated from the service so it
 * can be tested without a device: a record interrupted mid-file, a server that changed the file, a
 * server that answers no ranges at all, and a record that has never started are all decided here,
 * and the service only carries the decision out.
 */
object DownloadPlan {

    sealed class Step {
        /** Fetch the whole thing from zero, one stream. No resume is possible on this server. */
        object SingleStream : Step()

        /** Forget the ranges: the file on the server is not the file we started. */
        object Restart : Step()

        /** Fetch these ranges into their own part files, then join in order. */
        class Resume(val ranges: List<LongRange>) : Step()

        /** Everything is already on disk; only the join is left. */
        object Merge : Step()
    }

    fun plan(
        record: DownloadRecord,
        serverTotal: Long,
        serverEtag: String?,
        acceptsRanges: Boolean,
        serverLastModified: String? = null,
    ): Step {
        // No ranges, or no known length to cut ranges from: one stream, no resume.
        if (!acceptsRanges || serverTotal <= 0) return Step.SingleStream
        if (!DownloadRecord.sameFile(record.etag, serverEtag, record.total, serverTotal)) return Step.Restart
        // Last-Modified is the weaker validator, used only when it is all the server offers:
        // a changed timestamp with parts on disk means the file moved under us.
        if (record.parts.isNotEmpty() && record.lastModified != null &&
            serverLastModified != null && record.lastModified != serverLastModified
        ) return Step.Restart
        if (record.parts.isEmpty()) {
            // A fresh record: the caller cuts the ranges, because it knows the segment size.
            return Step.Resume(listOf(0L..(serverTotal - 1).coerceAtLeast(0L)))
        }
        val pending = ArrayList<LongRange>()
        for (part in record.parts) {
            val from = part.start + part.done
            if (from <= part.end) pending.add(from..part.end)
        }
        return if (pending.isEmpty()) Step.Merge else Step.Resume(pending)
    }
}
