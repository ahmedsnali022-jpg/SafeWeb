package com.safeweb.browser.privacy

import android.content.Context
import android.os.Build
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase

/**
 * Wiping a private session's WebView stores, and the limits of doing so.
 *
 * The isolation itself already existed and is not rebuilt here: private tabs run in
 * their own `:incognito` process and, on API 28+, `WebView.setDataDirectorySuffix`
 * gives that process its own cookie/cache/DOM-storage directory, so a private session
 * never reads the normal session's logins and the normal session never reads its.
 * Below API 28 there is no suffix, the stores are shared, and the only honest
 * isolation is the one applied here: cookies are refused unless he turned private
 * cookies on (the existing setting), DOM storage and the HTTP cache are disabled for
 * private tabs (existing), and everything below is wiped on the way out — knowing it
 * also wipes the normal session's cookies on those old versions, which is why the
 * cookie wipe is skipped there when private cookies were never accepted.
 *
 * The wipe runs twice in a session's life: when the last private tab closes (or the
 * private window exits), and again when a private window is next opened, because a
 * process killed from recents or by the system never ran the first one. Opening is
 * the point where leftovers can still be removed before any page reads them.
 *
 * What this cannot erase, stated plainly: a file he downloaded stays downloaded (the
 * download dialog says so before it starts), a bookmark he added stays, and anything
 * a site already received is the site's. Private mode is about this device's stores.
 */
object PrivateSession {

    /**
     * Erases cookies, DOM storage, the HTTP cache, form data, HTTP-auth credentials,
     * SSL decisions and geolocation permissions for this process's WebView profile.
     *
     * Must be called on the UI thread, like every WebView store API. [webViews] are the
     * session's tabs when they still exist: cache and form data are per-profile in
     * practice, but the platform calls that clear them hang off a WebView instance, so
     * a throwaway one is created when the tabs are already gone. [cookiesWereAccepted]
     * is false only on pre-API-28 devices where private cookies were refused and the
     * jar is shared with the normal session — wiping it then would sign him out of
     * normal tabs to erase cookies that were never stored.
     */
    fun wipe(context: Context, webViews: List<WebView>, cookiesWereAccepted: Boolean) {
        runCatching {
            if (cookiesWereAccepted) {
                val cookies = CookieManager.getInstance()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    cookies.removeAllCookies(null)
                } else {
                    @Suppress("DEPRECATION")
                    cookies.removeAllCookie()
                }
                cookies.flush()
            }
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching { GeolocationPermissions.getInstance().clearAll() }
        runCatching {
            val database = WebViewDatabase.getInstance(context)
            database.clearFormData()
            database.clearHttpAuthUsernamePassword()
        }
        val targets = webViews.ifEmpty {
            listOfNotNull(runCatching { WebView(context) }.getOrNull())
        }
        targets.forEach { webView ->
            runCatching { webView.clearCache(true) }
            runCatching { webView.clearFormData() }
            runCatching { webView.clearHistory() }
            runCatching { webView.clearSslPreferences() }
        }
        if (webViews.isEmpty()) {
            targets.forEach { runCatching { it.destroy() } }
        }
    }
}
