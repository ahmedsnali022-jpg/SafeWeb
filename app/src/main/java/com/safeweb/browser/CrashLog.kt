package com.safeweb.browser

import android.content.Context
import android.os.Build
import android.util.Log
import com.cookiegames.smartcookie.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The crash log, kept in release builds on purpose.
 *
 * A crash he can send is the only way to see what happened on his phone, so this is not
 * behind BuildConfig.DEBUG. The file lives in app-private storage: no permission, no dialog,
 * nothing he has to accept, and it is capped in both size and number of entries so it can
 * never grow without bound.
 *
 * Everything here is wrapped: a failure while recording a crash must never become a second
 * crash, which is why nothing throws out of [record].
 */
object CrashLog {

    private const val TAG = "CrashLog"
    private const val FILE = "crashes.txt"
    private const val MAX_BYTES = 128 * 1024
    private const val MAX_ENTRIES = 20

    /** Writes one entry. Called from the uncaught handler, so it stays short and safe. */
    fun record(context: Context, throwable: Throwable) {
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val writer = StringWriter()
            throwable.printStackTrace(PrintWriter(writer))
            val entry = buildString {
                append(stamp)
                append("  SafeWeb ").append(BuildConfig.BUILD_LABEL)
                append("  Android ").append(Build.VERSION.RELEASE)
                append(" (").append(Build.VERSION.SDK_INT).append(")")
                append("  ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                append('\n')
                append(writer.toString())
            }
            val file = File(context.filesDir, FILE)
            val previous = if (file.exists()) file.readText() else ""
            val merged = (entry + "\n\n" + previous).take(MAX_BYTES)
            val blocks = merged.split("\n\n").filter { it.isNotBlank() }
            file.writeText(blocks.take(MAX_ENTRIES).joinToString("\n\n") + "\n")
        } catch (t: Throwable) {
            Log.e(TAG, "cannot write the crash", t)
        }
    }

    /** Everything recorded so far, newest first, or an empty string. */
    fun text(context: Context): String = try {
        val file = File(context.filesDir, FILE)
        if (file.exists()) file.readText().trim() else ""
    } catch (t: Throwable) {
        Log.e(TAG, "cannot read the crash log", t)
        ""
    }
}
