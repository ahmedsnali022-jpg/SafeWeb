package com.safeweb.browser.download

import org.json.JSONArray
import org.json.JSONObject

/** One segment of a download: a byte range and how much of it is on disk. */
data class DownloadPart(val index: Int, val start: Long, val end: Long, val done: Long)

/**
 * Everything needed to resume a download after the app is killed or the phone reboots: the URL,
 * the validators that say whether the file is still the same file, the ranges and how far each
 * got. Nothing here is in memory only.
 */
data class DownloadRecord(
    val id: String,
    val url: String,
    val userAgent: String,
    val mime: String,
    val name: String,
    val state: State = State.QUEUED,
    val total: Long = -1L,
    val etag: String? = null,
    val lastModified: String? = null,
    val acceptRanges: Boolean = false,
    val parts: List<DownloadPart> = emptyList(),
    val error: String? = null,
    /** Where a finished file was moved to, when it left the app folder. Opened directly. */
    val savedUri: String? = null,
    /** How many connections the transfer is using right now, for the screen to show. */
    val connections: Int = 0,
    /** Where the finished file landed, in words a person can read. */
    val folder: String = "",
) {
    enum class State { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("userAgent", userAgent); put("mime", mime)
        put("name", name); put("state", state.name); put("total", total)
        put("etag", etag ?: JSONObject.NULL); put("lastModified", lastModified ?: JSONObject.NULL)
        put("acceptRanges", acceptRanges); put("error", error ?: JSONObject.NULL)
        put("savedUri", savedUri ?: JSONObject.NULL); put("connections", connections)
        put("folder", folder)
        put("parts", JSONArray().apply {
            for (p in parts) put(JSONObject().apply {
                put("index", p.index); put("start", p.start); put("end", p.end); put("done", p.done)
            })
        })
    }

    companion object {
        fun from(json: JSONObject): DownloadRecord {
            val parts = ArrayList<DownloadPart>()
            val array = json.optJSONArray("parts") ?: JSONArray()
            for (i in 0 until array.length()) {
                val p = array.getJSONObject(i)
                parts.add(DownloadPart(p.getInt("index"), p.getLong("start"), p.getLong("end"), p.getLong("done")))
            }
            return DownloadRecord(
                id = json.getString("id"),
                url = json.getString("url"),
                userAgent = json.optString("userAgent"),
                mime = json.optString("mime"),
                name = json.getString("name"),
                state = runCatching { State.valueOf(json.getString("state")) }.getOrDefault(State.QUEUED),
                total = json.optLong("total", -1L),
                etag = json.optString("etag").takeIf { it.isNotEmpty() && it != "null" },
                lastModified = json.optString("lastModified").takeIf { it.isNotEmpty() && it != "null" },
                acceptRanges = json.optBoolean("acceptRanges"),
                parts = parts,
                error = json.optString("error").takeIf { it.isNotEmpty() && it != "null" },
                savedUri = json.optString("savedUri").takeIf { it.isNotEmpty() && it != "null" },
                connections = json.optInt("connections", 0),
                folder = json.optString("folder", ""),
            )
        }

        /**
         * Whether the file on the server is still the file we started. An ETag that changed, or a
         * total length that changed, means restart rather than splice.
         */
        fun sameFile(storedEtag: String?, newEtag: String?, storedTotal: Long, newTotal: Long): Boolean {
            if (storedEtag != null && newEtag != null && storedEtag != newEtag) return false
            if (storedTotal > 0 && newTotal > 0 && storedTotal != newTotal) return false
            return true
        }
    }
}
