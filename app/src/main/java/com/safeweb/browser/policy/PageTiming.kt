package com.safeweb.browser.policy

import android.content.Context

/**
 * The last page's own timings, as the engine reported them.
 *
 * This is not a lab measurement and it is not presented as one. It is what the page's
 * Performance API says happened on his phone, on his network, which is the honest number for
 * the thing he asked about: how long the page took to show him something. The filter state is
 * recorded with it, so two loads of the same page, one with the switch off and one with it on,
 * are comparable without any other setup.
 */
object PageTiming {

    private const val PREFS = "page_timing"
    private const val HOST = "host"
    private const val FCP = "fcp"
    private const val DCL = "dcl"
    private const val LOAD = "load"
    private const val FILTER = "filter"
    private const val STAMP = "stamp"

    /** Reads first contentful paint, DOMContentLoaded and load, in milliseconds. */
    fun script(): String = """
        (function(){
          try {
            var paint = performance.getEntriesByType('paint') || [];
            var fcp = 0;
            for (var i = 0; i < paint.length; i++) {
              if (paint[i].name === 'first-contentful-paint') fcp = paint[i].startTime;
            }
            var nav = (performance.getEntriesByType('navigation') || [])[0] || {};
            var dcl = nav.domContentLoadedEventEnd || 0;
            var load = nav.loadEventEnd || 0;
            return [Math.round(fcp), Math.round(dcl), Math.round(load)].join('|');
          } catch (e) { return '0|0|0'; }
        })();
    """.trimIndent()

    fun record(context: Context, host: String, reading: String, filterOn: Boolean) {
        val parts = reading.trim('"').split('|')
        if (parts.size != 3) return
        val fcp = parts[0].toLongOrNull() ?: return
        if (fcp <= 0L) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(HOST, host)
            .putLong(FCP, fcp)
            .putLong(DCL, parts[1].toLongOrNull() ?: 0L)
            .putLong(LOAD, parts[2].toLongOrNull() ?: 0L)
            .putBoolean(FILTER, filterOn)
            .putLong(STAMP, System.currentTimeMillis())
            .apply()
    }

    /** The host of the last measured page, which is the one to warm next time the app opens. */
    fun lastHost(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(HOST, null)

    /** A short block of lines for the hidden readout, or null when nothing was measured yet. */
    fun last(context: Context): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = p.getString(HOST, null) ?: return null
        val fcp = p.getLong(FCP, 0L)
        if (fcp <= 0L) return null
        val filter = if (p.getBoolean(FILTER, false)) "on" else "off"
        return buildString {
            append("Page: ").append(host).append('\n')
            append("First contentful paint: ").append(fcp).append(" ms\n")
            append("DOMContentLoaded: ").append(p.getLong(DCL, 0L)).append(" ms\n")
            append("Load: ").append(p.getLong(LOAD, 0L)).append(" ms\n")
            append("Ad filter on that load: ").append(filter).append('\n')
            append("Reported by the page's own Performance API, on this phone.")
        }
    }
}
