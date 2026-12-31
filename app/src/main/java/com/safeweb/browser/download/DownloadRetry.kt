package com.safeweb.browser.download

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** An HTTP answer the downloader cannot use as file bytes. */
class DownloadHttpException(val status: Int, message: String) : IOException(message)

/**
 * The policy refused this request: the host is closed, or the transfer was redirected to one
 * that is. That is a decision, not a network fault, and it must never be reported as an expired
 * link or retried for minutes.
 */
class DownloadBlockedException(message: String) : IOException(message)

/**
 * When a failed transfer is worth trying again on its own.
 *
 * A cut connection, a timeout, a 429/503 "slow down" and a 5xx are transient: the partial parts
 * stay on disk and the next attempt asks only for the missing ranges. A 401/403/404/410 is not:
 * the signed link has expired or the file is gone, and retrying it for minutes only hides that.
 * Storage failures are not transient either; no retry creates space.
 */
object DownloadRetry {

    /** Attempts in one run, counting the first. After that the record waits for a manual resume. */
    const val MAX_ATTEMPTS = 8

    /** 2s, 4s, 8s … capped at a minute, so a returning network is picked up quickly but not hammered. */
    fun delayMillis(failedAttempt: Int): Long {
        val shift = (failedAttempt - 1).coerceIn(0, 5)
        return minOf(60_000L, 2_000L shl shift)
    }

    fun isTransientStatus(status: Int): Boolean =
        status == 408 || status == 425 || status == 429 || status in 500..599

    fun isTransient(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            val message = current.message.orEmpty().lowercase()
            if ("no space" in message || "permission denied" in message ||
                "read-only" in message || "quota" in message
            ) return false
            when (current) {
                is DownloadBlockedException -> return false
                is DownloadHttpException -> return isTransientStatus(current.status)
                is UnknownHostException, is ConnectException, is NoRouteToHostException,
                is SocketTimeoutException, is SocketException, is EOFException,
                is SSLException -> return true
                is IOException -> return true
            }
            current = current.cause
        }
        return false
    }

    /** A clear sentence for the download list, instead of a raw exception string. */
    fun describe(error: Throwable): String {
        var current: Throwable? = error
        while (current != null) {
            if (current is DownloadBlockedException) {
                return "This download is blocked: the file is on a site SafeWeb does not open."
            }
            if (current is DownloadHttpException) {
                return when (current.status) {
                    401, 403, 410 -> "The download link has expired. Open the page and start it again."
                    404 -> "The file is no longer on the server."
                    429, 503 -> "The server asked us to slow down. Resume to try again."
                    else -> "The server answered ${current.status}. Resume to try again."
                }
            }
            val message = current.message.orEmpty().lowercase()
            if ("no space" in message) return "Not enough storage space for this download."
            current = current.cause
        }
        return error.message?.takeIf { it.isNotBlank() }
            ?: "The connection was interrupted. Resume to continue."
    }
}

/** Content-Range parsing, kept pure so the resume validation can be unit-tested. */
object DownloadRanges {

    data class ContentRange(val start: Long, val end: Long, val total: Long)

    /** Parses `bytes 100-199/1000` (total may be `*`, reported as -1). Null when malformed. */
    fun parse(header: String?): ContentRange? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
            .matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = if (match.groupValues[3] == "*") -1L
        else match.groupValues[3].toLongOrNull() ?: return null
        if (end < start) return null
        return ContentRange(start, end, total)
    }

    /**
     * Whether a 206 answer is really the range that was asked for. A server that ignores the
     * offset and streams from zero must be caught here, before its bytes land in a part file.
     */
    fun matches(header: String?, askedStart: Long, askedEnd: Long, knownTotal: Long): Boolean {
        val range = parse(header) ?: return false
        if (range.start != askedStart) return false
        if (range.end > askedEnd) return false
        if (knownTotal > 0 && range.total > 0 && range.total != knownTotal) return false
        return true
    }
}
