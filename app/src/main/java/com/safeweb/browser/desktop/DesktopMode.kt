package com.safeweb.browser.desktop

import android.content.Context
import android.net.Uri
import android.webkit.WebSettings
import java.util.Locale

/**
 * Desktop mode, decided one site at a time.
 *
 * Turning it on swaps the tab's user agent for a desktop one and reloads the page in place;
 * the choice is written down against that site, so the site keeps opening as a desktop page
 * until he turns it off again, and every other site is untouched.
 *
 * The desktop user agent is built from the WebView's own Chrome version instead of a frozen
 * string. A site that reads the version is then told the truth about the engine in front of it,
 * and a phone that updates its WebView does not spend the next two years claiming to be an old
 * browser, which is what a hard-coded version ends up doing.
 */
object DesktopMode {

    private const val PREFS = "desktop_sites"
    private const val KEY_ON = "on"
    private const val KEY_OFF = "off"

    /** Used only when the WebView's own user agent carries no Chrome version to copy. */
    private const val FALLBACK_CHROME = "120.0.0.0"

    /**
     * The site a host belongs to: lowercased, no trailing dot, no leading `www.`.
     *
     * Only `www.` is folded, deliberately. Stripping the rest of the subdomain would need a
     * public-suffix list, and guessing at it is how `something.co.za` becomes one site with
     * every other `.co.za` on the web.
     */
    fun siteKey(host: String?): String? {
        val h = host?.lowercase(Locale.US)?.trim()?.trimEnd('.') ?: return null
        if (h.isEmpty()) return null
        val key = if (h.length > 4 && h.startsWith("www.")) h.substring(4) else h
        return key.ifEmpty { null }
    }

    /** The same answer, from a URL rather than a host. */
    fun siteKeyOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return null
        return siteKey(host)
    }

    /**
     * True when this site opens as a desktop page. [defaultOn] is the setting for pages that
     * have no choice of their own; a site he switched on or off keeps his answer.
     */
    fun isOn(context: Context, key: String?, defaultOn: Boolean): Boolean {
        if (key == null) return false
        val prefs = prefs(context)
        return when {
            prefs.getStringSet(KEY_ON, emptySet())?.contains(key) == true -> true
            prefs.getStringSet(KEY_OFF, emptySet())?.contains(key) == true -> false
            else -> defaultOn
        }
    }

    /** Writes the site's answer down, in whichever of the two lists it belongs to. */
    fun set(context: Context, key: String?, on: Boolean) {
        if (key == null) return
        val prefs = prefs(context)
        // getStringSet hands back the stored set itself; mutating it is undefined, so copy.
        val onSet = HashSet(prefs.getStringSet(KEY_ON, emptySet()) ?: emptySet())
        val offSet = HashSet(prefs.getStringSet(KEY_OFF, emptySet()) ?: emptySet())
        if (on) {
            onSet.add(key)
            offSet.remove(key)
        } else {
            offSet.add(key)
            onSet.remove(key)
        }
        prefs.edit().putStringSet(KEY_ON, onSet).putStringSet(KEY_OFF, offSet).apply()
    }

    /** Drops the site's own answer, so it follows the default again. */
    fun forget(context: Context, key: String?) {
        if (key == null) return
        val prefs = prefs(context)
        val onSet = HashSet(prefs.getStringSet(KEY_ON, emptySet()) ?: emptySet())
        val offSet = HashSet(prefs.getStringSet(KEY_OFF, emptySet()) ?: emptySet())
        onSet.remove(key)
        offSet.remove(key)
        prefs.edit().putStringSet(KEY_ON, onSet).putStringSet(KEY_OFF, offSet).apply()
    }

    /** A desktop user agent that names the same engine as the WebView behind it. */
    fun desktopUserAgent(context: Context): String {
        val version = chromeVersion(runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull())
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$version Safari/537.36"
    }

    /** The `Chrome/x.y.z.w` token of a user agent, or the fallback when there is none. */
    fun chromeVersion(userAgent: String?): String {
        val found = Regex("Chrome/([0-9][0-9.]*)").find(userAgent ?: "")
        val version = found?.groupValues?.get(1)?.trimEnd('.')
        return if (version.isNullOrEmpty()) FALLBACK_CHROME else version
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
