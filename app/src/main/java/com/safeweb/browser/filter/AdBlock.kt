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
    private const val KEY_ENABLED = "engine_enabled"

    /** The most heap the tables may take on this phone before they are turned off. */
    private const val CEILING_MB = 24.0

    @Volatile
    private var matcher: FilterMatcher? = null

    @Volatile
    private var loading = false

    /** How many times the matcher threw. Reported once in the readout, never logged per request. */
    @Volatile
    var failures: Int = 0
        private set

    /**
     * Builds the engine on a background thread, never on the main one.
     *
     * The rule list is 2.6 MB of text and the host table 787 KB, and parsing them into objects is
     * tens of megabytes of work. Doing that at activity start is what made the browser feel slow
     * before any page loaded, and on a phone under memory pressure it is also how a filter turns
     * into "has stopped". Until the engine is ready the answer is "allow": a browser that loads a
     * page unfiltered for a second is better than one that does not load it at all.
     */
    fun load(context: Context) {
        // On by default: the engine is what he asked for. It is built only when the switch is on,
        // and the switch turns itself off if the tables turn out to cost more heap than a phone
        // this size should give them.
        if (!prefs(context).getBoolean(KEY_ENABLED, true)) return
        if (matcher != null || loading) return
        loading = true
        val app = context.applicationContext
        Thread({
            val before = usedHeapMb()
            val built = runCatching {
                val hosts = readTable(app, "policy/adblock-hosts-h64.bin")
                val rules = app.assets.open("policy/adblock-rules.txt").bufferedReader().useLines { lines ->
                    lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
                }
                FilterMatcher(hosts, LongArray(0), rules)
            }.getOrNull()
            if (built != null) {
                matcher = built
                // Measured, not estimated: what the engine costs the heap once it is ready.
                System.gc()
                Thread.sleep(150)
                heapMb = usedHeapMb() - before
                rulesLoaded = built.ruleCount()
                // A ceiling, not a target. On a phone this size, tables that cost more than this
                // are turned off rather than risk the whole browser: the switch goes off and the
                // readout says why, so it is a visible decision instead of a slow phone.
                if (heapMb > CEILING_MB) {
                    matcher = null
                    prefs(app).edit().putBoolean(KEY_ENABLED, false).apply()
                    overCeiling = true
                }
            }
            loading = false
        }, "adblock-load").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    fun ruleCount(): Int = matcher?.ruleCount() ?: 0

    /** Set when the tables were turned off because they cost more heap than the ceiling allows. */
    @Volatile
    var overCeiling: Boolean = false
        private set

    /** What the engine cost the heap when it finished loading, in megabytes. */
    @Volatile
    var heapMb: Double = 0.0
        private set

    @Volatile
    var rulesLoaded: Int = 0
        private set

    private fun usedHeapMb(): Double {
        val runtime = Runtime.getRuntime()
        return (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576.0
    }

    /** One line for the readout: what the engine costs and what it holds. */
    fun heapSummary(): String {
        if (overCeiling) {
            return String.format(
                java.util.Locale.US,
                "Ad engine: turned itself off, its tables took %.1f MB (ceiling %.0f MB)",
                heapMb, CEILING_MB,
            )
        }
        if (matcher == null) return "Ad engine: not loaded"
        return String.format(
            java.util.Locale.US,
            "Ad engine heap: %.1f MB for %d rules", heapMb, rulesLoaded,
        )
    }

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

    /** True when this subresource should be refused. Never throws: a filter must not break a page. */
    fun blocks(url: String, pageHost: String?, type: String): Boolean {
        val engine = matcher ?: return false
        return runCatching { engine.blocks(url, pageHost, type) }.getOrElse {
            failures += 1
            false
        }
    }

    /** The engine is active only when the switch says so and its tables have finished loading. */
    fun isActive(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true) && matcher != null

    fun setActive(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
        if (on) load(context)
    }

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
