package com.safeweb.browser.policy

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last crash, with enough around it to say what was happening.
 *
 * The point is that the next report is a fact rather than a hypothesis. A stack trace alone says
 * where the process died; the breadcrumb says what he was doing, which page, and how much memory
 * the app had at that moment, which is what separates a null pointer from an out-of-memory that
 * the platform reports with the same "has stopped" dialog.
 *
 * It writes one file in app-private storage, overwritten each time and capped. Nothing is uploaded:
 * the readout shows it and he can copy it out himself.
 */
object CrashLog {

    private const val FILE = "last-crash.txt"
    private const val LIMIT = 24_000

    @Volatile
    private var screen: String = "unknown"

    @Volatile
    private var url: String = "none"

    /** What he was doing. Cheap enough to call on every screen change and page load. */
    fun note(screen: String, url: String? = null) {
        this.screen = screen
        if (url != null) this.url = url
    }

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(app, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun write(context: Context, thread: Thread, throwable: Throwable) {
        val trace = StringWriter()
        throwable.printStackTrace(PrintWriter(trace))
        val runtime = Runtime.getRuntime()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val text = buildString {
            append("SafeWeb crash\n")
            append("when: ").append(stamp).append('\n')
            append("thread: ").append(thread.name).append('\n')
            append("screen: ").append(screen).append('\n')
            append("url: ").append(url).append('\n')
            append("memory: max=").append(runtime.maxMemory() / 1_048_576).append("MB ")
            append("total=").append(runtime.totalMemory() / 1_048_576).append("MB ")
            append("free=").append(runtime.freeMemory() / 1_048_576).append("MB\n")
            append("ad engine: ")
                .append(if (com.safeweb.browser.filter.AdBlock.isActive(context)) "on" else "off")
            append(", failures=").append(com.safeweb.browser.filter.AdBlock.failures).append('\n')
            append("cosmetic rules: ").append(CosmeticFilter.count()).append('\n')
            append("\n")
            append(trace.toString())
        }
        File(context.filesDir, FILE).writeText(text.take(LIMIT))
    }

    /**
     * A failure that is not an exception, written where the readout already looks.
     *
     * The tunnel is the case this exists for: it can refuse to start without throwing, and the
     * reason used to live only in a preference, which is lost the moment he reinstalls. A line
     * in this file survives, so the next time it fails the string can be read off the phone
     * instead of guessed at.
     */
    fun record(context: Context, text: String) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val line = "$stamp  $text\n"
            val file = File(context.filesDir, FILE)
            val previous = if (file.exists()) file.readText() else ""
            file.writeText((previous + line).takeLast(LIMIT))
        }
    }

    /** The last crash, or null when there has not been one. */
    fun read(context: Context): String? {
        val file = File(context.filesDir, FILE)
        if (!file.exists()) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}
