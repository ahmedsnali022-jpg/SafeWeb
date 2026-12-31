package com.safeweb.browser.reader

import android.app.Activity
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.extensions.snackbar
import com.cookiegames.smartcookie.utils.isSpecialUrl
import com.cookiegames.smartcookie.view.SmartCookieView
import com.safeweb.browser.policy.BlockedUrls
import org.json.JSONTokener
import java.io.File

/**
 * Opens reader mode on the tab's current page.
 *
 * Extraction reads the DOM of the page that is already loaded in the tab, and nothing
 * else: no fetch, no second request, no way around the gate. A blocked page never loaded
 * its content, so there is nothing here for it to give up, and the explicit blocked check
 * below keeps even the refusal card out of the reader. The app's own pages (start page,
 * bookmarks, history) are not articles either.
 */
object ReaderLauncher {

    /** Pages bigger than this are truncated before extraction rather than janking the tab. */
    private const val MAX_HTML_CHARS = 2_000_000

    fun open(activity: Activity, tab: SmartCookieView?) {
        val view = tab?.webView
        val url = tab?.url.orEmpty()
        if (tab == null || view == null || url.isSpecialUrl() ||
            !(url.startsWith("http://") || url.startsWith("https://")) ||
            BlockedUrls.isBlocked(activity, url)
        ) {
            activity.snackbar(R.string.safeweb_reader_unavailable)
            return
        }

        view.evaluateJavascript(
            "(function(){return document.documentElement ? " +
                "document.documentElement.outerHTML : '';})();"
        ) { raw ->
            val html = runCatching {
                JSONTokener(raw ?: "null").nextValue() as? String
            }.getOrNull()
            if (html.isNullOrBlank()) {
                activity.snackbar(R.string.safeweb_reader_unavailable)
                return@evaluateJavascript
            }
            // Parsing and scoring a whole page is real work; it does not belong on the
            // thread that is also drawing the browser.
            Thread {
                val article = runCatching {
                    ReaderExtractor.extract(html.take(MAX_HTML_CHARS), url)
                }.getOrNull()
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (article == null) {
                        activity.snackbar(R.string.safeweb_reader_no_article)
                        return@runOnUiThread
                    }
                    // Through a cache file, not the intent: an article can be far bigger
                    // than the binder transaction an intent extra rides in. Incognito
                    // articles are written the same way and overwritten by the next one;
                    // they are never added to history.
                    val file = File(activity.cacheDir, "reader-article.json")
                    val written = runCatching { file.writeText(article.toJson()) }.isSuccess
                    if (!written) {
                        activity.snackbar(R.string.safeweb_reader_unavailable)
                        return@runOnUiThread
                    }
                    activity.startActivity(
                        ReaderActivity.intent(activity, file, tab.isIncognito)
                    )
                }
            }.start()
        }
    }
}
