package com.safeweb.browser.reader

import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import kotlin.math.min

/**
 * Reader mode's extractor: our own scoring over the page that is already loaded, parsed with
 * the jsoup the app already ships. No new dependency and no network: the HTML comes from the
 * tab's own DOM, so extraction only ever sees a page the policy already let load, and a
 * blocked page (which never loaded its content) has nothing to extract.
 *
 * The output is a sanitized fragment, not the page's markup. Scripts, styles, frames, forms
 * and event handlers cannot survive [clean], links keep only http/https/mailto targets and
 * images keep only http/https sources, resolved against the page and marked lazy. The reader
 * screen additionally runs with JavaScript off, so even a hole here has nothing to run.
 */
object ReaderExtractor {

    data class Article(
        val title: String,
        val byline: String?,
        val siteName: String?,
        val sourceUrl: String,
        /** "rtl" for Arabic/Hebrew articles, "ltr" otherwise. */
        val dir: String,
        val lang: String?,
        /** Sanitized article body, safe to drop into the reader page. */
        val contentHtml: String,
        val textLength: Int
    ) {
        fun toJson(): String = JSONObject()
            .put("title", title)
            .put("byline", byline ?: JSONObject.NULL)
            .put("siteName", siteName ?: JSONObject.NULL)
            .put("sourceUrl", sourceUrl)
            .put("dir", dir)
            .put("lang", lang ?: JSONObject.NULL)
            .put("contentHtml", contentHtml)
            .put("textLength", textLength)
            .toString()

        companion object {
            fun fromJson(json: String): Article {
                val o = JSONObject(json)
                fun opt(key: String): String? =
                    if (o.isNull(key)) null else o.optString(key).ifBlank { null }
                return Article(
                    title = o.optString("title"),
                    byline = opt("byline"),
                    siteName = opt("siteName"),
                    sourceUrl = o.optString("sourceUrl"),
                    dir = if (o.optString("dir") == "rtl") "rtl" else "ltr",
                    lang = opt("lang"),
                    contentHtml = o.optString("contentHtml"),
                    textLength = o.optInt("textLength")
                )
            }
        }
    }

    enum class Theme(val id: String) {
        LIGHT("light"), DARK("dark"), SEPIA("sepia");

        fun next(): Theme = values()[(ordinal + 1) % values().size]

        companion object {
            fun fromId(id: String?): Theme = values().firstOrNull { it.id == id } ?: LIGHT
        }
    }

    /** Font sizes the reader steps through, in px. Index 2 is the default. */
    val FONT_SIZES_PX = listOf(16, 18, 20, 22, 25)
    const val DEFAULT_FONT_INDEX = 2

    private const val MIN_TEXT_LENGTH = 280
    private const val MIN_SINGLE_PARAGRAPH = 500

    private val POSITIVE = Regex(
        "(?i)article|body|content|entry|main|page|post|story|text|blog|hentry"
    )
    private val NEGATIVE = Regex(
        "(?i)nav|menu|sidebar|footer|header|comment|promo|related|share|social|advert|banner|" +
            "cookie|popup|modal|newsletter|subscribe|breadcrumb|pagination|toolbar|widget"
    )

    private val DROP_TAGS = setOf(
        "script", "style", "noscript", "iframe", "frame", "frameset", "form", "input",
        "button", "select", "textarea", "label", "nav", "header", "footer", "aside", "svg",
        "canvas", "video", "audio", "object", "embed", "link", "meta", "title", "head",
        "base", "template", "picture-source"
    )

    private val KEEP_TAGS = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "blockquote", "pre",
        "code", "figure", "figcaption", "img", "a", "strong", "em", "b", "i", "u", "s",
        "sub", "sup", "br", "hr", "table", "thead", "tbody", "tr", "td", "th", "dl", "dt",
        "dd", "q", "cite", "small", "mark", "abbr"
    )

    /**
     * Extracts the article from [html] (the loaded page's DOM), or null when the page does
     * not look like an article: too little prose, or prose that is mostly links.
     */
    fun extract(html: String, sourceUrl: String): Article? {
        if (html.isBlank()) return null
        val doc = Jsoup.parse(html, sourceUrl)
        doc.outputSettings().prettyPrint(false)

        val candidate = pickCandidate(doc) ?: return null
        val cleaned = clean(candidate.clone(), sourceUrl)

        val text = cleaned.text().trim()
        val paragraphs = cleaned.select("p").count { it.text().trim().length >= 40 }
        if (text.length < MIN_TEXT_LENGTH) return null
        if (paragraphs < 2 && text.length < MIN_SINGLE_PARAGRAPH) return null

        val title = pickTitle(doc, cleaned)
        // The heading that became the title should not repeat as the first line of the body.
        cleaned.select("h1").firstOrNull { it.text().trim() == title }?.remove()

        return Article(
            title = title,
            byline = pickByline(doc),
            siteName = meta(doc, "property", "og:site_name"),
            sourceUrl = sourceUrl,
            dir = detectDir(doc, text),
            lang = doc.selectFirst("html")?.attr("lang")?.ifBlank { null },
            contentHtml = cleaned.html(),
            textLength = text.length
        )
    }

    /**
     * Scores every plausible container by the prose inside it. Paragraph text is the signal;
     * link text is the anti-signal, because navigation and index pages are mostly links.
     * A semantic article/main element starts ahead, and a class or id that says "sidebar"
     * or "related" counts against the element whatever it holds.
     */
    private fun pickCandidate(doc: Document): Element? {
        val body = doc.body() ?: return null
        var best: Element? = null
        var bestScore = 0.0

        val containers = body.select("article, main, section, div, td")
        for (el in containers) {
            val paragraphs = el.select("p")
            if (paragraphs.isEmpty()) continue
            var score = 0.0
            for (p in paragraphs) {
                val len = p.text().trim().length
                if (len >= 40) score += 10 + min(len / 40, 30)
                // Commas and sentence punctuation read like prose; menus have neither.
                score += p.text().count { it == ',' || it == '،' || it == '.' } * 0.5
            }
            if (score <= 0) continue

            val textLen = el.text().length.coerceAtLeast(1)
            val linkLen = el.select("a").sumOf { it.text().length }
            val linkDensity = linkLen.toDouble() / textLen
            if (linkDensity > 0.6) continue
            score *= (1.0 - linkDensity)

            when (el.tagName()) {
                "article", "main" -> score *= 1.5
                "td" -> score *= 0.6
            }
            if (el.attr("role") == "main") score *= 1.5
            val label = el.className() + " " + el.id()
            if (POSITIVE.containsMatchIn(label)) score *= 1.25
            if (NEGATIVE.containsMatchIn(label)) score *= 0.3

            // Prefer the tighter container: an ancestor scores the same prose plus the
            // chrome around it, so equal scores should keep the smaller element.
            if (score > bestScore || (score == bestScore && best != null &&
                    el.text().length < best.text().length)
            ) {
                best = el
                bestScore = score
            }
        }
        return best
    }

    /** Rebuilds [root] keeping only reading matter: known tags, safe attributes, no chrome. */
    private fun clean(root: Element, sourceUrl: String): Element {
        // Drop whole subtrees first, including anything that announces itself as chrome.
        root.select(DROP_TAGS.joinToString(",")).remove()
        root.allElements
            .filter { it !== root && NEGATIVE.containsMatchIn(it.className() + " " + it.id()) &&
                it.tagName() !in setOf("p", "li", "blockquote", "figure") }
            .forEach { it.remove() }

        // Unwrap anything not on the keep list, deepest first so children survive.
        for (el in root.allElements.sortedByDescending { it.parents().size }) {
            if (el === root) continue
            if (el.tagName() !in KEEP_TAGS) el.unwrap()
        }

        for (el in root.allElements) {
            val keep = when (el.tagName()) {
                "a" -> listOf("href")
                "img" -> listOf("src", "alt")
                "td", "th" -> listOf("colspan", "rowspan")
                else -> emptyList()
            }
            el.attributes().map { it.key }.filter { it !in keep }
                .forEach { el.removeAttr(it) }

            when (el.tagName()) {
                "a" -> {
                    val href = resolve(sourceUrl, el.attr("href"))
                    if (href == null || !(href.startsWith("http://") ||
                            href.startsWith("https://") || href.startsWith("mailto:"))
                    ) {
                        el.unwrap()
                    } else {
                        el.attr("href", href)
                    }
                }
                "img" -> {
                    val src = resolve(sourceUrl, el.attr("src"))
                    if (src == null || !(src.startsWith("http://") || src.startsWith("https://"))) {
                        el.remove()
                    } else {
                        el.attr("src", src)
                        el.attr("loading", "lazy")
                        el.attr("referrerpolicy", "no-referrer")
                        if (!el.hasAttr("alt")) el.attr("alt", "")
                    }
                }
            }
        }

        // Empty shells left behind by the unwrapping.
        root.select("p, li, blockquote, figure, h1, h2, h3, h4, h5, h6")
            .filter { it.text().isBlank() && it.select("img").isEmpty() }
            .forEach { it.remove() }
        return root
    }

    private fun resolve(base: String, ref: String): String? {
        val trimmed = ref.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        return runCatching { URI(base).resolve(trimmed).toString() }.getOrNull()
    }

    private fun meta(doc: Document, attr: String, value: String): String? =
        doc.selectFirst("meta[$attr=$value]")?.attr("content")?.trim()?.ifBlank { null }

    private fun pickTitle(doc: Document, cleaned: Element): String {
        meta(doc, "property", "og:title")?.let { return it }
        cleaned.selectFirst("h1")?.text()?.trim()?.ifBlank { null }?.let { return it }
        doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }?.let { return it }
        val docTitle = doc.title().trim()
        // "Headline | Site" and "Headline - Site": the headline is the long part.
        val parts = docTitle.split(Regex("\\s*[|\\-–—:]\\s*")).filter { it.isNotBlank() }
        return parts.maxByOrNull { it.length }?.trim() ?: docTitle
    }

    private fun pickByline(doc: Document): String? =
        meta(doc, "name", "author")
            ?: doc.selectFirst("[rel=author]")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst(".byline, .author, [itemprop=author]")?.text()?.trim()
                ?.ifBlank { null }?.take(120)

    /**
     * Direction from the page's own declaration when it has one, else from the letters
     * themselves: an Arabic article on a page that forgot dir=rtl still reads right to left.
     */
    fun detectDir(doc: Document, text: String): String {
        val declared = doc.selectFirst("html")?.attr("dir")?.lowercase()
        if (declared == "rtl" || declared == "ltr") return declared
        return if (rtlLetterRatio(text) > 0.3) "rtl" else "ltr"
    }

    fun rtlLetterRatio(text: String): Double {
        var rtl = 0
        var letters = 0
        for (c in text) {
            if (!c.isLetter()) continue
            letters++
            // Hebrew, Arabic, Arabic Supplement/Extended and presentation forms.
            if (c.code in 0x0590..0x08FF || c.code in 0xFB1D..0xFDFF ||
                c.code in 0xFE70..0xFEFF
            ) rtl++
        }
        return if (letters == 0) 0.0 else rtl.toDouble() / letters
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")

    /**
     * The whole reader page: one self-contained document, so once extracted it reads offline
     * (images still come from the network or cache, lazily, and the text does not wait on
     * them). [fontIndex] indexes [FONT_SIZES_PX].
     */
    fun renderHtml(article: Article, theme: Theme, fontIndex: Int): String {
        val fontPx = FONT_SIZES_PX[fontIndex.coerceIn(0, FONT_SIZES_PX.lastIndex)]
        val (bg, fg, muted, link, rule) = when (theme) {
            Theme.LIGHT -> listOf("#ffffff", "#1a1a1a", "#666666", "#0b57d0", "#e0e0e0")
            Theme.DARK -> listOf("#121212", "#e8e8e8", "#9e9e9e", "#8ab4f8", "#333333")
            Theme.SEPIA -> listOf("#f4ecd8", "#433422", "#7a6a52", "#8a5a12", "#ddd0b4")
        }
        val metaLine = listOfNotNull(article.byline, article.siteName)
            .joinToString(" · ") { escape(it) }
        return """
            <!DOCTYPE html>
            <html dir="${article.dir}"${article.lang?.let { " lang=\"${escape(it)}\"" } ?: ""}>
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>${escape(article.title)}</title>
            <style>
              body { background: $bg; color: $fg; margin: 0; padding: 20px 18px 48px;
                     font-family: Georgia, 'Times New Roman', serif;
                     font-size: ${fontPx}px; line-height: 1.75; }
              article { max-width: 42em; margin: 0 auto; overflow-wrap: break-word; }
              h1 { font-size: 1.55em; line-height: 1.35; margin: 0 0 0.4em; }
              .meta { color: $muted; font-size: 0.82em; margin-bottom: 1.4em;
                      padding-bottom: 1em; border-bottom: 1px solid $rule; }
              p { margin: 0 0 1em; }
              img { max-width: 100%; height: auto; display: block; margin: 1em auto; }
              figure { margin: 1em 0; }
              figcaption { color: $muted; font-size: 0.82em; text-align: center; }
              a { color: $link; text-decoration: none; }
              blockquote { margin: 1em 0; padding: 0.2em 1em; color: $muted;
                           border-inline-start: 3px solid $rule; }
              pre { overflow-x: auto; font-size: 0.85em; line-height: 1.5; }
              table { border-collapse: collapse; max-width: 100%; display: block;
                      overflow-x: auto; }
              td, th { border: 1px solid $rule; padding: 0.35em 0.6em; }
              hr { border: none; border-top: 1px solid $rule; margin: 2em 0; }
            </style>
            </head>
            <body>
            <article>
            <h1>${escape(article.title)}</h1>
            ${if (metaLine.isNotEmpty()) "<div class=\"meta\">$metaLine</div>" else ""}
            ${article.contentHtml}
            </article>
            </body>
            </html>
        """.trimIndent()
    }
}
