package com.safeweb.browser.filter

import java.util.Locale

/**
 * The request matcher for the network ad filter.
 *
 * It speaks the syntax the lists are written in, and it is laid out so the common case costs a
 * hash lookup rather than a scan:
 *
 *  - `||host^` with nothing else is compiled into a sorted hash table by the list compiler, so a
 *    match is a binary search per host suffix, which is at most three or four searches.
 *  - `||host/path` keeps a map from host to the rules written for it, so the same suffix walk
 *    finds the candidates and only those are pattern-matched.
 *  - Everything else (leading pipes, wildcards, the `^` separator anywhere but the end) lives in
 *    one ordered list, walked only when the cheap structures found nothing.
 *  - Exception rules are consulted only after something matched, and an exception wins.
 *
 * The type and party options are evaluated only for a rule whose pattern already matched, which
 * keeps the hot path free of string work.
 *
 * What it deliberately does not do: it does not compile regular expressions. The lists use
 * `/regex/` rules rarely, the compiler counts them and leaves them out, and a matcher that
 * compiles a regex per request is a matcher that makes browsing slower.
 */
class FilterMatcher(
    /** Sorted FNV-1a 64 hashes of the hosts that are blocked outright. */
    private val blockedHosts: LongArray,
    /** Sorted hashes of hosts with an exception for the whole host. */
    private val allowedHosts: LongArray,
    rules: List<String>,
) {

    /** One parsed rule: what it matches and the conditions under which it applies. */
    private class Rule(
        val index: Int,
        val block: Boolean,
        val host: String?,
        val path: String?,
        val contains: String?,
        val prefix: String?,
        val thirdParty: Boolean?,
        /** Lowercased page domains, joined by '|'. Null when the rule has none. */
        val domains: String?,
        /** Lowercased page domains this rule must not apply on, joined by '|'. */
        val negatedDomains: String?,
        /** Request types as a bitmask; zero means every type. */
        val types: Int,
        val important: Boolean,
    )

    private val byHost = HashMap<String, MutableList<Rule>>()

    /**
     * The rules that are not host-anchored, indexed by the longest distinctive token in each
     * pattern. A request looks only at the buckets for the tokens it actually contains, which is
     * how a scan over tens of thousands of rules becomes a few lookups. A rule with no usable
     * token goes to [fallback] and is always considered; the count is reported so we know whether
     * that is a handful or a problem.
     */
    private val buckets = HashMap<String, MutableList<Rule>>()
    private val fallback = ArrayList<Rule>()

    /** Every parsed rule, in list order. The reference the bucketed path is tested against. */
    private val allRules = ArrayList<Rule>()

    init {
        for ((index, line) in rules.withIndex()) {
            val rule = parse(index, line) ?: continue
            allRules.add(rule)
            val host = rule.host
            if (host != null) {
                byHost.getOrPut(host) { ArrayList(2) }.add(rule)
                continue
            }
            val token = distinctiveToken(line)
            if (token == null) fallback.add(rule) else buckets.getOrPut(token) { ArrayList(2) }.add(rule)
        }
    }

    /** Rules with no token to be indexed by. A few hundred is fine; thousands would not be. */
    fun fallbackCount(): Int = fallback.size

    fun ruleCount(): Int = byHost.values.sumOf { it.size } + fallback.size +
        buckets.values.sumOf { it.size }

    /**
     * Whether the request should be refused. [pageHost] is the document the request came from,
     * which is what makes `third-party` and `domain=` answerable.
     */
    fun blocks(url: String, pageHost: String?, type: String): Boolean {
        val host = hostOf(url)
        if (host.isEmpty()) return false
        val suffixes = suffixesOf(host)
        if (containsAny(blockedHosts, suffixes)) {
            // A whole-host exception is the only thing that can save it.
            if (!containsAny(allowedHosts, suffixes)) return true
        }
        // The verdict does not depend on the order rules are looked at: an important block wins
        // outright, and otherwise a block counts only if no exception matched. So the candidates
        // are walked as they lie, without the map and the sort this used to build per request.
        var matched = false
        var exception = false
        var decided = false
        fun consider(rule: Rule) {
            if (decided) return
            if (!applies(rule, url, host, pageHost, type)) return
            if (rule.block) {
                if (rule.important) decided = true else matched = true
            } else {
                exception = true
            }
        }
        for (rule in fallback) consider(rule)
        var token = StringBuilder()
        val text = url.lowercase(Locale.US)
        for (i in 0..text.length) {
            val c = if (i < text.length) text[i] else ' '
            if (c.isLetterOrDigit()) {
                token.append(c)
            } else {
                if (token.length >= 4) buckets[token.toString()]?.forEach { consider(it) }
                token = StringBuilder()
            }
        }
        // A rule written against a host covers that host and everything under it, which is where
        // ad servers actually live. Looking up only the exact request host left the whole
        // host-anchored rule class dead for subdomains.
        for (suffix in suffixesOf(host)) {
            for (rule in byHost[suffix] ?: emptyList()) consider(rule)
        }
        if (decided) return true
        return matched && !exception
    }

    /**
     * The same decision, taken by scanning every rule in list order. It exists so the bucketed
     * path can be tested against it: the two must agree on every URL, and any disagreement means
     * the bucketing has broken the ordering guarantee.
     */
    fun blocksLinear(url: String, pageHost: String?, type: String): Boolean {
        val host = hostOf(url)
        if (host.isEmpty()) return false
        val suffixes = suffixesOf(host)
        if (containsAny(blockedHosts, suffixes) && !containsAny(allowedHosts, suffixes)) return true
        var matched = false
        var exception = false
        for (rule in allRules) {
            if (!applies(rule, url, host, pageHost, type)) continue
            if (rule.block) {
                if (rule.important) return true
                matched = true
            } else {
                exception = true
            }
        }
        return matched && !exception
    }

    private fun applies(rule: Rule, url: String, host: String, pageHost: String?, type: String): Boolean {
        if (rule.host != null && !hostIsUnder(host, rule.host)) return false
        if (rule.path != null && !url.contains(rule.path)) return false
        if (rule.contains != null && !url.contains(rule.contains)) return false
        if (rule.prefix != null && !url.startsWith(rule.prefix)) return false
        if (rule.types != 0) {
            val bit = typeBit(type)
            if (bit == 0 || (rule.types and bit) == 0) return false
        }
        if (rule.thirdParty != null) {
            val third = pageHost != null && !hostIsUnder(host, pageHost) && !hostIsUnder(pageHost, host)
            if (third != rule.thirdParty) return false
        }
        val domains = rule.domains
        if (domains != null) {
            val page = pageHost?.lowercase(Locale.US) ?: return false
            if (!anyHostUnder(page, domains)) return false
        }
        val negated = rule.negatedDomains
        if (negated != null) {
            val page = pageHost?.lowercase(Locale.US) ?: ""
            if (anyHostUnder(page, negated)) return false
        }
        return true
    }

    private fun parse(index: Int, line: String): Rule? {
        val parts = line.split('\t')
        if (parts.size < 2) return null
        val block = parts[0] == "B"
        var pattern = parts[1].trim()
        if (pattern.isEmpty()) return null
        val options = if (parts.size > 2) parts[2] else ""

        var thirdParty: Boolean? = null
        val domains = ArrayList<String>(2)
        val negated = ArrayList<String>(0)
        var types = 0
        var important = false
        for (option in options.split(',')) {
            if (option.isEmpty()) continue
            when {
                option == "third-party" -> thirdParty = true
                option == "~third-party" -> thirdParty = false
                option == "important" -> important = true
                option.startsWith("domain=") -> {
                    for (entry in option.removePrefix("domain=").split('|')) {
                        if (entry.isEmpty()) continue
                        if (entry.startsWith("~")) negated.add(entry.substring(1).lowercase(Locale.US))
                        else domains.add(entry.lowercase(Locale.US))
                    }
                }
                option in TYPES -> types = types or typeBit(option)
                // A negated type ("~image") is left out of the set, so the rule then applies to
                // every other type, which is what the list means and the safe reading of it.
            }
        }

        var host: String? = null
        var path: String? = null
        var contains: String? = null
        var prefix: String? = null
        when {
            pattern.startsWith("||") -> {
                val rest = pattern.substring(2)
                val cut = rest.indexOfFirst { it == '/' || it == '^' || it == '*' }
                host = (if (cut < 0) rest else rest.substring(0, cut)).lowercase(Locale.US)
                if (cut >= 0) {
                    val tail = rest.substring(cut)
                    if (tail.isNotEmpty() && tail != "^") path = tail.trimStart('^').trimStart('/')
                }
            }
            pattern.startsWith("|") -> prefix = pattern.substring(1).substringBefore('^').ifEmpty { null }
            else -> contains = pattern.trim('*').ifEmpty { null }
        }
        return Rule(
            index, block, host, path, contains, prefix, thirdParty,
            domains.takeIf { it.isNotEmpty() }?.joinToString("|"),
            negated.takeIf { it.isNotEmpty() }?.joinToString("|"),
            types, important,
        )
    }

    companion object {
        /**
         * The longest run of letters and digits in a rule: what a request URL must contain for
         * the rule to have any chance of matching. Four is the floor, because a shorter token
         * would put the rule in a bucket half the web shares.
         */
        fun distinctiveToken(line: String): String? {
            var best: String? = null
            val current = StringBuilder()
            for (c in line.lowercase(Locale.US)) {
                if (c.isLetterOrDigit()) {
                    current.append(c)
                } else {
                    if (current.length >= 4 && (best == null || current.length > best.length)) {
                        best = current.toString()
                    }
                    current.setLength(0)
                }
            }
            if (current.length >= 4 && (best == null || current.length > best.length)) {
                best = current.toString()
            }
            return best
        }

        /** One bit per request type, so a rule carries an int instead of a set of strings. */
        private fun typeBit(type: String): Int = when (type.lowercase(Locale.US)) {
            "script" -> 1
            "image" -> 2
            "stylesheet" -> 4
            "xmlhttprequest" -> 8
            "subdocument" -> 16
            "document" -> 32
            "popup" -> 64
            "object" -> 128
            "media" -> 256
            "font" -> 512
            "other" -> 1024
            else -> 0
        }

        /** Whether any of the '|'-joined domains covers the page host. */
        private fun anyHostUnder(page: String, joined: String): Boolean {
            var start = 0
            while (start <= joined.length) {
                val bar = joined.indexOf('|', start)
                val end = if (bar < 0) joined.length else bar
                if (end > start && hostIsUnder(page, joined.substring(start, end))) return true
                if (bar < 0) break
                start = end + 1
            }
            return false
        }

        private val TYPES = setOf(
            "script", "image", "stylesheet", "xmlhttprequest", "subdocument",
            "document", "popup", "object", "media", "font", "other",
        )

        /** FNV-1a 64, the same hash the shipped tables use. */
        fun hash(text: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (b in text.toByteArray()) {
                h = h xor (b.toLong() and 0xff)
                h *= 0x100000001b3L
            }
            return h
        }

        /** The host, then each parent domain, so a rule on example.com also covers a.example.com. */
        fun suffixesOf(host: String): List<String> {
            val h = host.lowercase(Locale.US).trimEnd('.')
            val out = ArrayList<String>(4)
            var start = 0
            while (start < h.length) {
                out.add(h.substring(start))
                val dot = h.indexOf('.', start)
                if (dot < 0) break
                start = dot + 1
            }
            return out
        }

        fun containsAny(table: LongArray, suffixes: List<String>): Boolean {
            for (suffix in suffixes) {
                val value = hash(suffix)
                var low = 0
                var high = table.size - 1
                while (low <= high) {
                    val mid = (low + high) ushr 1
                    val at = table[mid]
                    when {
                        at == value -> return true
                        at < value -> low = mid + 1
                        else -> high = mid - 1
                    }
                }
            }
            return false
        }

        fun hostIsUnder(host: String, domain: String): Boolean {
            val h = host.lowercase(Locale.US).trimEnd('.')
            val d = domain.lowercase(Locale.US).trimEnd('.')
            return h == d || h.endsWith(".$d")
        }

        fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull()
            ?.lowercase(Locale.US)?.trimEnd('.') ?: ""
    }
}
