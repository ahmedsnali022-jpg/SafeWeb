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
        val domains: List<String>,
        val negatedDomains: List<String>,
        val types: Set<String>,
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
        var matched = false
        var exception = false
        for (rule in candidates(url, host)) {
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

    /**
     * The rules that could match this URL, in the order they appear in the list. The order is the
     * correctness guarantee: within the candidates the verdict must equal a scan over every rule,
     * which is what the test asserts against a reference implementation.
     */
    private fun candidates(url: String, host: String): List<Rule> {
        val picked = HashMap<Int, Rule>()
        for (rule in fallback) picked[rule.index] = rule
        var token = StringBuilder()
        val text = url.lowercase(Locale.US)
        for (i in 0..text.length) {
            val c = if (i < text.length) text[i] else ' '
            if (c.isLetterOrDigit()) {
                token.append(c)
            } else {
                if (token.length >= 4) buckets[token.toString()]?.forEach { picked[it.index] = it }
                token = StringBuilder()
            }
        }
        for (rule in byHost[host] ?: emptyList()) picked[rule.index] = rule
        return picked.values.sortedBy { it.index }
    }

    private fun applies(rule: Rule, url: String, host: String, pageHost: String?, type: String): Boolean {
        if (rule.host != null && !hostIsUnder(host, rule.host)) return false
        if (rule.path != null && !url.contains(rule.path)) return false
        if (rule.contains != null && !url.contains(rule.contains)) return false
        if (rule.prefix != null && !url.startsWith(rule.prefix)) return false
        if (rule.types.isNotEmpty() && type.lowercase(Locale.US) !in rule.types) return false
        if (rule.thirdParty != null) {
            val third = pageHost != null && !hostIsUnder(host, pageHost) && !hostIsUnder(pageHost, host)
            if (third != rule.thirdParty) return false
        }
        if (rule.domains.isNotEmpty()) {
            val page = pageHost?.lowercase(Locale.US) ?: return false
            if (rule.domains.none { hostIsUnder(page, it) }) return false
        }
        if (rule.negatedDomains.isNotEmpty()) {
            val page = pageHost?.lowercase(Locale.US) ?: ""
            if (rule.negatedDomains.any { hostIsUnder(page, it) }) return false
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
        val domains = ArrayList<String>()
        val negated = ArrayList<String>()
        val types = HashSet<String>()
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
                option in TYPES -> types.add(option)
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
        return Rule(index, block, host, path, contains, prefix, thirdParty, domains, negated, types, important)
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
