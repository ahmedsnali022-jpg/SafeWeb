package com.safeweb.browser.download

import java.net.URLDecoder

/**
 * The name a downloaded file is shown and saved under.
 *
 * He saw "PG_M.S.W._Social%20Work_....pdf" in the list: the server handed the name over already
 * percent-encoded, and nothing decoded it, so the file on disk carried the codes too. Decoding
 * happens once, here, when the record is made, so the name in the list, the name on disk and the
 * name in the notification are the same name.
 *
 * The rules are deliberately conservative: a name that decodes into something with a path
 * separator, a control character or nothing left at all would either escape the download folder
 * or make an unopenable file, so those characters are removed rather than trusted.
 */
object DownloadNames {

    private const val FALLBACK = "download"

    /** Decodes the percent-encoding a server or a URL put on a file name, then makes it safe. */
    fun decode(raw: String): String {
        var name = raw.trim()
        // A name can arrive encoded twice: once in the URL and once in the header value.
        repeat(3) {
            val decoded = runCatching { URLDecoder.decode(name, "UTF-8") }.getOrNull() ?: return@repeat
            if (decoded == name) return@repeat
            name = decoded
        }
        return sanitize(name)
    }

    /** Strips what a file name may not contain, keeps everything else the server asked for. */
    fun sanitize(raw: String): String {
        val cleaned = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '/' || ch == '\\' -> cleaned.append('_')
                ch.code < 0x20 || ch.code == 0x7f -> Unit
                ch == '*' || ch == '?' || ch == ':' || ch == '"' || ch == '<' || ch == '>' || ch == '|' ->
                    cleaned.append('_')
                else -> cleaned.append(ch)
            }
        }
        var name = cleaned.toString().trim().trim('.')
        if (name.length > 180) {
            val dot = name.lastIndexOf('.')
            val extension = if (dot > 0 && name.length - dot <= 12) name.substring(dot) else ""
            name = name.substring(0, 180 - extension.length) + extension
        }
        return name.ifBlank { FALLBACK }
    }
}
