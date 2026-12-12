package com.safeweb.browser.policy

import android.content.Context
import java.util.Locale

/**
 * Hides the ad containers that load from the page's own domain, which a host table cannot reach.
 *
 * The design is the cheap one: the rules are CSS selectors, the matching is done by the CSS
 * engine, and the browser's own work is a single stylesheet string built once per process. No
 * DOM walking in JavaScript, which is the expensive way and the one that shows up as jank on a
 * long article.
 *
 * Hiding, never removing: a rule sets display:none, so the element keeps its place in the
 * document and the layout a site measured itself against does not collapse. The cost of that
 * choice is the opposite failure: if a rule hides a container that holds the article, the
 * article is invisible while the page still reserves its space. That is why the switch exists
 * and why the shipped list is the generic half of EasyList rather than every rule with a domain
 * in front of it.
 *
 * Selectors are injected in chunks. One invalid selector invalidates the whole rule it sits in,
 * so a chunk of a hundred limits the damage of a bad line to those hundred rather than to the
 * entire stylesheet.
 */
object CosmeticFilter {

    private const val CHUNK = 100
    private const val STYLE_ID = "sw-cosmetic"

    @Volatile
    private var selectors: List<String>? = null

    /** Rules that apply to any page, as attribute-substring selectors. */
    @Volatile
    private var generic: List<String>? = null

    /** Rules for one site, keyed by the host suffix they were written for. */
    @Volatile
    private var scoped: List<Pair<String, String>>? = null

    /**
     * Read once, next to the tables. Two kinds of line: a bare selector applies everywhere, and
     * "site##selector" applies only to that site and the hosts under it. The second kind exists
     * because a site that draws its own ad slot picks its own class names, and a generic rule
     * derived from a public list will not know them.
     */
    fun load(context: Context) {
        // Two assets: the list we keep by hand and the one compiled from the filter lists at
        // build time. Both use the same two forms, so the filter does not care which a rule came
        // from.
        // On a background thread: the compiled list is half a megabyte of text and parsing it at
        // activity start is time he spends looking at a blank screen.
        if (loading || selectors != null || scoped != null) return
        loading = true
        val app = context.applicationContext
        Thread({
            try {
                parse(app)
            } finally {
                loading = false
            }
        }, "cosmetic-load").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    @Volatile
    private var loading = false

    private fun parse(context: Context) {
        val lines = runCatching {
            val all = ArrayList<String>()
            for (asset in listOf("policy/cosmetic-hide.txt", "policy/adblock-cosmetic.txt")) {
                runCatching {
                    context.assets.open(asset).bufferedReader().useLines { all.addAll(it.toList()) }
                }
            }
            all
        }.getOrNull() ?: return
        val g = ArrayList<String>()
        val s = ArrayList<Pair<String, String>>()
        for (line in lines) {
            val rule = line.trim()
            if (rule.isEmpty() || rule.startsWith("!")) continue
            val cut = rule.indexOf("##")
            if (cut > 0) {
                val site = rule.substring(0, cut).trim().lowercase(Locale.US)
                val selector = rule.substring(cut + 2).trim()
                if (site.isNotEmpty() && selector.isNotEmpty()) s.add(site to selector)
            } else {
                g.add(rule)
            }
        }
        if (g.isNotEmpty()) generic = g
        scoped = s
    }

    fun count(): Int = (generic?.size ?: 0) + (scoped?.size ?: 0)

    /** The rules that apply to this host: the generic ones plus the ones written for it. */
    private fun rulesFor(host: String?): List<String> {
        val out = ArrayList<String>(generic ?: emptyList())
        val h = host?.lowercase(Locale.US)?.trimEnd('.')
        if (!h.isNullOrEmpty()) {
            for ((site, selector) in scoped ?: emptyList()) {
                if (h == site || h.endsWith("." + site)) out.add(selector)
            }
        }
        return out
    }

    /** The stylesheet, in chunks, with the last declaration winning where rules overlap. */
    fun css(host: String? = null): String {
        val list = rulesFor(host)
        if (list.isEmpty()) return ""
        val out = StringBuilder(list.size * 24)
        var i = 0
        while (i < list.size) {
            val end = minOf(i + CHUNK, list.size)
            out.append(list.subList(i, end).joinToString(","))
            out.append("{display:none!important}\n")
            i = end
        }
        return out.toString()
    }

    /**
     * The JavaScript that puts the stylesheet in the document once. Called at the start of a
     * load and again when the page settles, because a page that builds itself in pieces has no
     * head to append to at the first call.
     */
    fun styleScript(host: String? = null): String {
        val key = host ?: ""
        cachedHost?.let { if (it == key) return cachedScript ?: "" }
        val built = buildScript(host)
        cachedHost = key
        cachedScript = built
        return built
    }

    @Volatile
    private var cachedHost: String? = null

    @Volatile
    private var cachedScript: String? = null

    private fun buildScript(host: String?): String {
        val sheet = css(host)
        if (sheet.isEmpty()) return ""
        val escaped = sheet
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " ")
            .replace("\r", "")
        return "(function(){if(document.getElementById('$STYLE_ID'))return;" +
            "var s=document.createElement('style');s.id='$STYLE_ID';" +
            "s.textContent='$escaped';" +
            "(document.head||document.documentElement).appendChild(s);})();"
    }

    /** One line for the report and for Protection: how many rules, how many bytes of CSS. */
    fun summary(): String = String.format(
        Locale.US, "%d rules, %d bytes of CSS", count(), css(null).length,
    )
}
