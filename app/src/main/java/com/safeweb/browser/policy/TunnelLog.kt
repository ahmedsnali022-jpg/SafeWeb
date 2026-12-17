package com.safeweb.browser.policy

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The tunnel's own record of what happened, written to a file in the app.
 *
 * Why a file and not logcat: the filter has to be turned on to reproduce the failure, and the
 * phone is then offline, so the evidence has to survive switching it off and be readable on the
 * phone itself. Every line is timestamped, the file is capped, and it is read from the Protection
 * screen or from the same crash-log readout he already uses.
 *
 * This exists for one build's worth of diagnosis. It records decisions and results, never the
 * contents of a request.
 */
object TunnelLog {

    private const val FILE = "tunnel-log.txt"
    private const val LIMIT = 96_000
    private val lock = Any()

    fun line(context: Context, text: String) {
        synchronized(lock) {
            runCatching {
                val file = File(context.filesDir, FILE)
                val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
                val previous = if (file.exists()) file.readText() else ""
                file.writeText((previous + stamp + "  " + text + "\n").takeLast(LIMIT))
            }
        }
    }

    fun read(context: Context): String {
        val file = File(context.filesDir, FILE)
        return runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }

    /** The first bytes of a datagram, so a header can be read from a screenshot. */
    fun head(data: ByteArray, count: Int = 12): String =
        data.take(count).joinToString(" ") { String.format(Locale.US, "%02x", it) }
}
