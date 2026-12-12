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

    fun all(): List<DownloadRecord> = read()

    fun find(id: String): DownloadRecord? = read().firstOrNull { it.id == id }

    fun pending(): List<DownloadRecord> =
        read().filter { it.state == DownloadRecord.State.RUNNING || it.state == DownloadRecord.State.QUEUED }

    fun nextQueued(): DownloadRecord? = read().firstOrNull { it.state == DownloadRecord.State.QUEUED }

    fun create(url: String, userAgent: String, mime: String, name: String): DownloadRecord? {
        if (url.isBlank()) return null
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            url = url,
            userAgent = userAgent,
            mime = mime,
            name = name.ifBlank { "download" },
            state = DownloadRecord.State.RUNNING,
        )
        write(read() + record)
        return record
    }

    fun update(record: DownloadRecord): DownloadRecord {
        write(read().map { if (it.id == record.id) record else it })
        return record
    }

    fun markQueued(id: String) = setState(id, DownloadRecord.State.QUEUED)
    fun pause(id: String) = setState(id, DownloadRecord.State.PAUSED)
    fun cancel(id: String) = setState(id, DownloadRecord.State.CANCELED)
    fun done(id: String) = setState(id, DownloadRecord.State.DONE)

    fun fail(id: String, message: String) {
        val current = find(id) ?: return
        update(current.copy(state = DownloadRecord.State.FAILED, error = message))
    }

    /** Cuts the file into ranges and records them, so a resume knows what each one covers. */
    fun segment(id: String, size: Long): DownloadRecord {
        val current = find(id) ?: return empty()
        if (current.parts.isNotEmpty() || current.total <= 0) return current
        val parts = ArrayList<DownloadPart>()
        var start = 0L
        var index = 0
        while (start < current.total) {
            val end = minOf(start + size, current.total) - 1
            parts.add(DownloadPart(index++, start, end, 0))
            start = end + 1
        }
        return update(current.copy(parts = parts))
    }

    /** Forgets the ranges and starts over, for a file that changed on the server. */
    fun reset(id: String, total: Long, etag: String?, lastModified: String?): DownloadRecord {
        val current = find(id) ?: return empty()
        return update(current.copy(parts = emptyList(), total = total, etag = etag, lastModified = lastModified))
    }

    fun advance(id: String, index: Int, bytes: Long): DownloadRecord? {
        val current = find(id) ?: return null
        val parts = current.parts.map {
            if (it.index == index) it.copy(done = minOf(it.end - it.start + 1, it.done + bytes)) else it
        }
        return update(current.copy(parts = parts))
    }

    private fun empty() = DownloadRecord("", "", "", "", "")

    private fun setState(id: String, state: DownloadRecord.State) {
        val current = find(id) ?: return
        update(current.copy(state = state))
    }

    private fun read(): List<DownloadRecord> = runCatching {
        if (!file.exists()) emptyList()
        else {
            val array = JSONArray(file.readText())
            (0 until array.length()).map { DownloadRecord.from(array.getJSONObject(it)) }
        }
    }.getOrDefault(emptyList())

    private fun write(records: List<DownloadRecord>) {
        val array = JSONArray()
        records.forEach { array.put(it.toJson()) }
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(array.toString())
        temp.renameTo(file)
    }
}
