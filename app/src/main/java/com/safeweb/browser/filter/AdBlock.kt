package com.safeweb.browser.filter

import android.content.Context
import android.content.SharedPreferences
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * The network ad filter as the browser uses it: the shipped tables, the shipped rules, and the
 * per-site switch.
 *
 * The order against our own policy is fixed and it matters: the policy runs first, in the gate,
 * and this runs only if the policy let the request through. An ad filter can make a page
 * stricter, never looser, and it must not change what the gate decided. It also never answers a
 * main-frame navigation, because the block page is the gate's answer and an empty response here
 * would hide it.
 */
object AdBlock {

    private const val PREFS = "adblock_sites"
    private const val KEY_ALLOW = "allow_on"

    @Volatile
    private var matcher: FilterMatcher? = null

    /** Read once, next to the tables. A failure leaves the filter off rather than half on. */
    fun load(context: Context) {
        val loaded = runCatching {
            val hosts = readTable(context, "policy/adblock-hosts-h64.bin")
            val rules = context.assets.open("policy/adblock-rules.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
            FilterMatcher(hosts, LongArray(0), rules)
        }.getOrNull()
        if (loaded != null) matcher = loaded
    }

    fun ruleCount(): Int = matcher?.ruleCount() ?: 0

    fun isLoaded(): Boolean = matcher != null

    /** The site-level switch: the engine is on unless this host was turned off by hand. */
    fun allowedOn(context: Context, pageHost: String?): Boolean {
        val host = pageHost?.lowercase(Locale.US) ?: return false
        return prefs(context).getStringSet(KEY_ALLOW, emptySet())
            ?.any { host == it || host.endsWith(".$it") } == true
    }

    fun setAllowedOn(context: Context, pageHost: String, allowed: Boolean) {
        val host = pageHost.lowercase(Locale.US).trimEnd('.')
        if (host.isEmpty()) return
        val current = prefs(context).getStringSet(KEY_ALLOW, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (allowed) current.add(host) else current.remove(host)
        prefs(context).edit().putStringSet(KEY_ALLOW, current).apply()
    }

    /** True when this subresource should be refused. */
    fun blocks(url: String, pageHost: String?, type: String): Boolean =
        matcher?.blocks(url, pageHost, type) ?: false

    /** The resource kind, from the request's own headers and URL. Coarse on purpose. */
    fun typeOf(url: String, accept: String?, isMainFrame: Boolean): String {
        if (isMainFrame) return "document"
        val path = url.substringBefore('?').lowercase(Locale.US)
        val a = accept?.lowercase(Locale.US) ?: ""
        return when {
            path.endsWith(".js") || a.contains("javascript") -> "script"
            path.endsWith(".css") -> "stylesheet"
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".m3u8") || a.startsWith("video/") -> "media"
            path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf") || a.contains("font") -> "font"
            a.startsWith("image/") || path.endsWith(".png") || path.endsWith(".jpg") ||
                path.endsWith(".jpeg") || path.endsWith(".gif") || path.endsWith(".webp") ||
                path.endsWith(".svg") -> "image"
            else -> "other"
        }
    }

    private fun readTable(context: Context, asset: String): LongArray = runCatching {
        context.assets.open(asset).use { stream ->
            val bytes = DataInputStream(stream).readBytes()
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            LongArray(bytes.size / 8) { buffer.getLong(it * 8) }
        }
    }.getOrDefault(LongArray(0))

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
