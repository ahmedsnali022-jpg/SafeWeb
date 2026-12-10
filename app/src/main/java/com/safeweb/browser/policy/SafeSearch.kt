package com.safeweb.browser.policy

/**
 * SafeSearch, forced on.
 *
 * Two halves:
 *  1. [enforce] puts the strict parameter on a search URL, and is applied to every query
 *     the app builds plus every search navigation that arrives from a link.
 *  2. [disablingValue] spots a link that carries the "off" value, so the gate can put
 *     the strict value back instead of letting the page honour it.
 *
 * Values, and how sure each one is:
 *   VERIFIED   Google `safe=active` (not "strict": Google ignores that value),
 *              Bing `adlt=strict`, DuckDuckGo `kp=1`.
 *   UNVERIFIED Yahoo `vm=r`, Yandex `family=1`, Startpage `safesearch=strict`,
 *              Searx `safesearch=2`. Plausible, not confirmed against the providers'
 *              own documentation; if one is wrong the engine ignores the parameter and
 *              SafeSearch falls back to that engine's default.
 *   NO URL PARAMETER Ecosia, Ekoru, Ask, Baidu, Naver: cannot be forced this way.
 *              Listed in [NO_URL_PARAMETER] so the gap is visible in the code.
 */
object SafeSearch {

    private class Rule(val key: String, val strict: String, val offValues: Set<String>)

    val NO_URL_PARAMETER = listOf("Ecosia", "Ekoru", "Ask", "Baidu", "Naver")
    val UNVERIFIED = listOf("Yahoo vm=r", "Yandex family=1", "Startpage safesearch=strict", "Searx safesearch=2")

    private fun ruleFor(host: String, path: String): Rule? = when {
        isGoogle(host) && path.startsWith("/search") ->
            Rule("safe", "active", setOf("off", "images"))
        (host == "bing.com" || host.endsWith(".bing.com")) && path.startsWith("/search") ->
            Rule("adlt", "strict", setOf("off", "moderate"))
        host == "duckduckgo.com" || host.endsWith(".duckduckgo.com") ->
            Rule("kp", "1", setOf("-1", "-2"))
        host.startsWith("search.yahoo.com") || host.startsWith("search.yahoo.co") ->
            Rule("vm", "r", setOf("p", "i"))
        host == "yandex.ru" || host.endsWith(".yandex.ru") || host == "yandex.com" ||
                host.endsWith(".yandex.com") || host == "ya.ru" ->
            Rule("family", "1", setOf("0"))
        host == "startpage.com" || host.endsWith(".startpage.com") ->
            Rule("safesearch", "strict", setOf("off", "moderate"))
        isSearx(host) -> Rule("safesearch", "2", setOf("0", "1"))
        else -> null
    }

    /** google.com and every country domain (google.com.eg, google.co.uk, ...). */
    private fun isGoogle(host: String): Boolean =
        host == "google.com" || host.startsWith("google.") || host.contains(".google.")

    fun isSearx(host: String): Boolean =
        host.contains("searx") || host.contains("searxng")

    /** True for a search engine host on any path, including its result redirector. */
    fun isSearchHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return isGoogle(h) || (h == "bing.com" || h.endsWith(".bing.com")) ||
                h == "duckduckgo.com" || h.endsWith(".duckduckgo.com") ||
                h.startsWith("search.yahoo.com") || h.startsWith("search.yahoo.co") ||
                h == "yandex.ru" || h.endsWith(".yandex.ru") ||
                h == "yandex.com" || h.endsWith(".yandex.com") || h == "ya.ru" ||
                h == "startpage.com" || h.endsWith(".startpage.com") || isSearx(h)
    }

    fun isSearchUrl(url: String): Boolean {
        val parsed = parse(url) ?: return false
        return ruleFor(parsed.host, parsed.path) != null
    }

    /** Puts the strict value on the URL. Returns the input unchanged when it is not a search URL. */
    fun enforce(url: String): String {
        val parsed = parse(url) ?: return url
        val rule = ruleFor(parsed.host, parsed.path) ?: return url
        return setParam(parsed, rule.key, rule.strict)
    }

    /** The value that tries to switch SafeSearch off on this URL, or null. */
    fun disablingValue(url: String): String? {
        val parsed = parse(url) ?: return null
        val rule = ruleFor(parsed.host, parsed.path) ?: return null
        val value = parsed.param(rule.key)?.lowercase() ?: return null
        return if (value in rule.offValues) value else null
    }

    private fun setParam(url: Parsed, key: String, value: String): String {
        val parts = url.rawQuery
            .split("&")
            .filter { it.isNotEmpty() && it.substringBefore("=") != key }
        val rebuilt = (parts + "$key=$value").joinToString("&")
        val base = url.prefix + (url.path.ifEmpty { "" })
        return base + "?" + rebuilt + (url.fragment?.let { "#$it" } ?: "")
    }
}

/** A URL split into the pieces these rules need, parsed without Android. */
internal class Parsed(
    val host: String,
    val path: String,
    val rawQuery: String,
    val prefix: String,
    val fragment: String?,
) {
    fun param(name: String): String? {
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore("=")
            if (!key.equals(name, ignoreCase = true)) continue
            val raw = pair.substringAfter("=", "")
            return try {
                java.net.URLDecoder.decode(raw, "UTF-8")
            } catch (e: Exception) {
                raw
            }
        }
        return null
    }
}

internal fun parse(url: String): Parsed? {
    return try {
        val uri = java.net.URI(url)
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        Parsed(
            host = host,
            path = uri.rawPath ?: "",
            rawQuery = uri.rawQuery ?: "",
            prefix = "$scheme://$host$port",
            fragment = uri.rawFragment,
        )
    } catch (e: Exception) {
        null
    }
}
