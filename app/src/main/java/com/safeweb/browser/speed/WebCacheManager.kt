package com.safeweb.browser.speed

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.util.concurrent.Executors

/**
 * The HTTP cache's size, and its ceiling.
 *
 * Chromium already evicts inside its own cache; what it does not do is tell the user how
 * big the whole thing grew, or stop a year of prefetches and pictures from sitting on a
 * small phone. So: the size is shown in Settings with a tap to clear, and once a week at
 * most, if the cache passed [SpeedPolicy.CACHE_CAP_BYTES], it is cleared at startup.
 * Clearing is the WebView's own clearCache — files are never deleted out from under a
 * running WebView, which is how profiles get corrupted.
 */
object WebCacheManager {

    private const val PREFS = "safeweb_speed"
    private const val KEY_LAST_TRIM = "cache_last_trim_ms"

    @Volatile
    private var trimChecked = false

    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "safeweb-cache-size").apply { isDaemon = true }
    }

    /** Approximate bytes: the app cache dirs plus the WebView's own cache folder. */
    fun sizeBytes(context: Context): Long {
        var total = 0L
        total += dirSize(context.cacheDir)
        total += dirSize(context.externalCacheDir)
        val webViewCache = File(context.filesDir.parentFile, "app_webview/Default/HTTP Cache")
        total += dirSize(webViewCache)
        val legacyCache = File(context.filesDir.parentFile, "app_webview/Cache")
        total += dirSize(legacyCache)
        return total
    }

    fun sizeBytesAsync(context: Context, onResult: (Long) -> Unit) {
        val appContext = context.applicationContext
        io.execute {
            val size = runCatching { sizeBytes(appContext) }.getOrDefault(0L)
            android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(size) }
        }
    }

    /** Once per process, off the UI thread: measure, and clear only if over the cap. */
    fun maybeTrim(view: WebView, context: Context) {
        if (trimChecked) return
        trimChecked = true
        val appContext = context.applicationContext
        io.execute {
            val size = runCatching { sizeBytes(appContext) }.getOrDefault(0L)
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (SpeedPolicy.shouldTrimCache(size, prefs.getLong(KEY_LAST_TRIM, 0L), now)) {
                prefs.edit().putLong(KEY_LAST_TRIM, now).apply()
                view.post { runCatching { view.clearCache(true) } }
            }
        }
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return 0L
        for (child in children) {
            total += dirSize(child)
            // A pathological tree should not keep the settings screen waiting.
            if (total > SpeedPolicy.CACHE_CAP_BYTES * 4) return total
        }
        return total
    }
}
