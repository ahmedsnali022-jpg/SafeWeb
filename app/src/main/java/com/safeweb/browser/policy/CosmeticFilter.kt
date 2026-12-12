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

    /** Read once, next to the tables. A failure leaves the filter with nothing to inject. */
    fun load(context: Context) {
        val loaded = runCatching {
            context.assets.open("policy/cosmetic-hide.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
        }.getOrNull()
        if (!loaded.isNullOrEmpty()) selectors = loaded
    }

    fun count(): Int = selectors?.size ?: 0

    /** The stylesheet, in chunks, with the last declaration winning where rules overlap. */
    fun css(): String {
        val list = selectors ?: return ""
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
    fun styleScript(): String {
        val sheet = css()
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
        Locale.US, "%d rules, %d bytes of CSS", count(), css().length,
    )
}
