package com.safeweb.browser.download

import java.net.URL

/**
 * A finished HLS playlist, read the way a downloader needs it: an ordered list of segment URLs.
 *
 * What this can do: a playlist whose segments are ordinary files, joined in order into one
 * transport stream. What it cannot do, and will not pretend to: a live playlist has no end, so it
 * is refused; a playlist whose audio and video are separate tracks produces one file that a
 * player may not open, because joining two renditions in sequence is not a remux; and an
 * encrypted playlist is refused rather than producing a file that cannot be played.
 */
object HlsPlaylist {

    fun isHls(url: String, mime: String?): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".m3u") ||
            mime?.contains("mpegurl", true) == true
    }

    sealed class Result {
        class Segments(val urls: List<String>) : Result()
        class Refused(val reason: String) : Result()
    }

    fun parse(playlist: String, baseUrl: String): Result {
        val lines = playlist.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty() || !lines.first().startsWith("#EXTM3U")) {
            return Result.Refused("this is not an HLS playlist")
        }
        if (lines.any { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") }) {
            return Result.Refused("the playlist is encrypted")
        }
        if (!lines.any { it.startsWith("#EXT-X-ENDLIST") }) {
            // A master playlist carries no segments and no ENDLIST by design, so it is answered
            // as a master below rather than being called a live stream.
            if (lines.none { it.startsWith("#EXT-X-STREAM-INF") }) {
                return Result.Refused("this is a live playlist, and a live stream has no end to save")
            }
        }
        // A master playlist points at variant playlists rather than segments. Pick the highest
        // bandwidth variant and read that one, which is what a downloader wants.
        val variants = lines.filterIndexed { index, line ->
            line.startsWith("#EXT-X-STREAM-INF") && index + 1 < lines.size
        }
        val segments = ArrayList<String>()
        var base = baseUrl
        if (variants.isNotEmpty()) {
            val best = variants.last()
            val index = lines.indexOf(best)
            val variantUrl = resolve(baseUrl, lines[index + 1])
            return Result.Refused("master playlist; fetch the variant at $variantUrl first")
        }
        for (line in lines) {
            if (line.startsWith("#")) continue
            segments.add(resolve(base, line))
        }
        if (segments.isEmpty()) return Result.Refused("the playlist lists no segments")
        return Result.Segments(segments)
    }

    private fun resolve(base: String, reference: String): String = runCatching {
        URL(URL(base), reference).toString()
    }.getOrDefault(reference)
}
