package com.safeweb.browser.download

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.util.UUID

/**
 * The download records on disk: one JSON file, written whole after every change.
 *
 * Whole-file writes are deliberate. A record is a few hundred bytes, and a torn write in the
 * middle of a resume is worse than the cost of rewriting: a record that says a segment is
 * further along than the bytes on disk produces a corrupt file that looks complete.
 */
class DownloadStore(context: Context) {

    private val file = File(context.filesDir, "downloads.json")

    companion object {
        /** One lock for every store instance: range threads advance parts concurrently. */
        private val LOCK = Any()

        /**
         * The records as they were last read or written.
         *
         * The transfer threads ask the store for the same record on every chunk, to see whether a
         * pause arrived, and every answer used to parse the whole file. That parse was most of the
         * cost of a fast download. Every write replaces this list under the same lock, so it is
         * never behind the disk, and the disk is still written in the same breath.
         */
        private var cache: List<DownloadRecord>? = null
    }

    fun all(): List<DownloadRecord> = read()

    /**
     * The same records, newest first, for the screen.
     *
     * The file is append-only: [create] puts a new record at the end and [update] rewrites the
     * list in place, so the file's own order is the order they were added. Reversing it is
     * therefore the newest first, with nothing stored to go stale. The queue is not affected:
     * [nextQueued] reads the file in its own order, so downloads still run oldest first.
     */
    fun allNewestFirst(): List<DownloadRecord> = read().asReversed()

    fun find(id: String): DownloadRecord? = read().firstOrNull { it.id == id }

    fun pending(): List<DownloadRecord> =
        read().filter { it.state == DownloadRecord.State.RUNNING || it.state == DownloadRecord.State.QUEUED }

    fun nextQueued(): DownloadRecord? = read().firstOrNull { it.state == DownloadRecord.State.QUEUED }

    /**
     * Adds a record for a download that is about to start.
     *
     * The caller may pass the id it already gave the downloader, so the record exists before the
     * transfer service is even asked to start: if the service cannot start, the screen still
     * shows the download that was asked for instead of nothing at all.
     */
    fun create(url: String, userAgent: String, mime: String, name: String, id: String = UUID.randomUUID().toString()): DownloadRecord? {
        if (url.isBlank()) return null
        val record = DownloadRecord(
            id = id,
            url = url,
            userAgent = userAgent,
            mime = mime,
            name = DownloadNames.decode(name.ifBlank { "download" }),
            state = DownloadRecord.State.RUNNING,
        )
        synchronized(LOCK) { write(read() + record) }
        return record
    }

    fun update(record: DownloadRecord): DownloadRecord = synchronized(LOCK) {
        write(read().map { if (it.id == record.id) record else it })
        record
    }

    fun markQueued(id: String) = setState(id, DownloadRecord.State.QUEUED)
    fun pause(id: String) = setState(id, DownloadRecord.State.PAUSED)
    fun cancel(id: String) = setState(id, DownloadRecord.State.CANCELED)

    /** Drops these records from the list. The files are the caller's business, not the store's. */
    fun remove(ids: Collection<String>) {
        val gone = ids.toSet()
        if (gone.isEmpty()) return
        synchronized(LOCK) { write(read().filterNot { it.id in gone }) }
    }
    fun done(id: String) = setState(id, DownloadRecord.State.DONE)

    /** Records where a finished file was moved to, so the screen opens the moved file. */
    fun saved(id: String, uri: String?): DownloadRecord? = synchronized(LOCK) {
        val current = find(id) ?: return@synchronized null
        update(current.copy(state = DownloadRecord.State.DONE, savedUri = uri, connections = 0))
    }

    /** How many connections the transfer is using, so the screen can say so. */
    fun connections(id: String, count: Int) = synchronized(LOCK) {
        val current = find(id) ?: return@synchronized
        if (current.connections != count) update(current.copy(connections = count))
    }

    fun fail(id: String, message: String) = synchronized(LOCK) {
        val current = find(id) ?: return@synchronized
        // A pause or cancel that landed while the failure was in flight wins.
        if (current.state != DownloadRecord.State.PAUSED &&
            current.state != DownloadRecord.State.CANCELED
        ) update(current.copy(state = DownloadRecord.State.FAILED, error = message, connections = 0))
    }

    /** Cuts the file into ranges and records them, so a resume knows what each one covers. */
    fun segment(id: String, size: Long): DownloadRecord = synchronized(LOCK) {
        val current = find(id) ?: return@synchronized empty()
        if (current.parts.isNotEmpty() || current.total <= 0) return@synchronized current
        val parts = ArrayList<DownloadPart>()
        var start = 0L
        var index = 0
        while (start < current.total) {
            val end = minOf(start + size, current.total) - 1
            parts.add(DownloadPart(index++, start, end, 0))
            start = end + 1
        }
        update(current.copy(parts = parts))
    }

    /** Forgets the ranges and starts over, for a file that changed on the server. */
    fun reset(id: String, total: Long, etag: String?, lastModified: String?): DownloadRecord =
        synchronized(LOCK) {
            val current = find(id) ?: return@synchronized empty()
            update(current.copy(parts = emptyList(), total = total, etag = etag, lastModified = lastModified))
        }

    fun advance(id: String, index: Int, bytes: Long): DownloadRecord? = synchronized(LOCK) {
        val current = find(id) ?: return@synchronized null
        val parts = current.parts.map {
            if (it.index == index) it.copy(done = minOf(it.end - it.start + 1, it.done + bytes)) else it
        }
        update(current.copy(parts = parts))
    }

    private fun empty() = DownloadRecord("", "", "", "", "")

    private fun setState(id: String, state: DownloadRecord.State) = synchronized(LOCK) {
        val current = find(id) ?: return@synchronized
        update(current.copy(state = state))
    }

    private fun read(): List<DownloadRecord> = synchronized(LOCK) {
        cache ?: load().also { cache = it }
    }

    private fun load(): List<DownloadRecord> = runCatching {
        if (!file.exists()) emptyList()
        else {
            val array = JSONArray(file.readText())
            (0 until array.length()).map { DownloadRecord.from(array.getJSONObject(it)) }
        }
    }.getOrDefault(emptyList())

    private fun write(records: List<DownloadRecord>) = synchronized(LOCK) {
        val array = JSONArray()
        records.forEach { array.put(it.toJson()) }
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(array.toString())
        temp.renameTo(file)
        cache = records
    }
}
